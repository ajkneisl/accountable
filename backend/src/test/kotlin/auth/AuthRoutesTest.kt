package com.accountable.auth

import auth.UserIdentities
import auth.DisplayAccessRequest
import auth.DisplayAccessResponse
import auth.DisplayTokenResponse
import auth.LoginRequest
import auth.RefreshRequest
import auth.RegisterRequest
import auth.TokenResponse
import integrations.ImportScreenTimeRequest
import integrations.ScreenTimeTokenResponse
import configureModule
import user.RefreshTokens
import user.Users
import user.deleteAllTokensForUser
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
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
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AuthRoutesTest {

    @BeforeTest
    fun setupDb() {
        Database.connect(
            url = "jdbc:h2:mem:auth-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
            driver = "org.h2.Driver",
            user = "sa",
            password = "",
        )

        transaction {
            SchemaUtils.create(Users, RefreshTokens, UserIdentities)
            RefreshTokens.deleteAll()
            Users.deleteAll()
        }
    }

    private fun authTest(block: suspend ApplicationTestBuilder.(HttpClient) -> Unit) =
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
        username: String = "alice",
        email: String = "alice@example.com",
        password: String = "hunter2pass",
    ): TokenResponse =
        post("/api/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest(username, email, password))
        }.body()

    @Test
    fun `register returns tokens and 200`() = authTest { client ->
        val res: HttpResponse =
            client.post("/api/auth/register") {
                contentType(ContentType.Application.Json)
                setBody(RegisterRequest("alice", "alice@example.com", "hunter2pass"))
            }
        assertEquals(HttpStatusCode.OK, res.status)
        val body: TokenResponse = res.body()
        assertTrue(body.accessToken.isNotBlank())
        assertTrue(body.refreshToken.isNotBlank())
        assertTrue(body.accessTokenExpiresAt > System.currentTimeMillis())
        assertTrue(body.refreshTokenExpiresAt > body.accessTokenExpiresAt)
    }

    @Test
    fun `register rejects duplicate username`() = authTest { client ->
        client.register(username = "bob")
        val res =
            client.post("/api/auth/register") {
                contentType(ContentType.Application.Json)
                setBody(RegisterRequest("bob", "bob2@example.com", "another-password1"))
            }
        assertEquals(HttpStatusCode.Unauthorized, res.status)
        assertTrue(res.bodyAsText().contains("username already taken"))
    }

    @Test
    fun `login succeeds with valid credentials`() = authTest { client ->
        client.register(username = "carol", password = "correct-horse1")
        val res =
            client.post("/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest("carol", "correct-horse1"))
            }
        assertEquals(HttpStatusCode.OK, res.status)
        val tokens: TokenResponse = res.body()
        assertTrue(tokens.accessToken.isNotBlank())
        assertTrue(tokens.refreshToken.isNotBlank())
    }

    @Test
    fun `login fails for unknown user`() = authTest { client ->
        val res =
            client.post("/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest("ghost", "whatever"))
            }
        assertEquals(HttpStatusCode.Unauthorized, res.status)
        assertTrue(res.bodyAsText().contains("invalid credentials"))
    }

    @Test
    fun `login fails for wrong password`() = authTest { client ->
        client.register(username = "dave", password = "right-password1")
        val res =
            client.post("/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest("dave", "wrong-password"))
            }
        assertEquals(HttpStatusCode.Unauthorized, res.status)
        assertTrue(res.bodyAsText().contains("invalid credentials"))
    }

    private suspend fun HttpClient.refresh(refreshToken: String): HttpResponse =
        post("/api/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody(RefreshRequest(refreshToken))
        }

    @Test
    fun `refresh issues new tokens and retires the old one once they are used`() = authTest { client ->
        val original = client.register(username = "erin")
        val res = client.refresh(original.refreshToken)
        assertEquals(HttpStatusCode.OK, res.status)
        val refreshed: TokenResponse = res.body()
        assertNotEquals(original.refreshToken, refreshed.refreshToken)
        assertTrue(refreshed.accessToken.isNotBlank())

        // Using the new token shows it arrived, which retires the one it replaced.
        assertEquals(HttpStatusCode.OK, client.refresh(refreshed.refreshToken).status)
        assertEquals(HttpStatusCode.Unauthorized, client.refresh(original.refreshToken).status)
    }

    @Test
    fun `a refresh whose reply was lost can be repeated`() = authTest { client ->
        val original = client.register(username = "erin")
        val lost: TokenResponse = client.refresh(original.refreshToken).body()

        // The client never saw `lost`, so all it can do is trade the original again.
        val retry = client.refresh(original.refreshToken)
        assertEquals(HttpStatusCode.OK, retry.status)
        val refreshed: TokenResponse = retry.body()
        assertNotEquals(lost.refreshToken, refreshed.refreshToken)

        // Which takes the lost pair's place rather than adding to it.
        assertEquals(HttpStatusCode.Unauthorized, client.refresh(lost.refreshToken).status)
        assertEquals(HttpStatusCode.OK, client.refresh(refreshed.refreshToken).status)
    }

    @Test
    fun `logout also invalidates the token being replaced`() = authTest { client ->
        val original = client.register(username = "erin")
        val refreshed: TokenResponse = client.refresh(original.refreshToken).body()

        val logout =
            client.post("/api/auth/logout") {
                contentType(ContentType.Application.Json)
                setBody(RefreshRequest(refreshed.refreshToken))
            }
        assertEquals(HttpStatusCode.NoContent, logout.status)
        // Still usable until then, and it must not bring the session back.
        assertEquals(HttpStatusCode.Unauthorized, client.refresh(original.refreshToken).status)
        assertEquals(HttpStatusCode.Unauthorized, client.refresh(refreshed.refreshToken).status)
    }

    @Test
    fun `refresh fails for unknown token`() = authTest { client ->
        val res =
            client.post("/api/auth/refresh") {
                contentType(ContentType.Application.Json)
                setBody(RefreshRequest("not-a-real-token"))
            }
        assertEquals(HttpStatusCode.Unauthorized, res.status)
        assertTrue(res.bodyAsText().contains("invalid refresh token"))
    }

    @Test
    fun `logout invalidates the refresh token`() = authTest { client ->
        val tokens = client.register(username = "frank")
        val logout =
            client.post("/api/auth/logout") {
                contentType(ContentType.Application.Json)
                setBody(RefreshRequest(tokens.refreshToken))
            }
        assertEquals(HttpStatusCode.NoContent, logout.status)

        val refresh =
            client.post("/api/auth/refresh") {
                contentType(ContentType.Application.Json)
                setBody(RefreshRequest(tokens.refreshToken))
            }
        assertEquals(HttpStatusCode.Unauthorized, refresh.status)
    }

    @Test
    fun `logout is idempotent for unknown tokens`() = authTest { client ->
        val res =
            client.post("/api/auth/logout") {
                contentType(ContentType.Application.Json)
                setBody(RefreshRequest("never-existed"))
            }
        assertEquals(HttpStatusCode.NoContent, res.status)
    }


    @Test
    fun `display token trades for read-only access and survives reuse`() = authTest { client ->
        val tokens = client.register(username = "kiosk")
        val link: DisplayTokenResponse =
            client.post("/api/auth/display") { bearerAuth(tokens.accessToken) }.body()
        // Copying the link again hands back the same token.
        val again: DisplayTokenResponse =
            client.post("/api/auth/display") { bearerAuth(tokens.accessToken) }.body()
        assertEquals(link.token, again.token)

        suspend fun access(): HttpResponse =
            client.post("/api/auth/display/access") {
                contentType(ContentType.Application.Json)
                setBody(DisplayAccessRequest(link.token))
            }
        val display: DisplayAccessResponse = access().body()
        assertEquals(HttpStatusCode.OK, access().status)

        // It reads, but can't write — not even to mint another link.
        assertEquals(
            HttpStatusCode.OK,
            client.get("/api/user") { bearerAuth(display.accessToken) }.status,
        )
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.post("/api/auth/display") { bearerAuth(display.accessToken) }.status,
        )
        // Nor is it a refresh token.
        val refresh =
            client.post("/api/auth/refresh") {
                contentType(ContentType.Application.Json)
                setBody(RefreshRequest(link.token))
            }
        assertEquals(HttpStatusCode.Unauthorized, refresh.status)
    }

    @Test
    fun `display access fails for unknown token and once tokens are revoked`() = authTest { client ->
        val tokens = client.register(username = "revoked")
        val link: DisplayTokenResponse =
            client.post("/api/auth/display") { bearerAuth(tokens.accessToken) }.body()

        suspend fun access(token: String): HttpStatusCode =
            client.post("/api/auth/display/access") {
                contentType(ContentType.Application.Json)
                setBody(DisplayAccessRequest(token))
            }.status
        assertEquals(HttpStatusCode.Unauthorized, access("not-a-real-token"))
        assertEquals(HttpStatusCode.OK, access(link.token))

        val userID = transaction { Users.selectAll().single { it[Users.username] == "revoked" }[Users.id] }
        deleteAllTokensForUser(userID)
        assertEquals(HttpStatusCode.Unauthorized, access(link.token))
    }

    @Test
    fun `screen time token only imports screen time`() = authTest { client ->
        val tokens = client.register(username = "scroller")
        val res = client.post("/api/integrations/screen_time/token") { bearerAuth(tokens.accessToken) }
        assertEquals(HttpStatusCode.OK, res.status)
        val scoped: ScreenTimeTokenResponse = res.body()
        assertTrue(scoped.expiresAt > System.currentTimeMillis())

        val import =
            client.post("/api/integrations/screen_time/import") {
                bearerAuth(scoped.token)
                contentType(ContentType.Application.Json)
                setBody(ImportScreenTimeRequest(emptyList()))
            }
        assertEquals(HttpStatusCode.OK, import.status)

        // Nothing else: not reading, not another import, not minting a new token.
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/user") { bearerAuth(scoped.token) }.status,
        )
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.post("/api/integrations/apple_steps/import") {
                bearerAuth(scoped.token)
                contentType(ContentType.Application.Json)
                setBody("""{"days":[]}""")
            }.status,
        )
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.post("/api/integrations/screen_time/token") { bearerAuth(scoped.token) }.status,
        )
    }
}
