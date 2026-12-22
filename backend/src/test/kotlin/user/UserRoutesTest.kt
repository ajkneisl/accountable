package com.accountable.user

import io.ktor.server.routing.routing
import io.ktor.server.routing.get
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.MockEngine
import integrations.LeetCodeTable
import integrations.LeetCode
import integrations.api.enableIntegration
import integrations.api.UserIntegrations
import features.competition.joinCompetition
import features.competition.createCompetition
import features.competition.CompetitionMembers
import features.competition.Competitions
import auth.UserIdentities
import auth.LoginRequest
import auth.RefreshRequest
import auth.RegisterRequest
import auth.TokenResponse
import configureModule
import user.RefreshTokens
import user.Users
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.deleteAll
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import user.ChangeEmailRequest
import user.ChangePasswordRequest
import user.DeleteAccountRequest
import user.SelfResponse
import user.findUserByUsername
import user.UserResponse
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UserRoutesTest {

    @BeforeTest
    fun setupDb() {
        Database.connect(
            url = "jdbc:h2:mem:user-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
            driver = "org.h2.Driver",
            user = "sa",
            password = "",
        )
        transaction {
            SchemaUtils.create(Users, RefreshTokens, UserIdentities, UserIntegrations, Competitions, CompetitionMembers)
            CompetitionMembers.deleteAll()
            Competitions.deleteAll()
            UserIntegrations.deleteAll()
            RefreshTokens.deleteAll()
            Users.deleteAll()
        }
    }

    private fun userTest(block: suspend ApplicationTestBuilder.(HttpClient) -> Unit) =
        testApplication {
            application { configureModule() }
            val client =
                createClient {
                    install(ContentNegotiation) {
                        json(Json { ignoreUnknownKeys = true })
                    }
                }
            block(client)
        }

    private suspend fun HttpClient.register(
        username: String,
        email: String = "$username@example.com",
        password: String = "hunter2pass",
    ): TokenResponse =
        post("/api/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest(username, email, password))
        }.body()

    @Test
    fun `GET user returns the authenticated self with email`() = userTest { client ->
        val before = System.currentTimeMillis()
        val tokens = client.register("gina", email = "gina@example.com")
        val res = client.get("/api/user") { bearerAuth(tokens.accessToken) }
        assertEquals(HttpStatusCode.OK, res.status)
        val body: SelfResponse = res.body()
        assertEquals("gina", body.username)
        assertEquals("gina@example.com", body.email)
        assertNotNull(UUID.fromString(body.userID))
        assertTrue(body.createdAt >= before)
        assertTrue(body.createdAt <= System.currentTimeMillis())
    }

    @Test
    fun `GET user rejects requests without a token`() = userTest { client ->
        val res = client.get("/api/user")
        assertEquals(HttpStatusCode.Unauthorized, res.status)
    }

    @Test
    fun `GET user rejects requests with a bogus token`() = userTest { client ->
        val res = client.get("/api/user") { bearerAuth("not.a.jwt") }
        assertEquals(HttpStatusCode.Unauthorized, res.status)
    }

    @Test
    fun `GET user by name returns someone you share a competition with, without email`() = userTest { client ->
        client.register("target", email = "target@example.com")
        val viewer = client.register("viewer")
        val competition = createCompetition(findUserByUsername("target")!!.id, "Together")
        joinCompetition(findUserByUsername("viewer")!!.id, competition.id)

        val res = client.get("/api/user/target") { bearerAuth(viewer.accessToken) }
        assertEquals(HttpStatusCode.OK, res.status)
        val body: UserResponse = res.body()
        assertEquals("target", body.username)
        assertNotNull(UUID.fromString(body.userID))
        assertTrue(body.createdAt > 0)
        assertTrue(!res.bodyAsText().contains("email"))
        assertTrue(!res.bodyAsText().contains("target@example.com"))
        assertEquals(HttpStatusCode.OK, client.get("/api/user/viewer") { bearerAuth(viewer.accessToken) }.status)
    }

    @Test
    fun `GET user by name can't tell a stranger from nobody`() = userTest { client ->
        client.register("target")
        val viewer = client.register("viewer")
        val stranger = client.get("/api/user/target") { bearerAuth(viewer.accessToken) }
        val nobody = client.get("/api/user/nobody") { bearerAuth(viewer.accessToken) }
        assertEquals(HttpStatusCode.BadRequest, stranger.status)
        assertEquals(nobody.status, stranger.status)
        assertEquals(nobody.bodyAsText(), stranger.bodyAsText())
    }

    @Test
    fun `GET user by name requires authentication`() = userTest { client ->
        client.register("target")
        val res = client.get("/api/user/target")
        assertEquals(HttpStatusCode.Unauthorized, res.status)
    }

    private suspend fun HttpClient.login(username: String, password: String) =
        post("/api/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(username, password))
        }

    @Test
    fun `PUT password changes the password and revokes old sessions`() = userTest { client ->
        val tokens = client.register("hank")
        val res =
            client.put("/api/user/password") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Application.Json)
                setBody(ChangePasswordRequest("hunter2pass", "newpass123"))
            }
        assertEquals(HttpStatusCode.OK, res.status)
        val fresh: TokenResponse = res.body()
        assertNotEquals(tokens.refreshToken, fresh.refreshToken)

        assertEquals(HttpStatusCode.Unauthorized, client.login("hank", "hunter2pass").status)
        assertEquals(HttpStatusCode.OK, client.login("hank", "newpass123").status)

        val stale =
            client.post("/api/auth/refresh") {
                contentType(ContentType.Application.Json)
                setBody(RefreshRequest(tokens.refreshToken))
            }
        assertEquals(HttpStatusCode.Unauthorized, stale.status)
    }

    @Test
    fun `PUT password rejects a wrong current password with 400`() = userTest { client ->
        val tokens = client.register("ivy")
        val res =
            client.put("/api/user/password") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Application.Json)
                setBody(ChangePasswordRequest("wrongpass1", "newpass123"))
            }
        assertEquals(HttpStatusCode.BadRequest, res.status)
        assertTrue(res.bodyAsText().contains("current password is incorrect"))
    }

    @Test
    fun `PUT password enforces strength rules`() = userTest { client ->
        val tokens = client.register("jack")
        val res =
            client.put("/api/user/password") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Application.Json)
                setBody(ChangePasswordRequest("hunter2pass", "short"))
            }
        assertEquals(HttpStatusCode.BadRequest, res.status)
        assertTrue(res.bodyAsText().contains("at least 8 characters"))
    }

    @Test
    fun `PUT email updates the email`() = userTest { client ->
        val tokens = client.register("kate")
        val res =
            client.put("/api/user/email") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Application.Json)
                setBody(ChangeEmailRequest("hunter2pass", "  kate@new.example  "))
            }
        assertEquals(HttpStatusCode.NoContent, res.status)
        val me: SelfResponse = client.get("/api/user") { bearerAuth(tokens.accessToken) }.body()
        assertEquals("kate@new.example", me.email)
    }

    @Test
    fun `PUT email rejects an email another user has`() = userTest { client ->
        client.register("leo", email = "taken@example.com")
        val tokens = client.register("mia")
        val res =
            client.put("/api/user/email") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Application.Json)
                setBody(ChangeEmailRequest("hunter2pass", "taken@example.com"))
            }
        assertEquals(HttpStatusCode.BadRequest, res.status)
        assertTrue(res.bodyAsText().contains("email is already taken"))
    }

    @Test
    fun `PUT email ignores capitals when checking it's free`() = userTest { client ->
        client.register("lena", email = "Lena@example.com")
        val tokens = client.register("milo", email = "milo@example.com")
        suspend fun change(email: String) =
            client.put("/api/user/email") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Application.Json)
                setBody(ChangeEmailRequest("hunter2pass", email))
            }
        assertEquals(HttpStatusCode.BadRequest, change("lena@EXAMPLE.com").status)
        // Recapitalizing your own isn't taking someone else's.
        assertEquals(HttpStatusCode.NoContent, change("Milo@example.com").status)
    }

    @Test
    fun `an unexpected error doesn't say what went wrong`() = testApplication {
        application {
            configureModule()
            routing {
                get("/api/test/state") { error("secret detail") }
                // Failing to read our own data isn't the request's fault.
                get("/api/test/stored") { Json.decodeFromString<UserResponse>("secret detail") }
            }
        }
        for (path in listOf("state", "stored")) {
            val res = client.get("/api/test/$path")
            assertEquals(HttpStatusCode.InternalServerError, res.status, path)
            assertTrue("secret" !in res.bodyAsText())
            assertTrue("Something went wrong on our end" in res.bodyAsText())
        }
    }

    @Test
    fun `an upstream failure doesn't say what went wrong`() = userTest { client ->
        val tokens = client.register("omar")
        suspend fun refresh() =
            client.get("/api/integrations/leetcode?date=${System.currentTimeMillis()}") {
                bearerAuth(tokens.accessToken)
            }
        transaction { SchemaUtils.create(LeetCodeTable) }
        val original = LeetCode.client
        LeetCode.client = HttpClient(MockEngine { respond("secret detail") })
        try {
            val unlinked = refresh()
            assertEquals(HttpStatusCode.BadRequest, unlinked.status)
            assertTrue("Connect this integration first" in unlinked.bodyAsText())

            enableIntegration(findUserByUsername("omar")!!.id, "leetcode", "omar")
            val failed = refresh()
            assertEquals(HttpStatusCode.BadGateway, failed.status)
            assertTrue("Couldn't refresh" in failed.bodyAsText())
        } finally {
            LeetCode.client = original
        }
    }

    @Test
    fun `a missing or wrong kind of body is the request's fault`() = userTest { client ->
        val tokens = client.register("pia")
        val missing = client.put("/api/user/email") { bearerAuth(tokens.accessToken) }
        assertEquals(HttpStatusCode.UnsupportedMediaType, missing.status, "missing")
        val text =
            client.put("/api/user/email") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Text.Plain)
                setBody("hello")
            }
        assertEquals(HttpStatusCode.UnsupportedMediaType, text.status, "text")
        val notMultipart =
            client.put("/api/user/avatar") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Application.Json)
                setBody("{}")
            }
        assertEquals(HttpStatusCode.BadRequest, notMultipart.status, "notMultipart")
    }

    @Test
    fun `a malformed body is a 400`() = userTest { client ->
        val tokens = client.register("nora")
        val res =
            client.put("/api/user/email") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Application.Json)
                setBody("{")
            }
        assertEquals(HttpStatusCode.BadRequest, res.status)
        assertTrue(res.bodyAsText().contains("issue with your request body"))
    }

    @Test
    fun `PUT email requires the current password`() = userTest { client ->
        val tokens = client.register("ned")
        val res =
            client.put("/api/user/email") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Application.Json)
                setBody(ChangeEmailRequest("wrongpass1", "ned@new.example"))
            }
        assertEquals(HttpStatusCode.BadRequest, res.status)
    }

    @Test
    fun `DELETE user removes the account and its sessions`() = userTest { client ->
        val tokens = client.register("olga")
        val res =
            client.delete("/api/user") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Application.Json)
                setBody(DeleteAccountRequest("hunter2pass"))
            }
        assertEquals(HttpStatusCode.NoContent, res.status)
        assertNull(findUserByUsername("olga"))
        assertEquals(HttpStatusCode.Unauthorized, client.login("olga", "hunter2pass").status)
        val count = transaction { RefreshTokens.selectAll().count() }
        assertEquals(0, count)
    }

    @Test
    fun `DELETE user keeps the account on a wrong password`() = userTest { client ->
        val tokens = client.register("pete")
        val res =
            client.delete("/api/user") {
                bearerAuth(tokens.accessToken)
                contentType(ContentType.Application.Json)
                setBody(DeleteAccountRequest("wrongpass1"))
            }
        assertEquals(HttpStatusCode.BadRequest, res.status)
        assertNotNull(findUserByUsername("pete"))
    }
}
