package com.accountable.auth

import api.Error
import auth.ConnectIdentityRequest
import auth.IdentityVerifier
import auth.LoginRequest
import auth.ProviderTokenVerifier
import auth.RegisterRequest
import auth.SignInProvider
import auth.SocialAuth
import auth.SocialSignInRequest
import auth.SocialSignInResponse
import auth.TokenResponse
import auth.UserIdentities
import auth.VerifiedIdentity
import configureModule
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.deleteAll
import org.jetbrains.exposed.sql.transactions.transaction
import user.RefreshTokens
import user.Users

class SocialSignInTest {

    /** Takes `subject|email` as an identity token, with no email after a bare subject. */
    private val fake = IdentityVerifier { provider, token ->
        if (token == "bad") Error.unauthorized("Couldn't sign in with ${provider.label}. Try again.")
        val parts = token.split("|")
        VerifiedIdentity("${provider.name}-${parts[0]}", parts.getOrNull(1))
    }

    @BeforeTest
    fun setup() {
        Database.connect(
            url = "jdbc:h2:mem:social-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
            driver = "org.h2.Driver",
            user = "sa",
            password = "",
        )
        transaction {
            SchemaUtils.create(Users, RefreshTokens, UserIdentities)
            UserIdentities.deleteAll()
            RefreshTokens.deleteAll()
            Users.deleteAll()
        }
        SocialAuth.verifier = fake
    }

    @AfterTest
    fun restore() {
        SocialAuth.verifier = ProviderTokenVerifier
    }

