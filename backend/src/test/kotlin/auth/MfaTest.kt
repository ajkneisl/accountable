package auth

import auth.UserIdentities
import configureModule
import features.moderation.UserReports
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.deleteAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import user.RefreshTokens
import user.SelfResponse
import user.Users

class MfaTest {

    @BeforeTest
    fun setup() {
        Database.connect(
            url = "jdbc:h2:mem:mfa-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
            driver = "org.h2.Driver",
            user = "sa",
            password = "",
        )
        transaction {
            SchemaUtils.create(Users, RefreshTokens, UserIdentities, UserReports)
            UserReports.deleteAll()
            RefreshTokens.deleteAll()
            Users.deleteAll()
        }
        Mfa.resetFailures()
    }

    @Test
    fun `codes match the RFC 6238 test vectors`() {
        // The RFC's SHA-1 key, with the last six of each eight-digit code.
        val key = "12345678901234567890".toByteArray()
        assertEquals("287082", Totp.code(key, 59L / 30))
        assertEquals("081804", Totp.code(key, 1111111109L / 30))
        assertEquals("005924", Totp.code(key, 1234567890L / 30))
        assertEquals("279037", Totp.code(key, 2000000000L / 30))
    }

    @Test
    fun `base32 round trips and codes are accepted within a step of drift`() {
        val secret = Totp.newSecret()
        assertEquals(32, secret.length)
        val key = Base32.decode(secret)
        assertContentEquals(key, Base32.decode(Base32.encode(key)))
        assertEquals("GEZDGNBV", Base32.encode("12345".toByteArray()))

        val now = 1_800_000_000_000L
        val step = now / 30_000
        assertEquals(step, Totp.matchingStep(secret, Totp.code(key, step), now))
        assertEquals(step - 1, Totp.matchingStep(secret, Totp.code(key, step - 1), now))
        // Apps show codes as "123 456".
        val spaced = Totp.code(key, step).let { it.take(3) + " " + it.drop(3) }
        assertEquals(step, Totp.matchingStep(secret, spaced, now))
        assertNull(Totp.matchingStep(secret, Totp.code(key, step - 2), now))
        assertNull(Totp.matchingStep(secret, "12345", now))
        assertNull(Totp.matchingStep(secret, "abcdef", now))
    }

    @Test
    fun `the otpauth link names the account`() {
        assertEquals(
            "otpauth://totp/Beacc%3Aana?secret=ABC&issuer=Beacc&algorithm=SHA1&digits=6&period=30",
            Totp.uri("ABC", "ana"),
        )
    }

    private fun mfaTest(block: suspend ApplicationTestBuilder.(HttpClient) -> Unit) =
        testApplication {
            application { configureModule() }
            val client =
                createClient { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } }
            block(client)
        }

    private suspend fun HttpClient.register(username: String): Pair<String, UUID> {
        val tokens: TokenResponse =
            post("/api/auth/register") {
                contentType(ContentType.Application.Json)
                setBody(RegisterRequest(username, "$username@example.com", "hunter2pass"))
            }.body()
        val self: SelfResponse = get("/api/user") { bearerAuth(tokens.accessToken) }.body()
        return tokens.accessToken to UUID.fromString(self.userID)
    }

    private fun makeAdmin(id: UUID) = transaction {
        Users.update({ Users.id eq id }) { it[isAdmin] = true }
    }

    private suspend fun HttpClient.status(token: String): MfaStatusResponse =
        get("/api/auth/mfa") { bearerAuth(token) }.body()

    private suspend fun HttpClient.setup(token: String, password: String): HttpResponse =
        post("/api/auth/mfa/setup") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(MfaSetupRequest(password))
        }

    private suspend fun HttpClient.code(token: String, path: String, code: String): HttpResponse =
        post("/api/auth/mfa/$path") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(MfaCodeRequest(code))
        }

    private suspend fun HttpClient.reports(token: String): HttpStatusCode =
        get("/api/admin/reports") { bearerAuth(token) }.status

    /** The code for [secret] at [offset] steps from now. */
    private fun codeFor(secret: String, offset: Long = 0): String =
        Totp.code(Base32.decode(secret), System.currentTimeMillis() / 30_000 + offset)

    @Test
    fun `an admin sets up two-factor and only a verified session moderates`() = mfaTest { client ->
        val (session, id) = client.register("ana")
        makeAdmin(id)

        val before = client.status(session)
        assertTrue(before.required)
        assertFalse(before.enabled)
        assertEquals(HttpStatusCode.Forbidden, client.reports(session))

        // The password is checked before a secret is handed out.
        assertEquals(HttpStatusCode.BadRequest, client.setup(session, "wrong-password1").status)
        val setup: MfaSetupResponse = client.setup(session, "hunter2pass").body()
        assertTrue(setup.uri.startsWith("otpauth://totp/Beacc%3Aana?secret=${setup.secret}"))

        // Not on until a code from the app confirms it.
        assertFalse(client.status(session).enabled)
        assertEquals(HttpStatusCode.BadRequest, client.code(session, "verify", codeFor(setup.secret)).status)
        assertEquals(HttpStatusCode.BadRequest, client.code(session, "enable", "000000").status)

        val first = codeFor(setup.secret)
        val enabled = client.code(session, "enable", first)
        assertEquals(HttpStatusCode.OK, enabled.status)
        val verified: MfaAccessResponse = enabled.body()
        assertEquals(HttpStatusCode.OK, client.reports(verified.accessToken))
        assertEquals(HttpStatusCode.Forbidden, client.reports(session))

        val after = client.status(verified.accessToken)
        assertTrue(after.enabled)
        assertTrue(after.verified)
        assertNotNull(after.verifiedUntil)
        assertFalse(client.status(session).verified)

        // Set up for good: starting over takes the database.
        assertEquals(HttpStatusCode.BadRequest, client.setup(session, "hunter2pass").status)

        // The code used to turn it on can't be used again; the next one can.
        assertEquals(HttpStatusCode.BadRequest, client.code(session, "verify", first).status)
        val next = client.code(session, "verify", codeFor(setup.secret, offset = 1))
        assertEquals(HttpStatusCode.OK, next.status)
        assertEquals(HttpStatusCode.OK, client.reports(next.body<MfaAccessResponse>().accessToken))
    }

    @Test
    fun `wrong codes lock verification for a while`() = mfaTest { client ->
        val (session, id) = client.register("ana")
        makeAdmin(id)
        val setup: MfaSetupResponse = client.setup(session, "hunter2pass").body()
        client.code(session, "enable", codeFor(setup.secret))

        val right = codeFor(setup.secret, offset = 1)
        val wrong = if (right == "000000") "111111" else "000000"
        repeat(5) {
            assertEquals(HttpStatusCode.BadRequest, client.code(session, "verify", wrong).status)
        }
        assertEquals(
            HttpStatusCode.TooManyRequests,
            client.code(session, "verify", right).status,
        )
    }

    @Test
    fun `two-factor is only for admins, in their own session`() = mfaTest { client ->
        val (milo, miloID) = client.register("milo")
        assertFalse(client.status(milo).required)
        assertEquals(HttpStatusCode.Forbidden, client.setup(milo, "hunter2pass").status)

        makeAdmin(miloID)
        val display = JwtConfig.issueDisplayToken(miloID, "milo")
        assertEquals(
            HttpStatusCode.Forbidden,
            client.get("/api/auth/mfa") { bearerAuth(display) }.status,
        )
    }
}