    private fun socialTest(block: suspend ApplicationTestBuilder.(HttpClient) -> Unit) =
        testApplication {
            application { configureModule() }
            block(createClient { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } })
        }

    private suspend fun HttpClient.social(
        provider: SignInProvider,
        token: String,
        username: String? = null,
    ): HttpResponse =
        post("/api/auth/social") {
            contentType(ContentType.Application.Json)
            setBody(SocialSignInRequest(provider, token, username = username, timezone = "America/Chicago"))
        }

    private suspend fun HttpClient.self(access: String): JsonObject =
        Json.parseToJsonElement(get("/api/user") { bearerAuth(access) }.bodyAsText()).jsonObject

    private fun JsonObject.methods(): List<String> =
        getValue("signInMethods").jsonArray.map { it.jsonObject.getValue("provider").jsonPrimitive.content }

    @Test
    fun `a new Apple account picks a username, then signs in with Apple alone`() = socialTest { client ->
        val first: SocialSignInResponse = client.social(SignInProvider.APPLE, "a1|ann@privaterelay.appleid.com").body()
        assertTrue(first.needsUsername)
        assertNull(first.tokens)
        assertEquals("ann@privaterelay.appleid.com", first.email)

        // A taken or malformed username is refused like registering's.
        assertEquals(HttpStatusCode.BadRequest, client.social(SignInProvider.APPLE, "a1|ann@privaterelay.appleid.com", "a").status)

        val made: SocialSignInResponse =
            client.social(SignInProvider.APPLE, "a1|ann@privaterelay.appleid.com", "ann").body()
        val tokens = assertNotNull(made.tokens)
        val me = client.self(tokens.accessToken)
        assertEquals("ann", me.getValue("username").jsonPrimitive.content)
        assertEquals("America/Chicago", me.getValue("timezone").jsonPrimitive.content)
        assertEquals("false", me.getValue("hasPassword").jsonPrimitive.content)
        assertEquals(listOf("APPLE"), me.methods())

        // The same Apple ID signs straight in, with no username asked for.
        val again: SocialSignInResponse = client.social(SignInProvider.APPLE, "a1").body()
        assertFalse(again.needsUsername)
        assertEquals("ann", client.self(assertNotNull(again.tokens).accessToken).getValue("username").jsonPrimitive.content)

        // There's no password to sign in with.
        val login =
            client.post("/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest("ann", ""))
            }
        assertEquals(HttpStatusCode.Unauthorized, login.status)
    }

    @Test
    fun `a bad token or a missing email is refused`() = socialTest { client ->
        assertEquals(HttpStatusCode.Unauthorized, client.social(SignInProvider.GOOGLE, "bad").status)
        val noEmail = client.social(SignInProvider.GOOGLE, "g1", "gus")
        assertEquals(HttpStatusCode.BadRequest, noEmail.status)
        assertTrue(noEmail.bodyAsText().contains("verified email"))
    }

    @Test
    fun `an email in use isn't joined, but its owner can connect Google from Settings`() = socialTest { client ->
        val alice: TokenResponse =
            client.post("/api/auth/register") {
                contentType(ContentType.Application.Json)
                setBody(RegisterRequest("alice", "alice@example.com", "hunter2pass"))
            }.body()

        val refused = client.social(SignInProvider.GOOGLE, "g1|alice@example.com")
        assertEquals(HttpStatusCode.BadRequest, refused.status)
        assertTrue(refused.bodyAsText().contains("connect Google in Settings"))

        val connected =
            client.post("/api/auth/identities") {
                bearerAuth(alice.accessToken)
                contentType(ContentType.Application.Json)
                setBody(ConnectIdentityRequest(SignInProvider.GOOGLE, "g1|alice@example.com"))
            }
        assertEquals(HttpStatusCode.NoContent, connected.status)
        assertEquals(listOf("GOOGLE"), client.self(alice.accessToken).methods())

        val signedIn: SocialSignInResponse = client.social(SignInProvider.GOOGLE, "g1").body()
        assertEquals("alice", client.self(assertNotNull(signedIn.tokens).accessToken).getValue("username").jsonPrimitive.content)

        // It can't sign in to a second account too.
        val bob: TokenResponse =
            client.post("/api/auth/register") {
                contentType(ContentType.Application.Json)
                setBody(RegisterRequest("bob", "bob@example.com", "hunter2pass"))
            }.body()
        val taken =
            client.post("/api/auth/identities") {
                bearerAuth(bob.accessToken)
                contentType(ContentType.Application.Json)
                setBody(ConnectIdentityRequest(SignInProvider.GOOGLE, "g1"))
            }
        assertEquals(HttpStatusCode.BadRequest, taken.status)

        // With a password to fall back on, alice can disconnect it.
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/auth/identities/google") { bearerAuth(alice.accessToken) }.status)
        assertEquals(emptyList(), client.self(alice.accessToken).methods())
    }

    @Test
    fun `an account with only Apple confirms changes with Apple, and keeps a way in`() = socialTest { client ->
        val tokens = assertNotNull(client.social(SignInProvider.APPLE, "a1|ann@example.com", "ann").body<SocialSignInResponse>().tokens)
        val access = tokens.accessToken

        // Apple is its only way in, so it stays.
        val lastWay = client.delete("/api/auth/identities/apple") { bearerAuth(access) }
        assertEquals(HttpStatusCode.BadRequest, lastWay.status)
        assertTrue(lastWay.bodyAsText().contains("Set a password first"))

        // A change needs that Apple ID, not another.
        suspend fun changeEmail(proofToken: String) =
            client.put("/api/user/email") {
                bearerAuth(access)
                contentType(ContentType.Application.Json)
                setBody("""{"email":"ann@new.example","proof":{"provider":"APPLE","idToken":"$proofToken"}}""")
            }
        assertEquals(HttpStatusCode.BadRequest, changeEmail("someone-else").status)
        assertEquals(HttpStatusCode.NoContent, changeEmail("a1").status)
        assertEquals("ann@new.example", client.self(access).getValue("email").jsonPrimitive.content)

        // Setting a password, confirmed with Apple, gives another way in.
        val set =
            client.put("/api/user/password") {
                bearerAuth(access)
                contentType(ContentType.Application.Json)
                setBody("""{"newPassword":"hunter2pass","proof":{"provider":"APPLE","idToken":"a1"}}""")
            }
        assertEquals(HttpStatusCode.OK, set.status)
        val fresh: TokenResponse = set.body()
        assertEquals("true", client.self(fresh.accessToken).getValue("hasPassword").jsonPrimitive.content)
        val login =
            client.post("/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest("ann", "hunter2pass"))
            }
        assertEquals(HttpStatusCode.OK, login.status)
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/auth/identities/apple") { bearerAuth(fresh.accessToken) }.status)
    }

    @Test
    fun `an account with only Google is deleted by confirming with Google`() = socialTest { client ->
        val access = assertNotNull(client.social(SignInProvider.GOOGLE, "g1|gus@example.com", "gus").body<SocialSignInResponse>().tokens).accessToken

        val noProof =
            client.delete("/api/user") {
                bearerAuth(access)
                contentType(ContentType.Application.Json)
                setBody("""{"currentPassword":""}""")
            }
        assertEquals(HttpStatusCode.BadRequest, noProof.status)

        val deleted =
            client.delete("/api/user") {
                bearerAuth(access)
                contentType(ContentType.Application.Json)
                setBody("""{"proof":{"provider":"GOOGLE","idToken":"g1"}}""")
            }
        assertEquals(HttpStatusCode.NoContent, deleted.status)

        // Gone along with the account: the same Google account starts over.
        assertTrue(client.social(SignInProvider.GOOGLE, "g1|gus@example.com").body<SocialSignInResponse>().needsUsername)
    }
}
