package com.accountable.user

import auth.RegisterRequest
import auth.TokenResponse
import configureModule
import features.competition.CompetitionGoals
import features.competition.CompetitionMembers
import features.competition.CompetitionSummary
import features.competition.Competitions
import features.competition.CreateCompetitionRequest
import features.competition.joinCompetition
import features.competition.upsertCompetitionGoal
import features.goals.GoalPeriod
import features.goals.Goals
import features.goals.upsertGoal
import features.moderation.ReportAction
import features.moderation.ReportReason
import features.moderation.ReportResolution
import features.moderation.ReportUserRequest
import features.moderation.UserReports
import features.moderation.resolveReport
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import integrations.AppleStepsTable
import integrations.GitHubTable
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.deleteAll
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import user.BioResponse
import user.MAX_BIO
import user.ProfileResponse
import user.RefreshTokens
import user.SelfResponse
import user.UpdateBioRequest
import user.UpdateProfileGoalsRequest
import user.Users
import user.findUserByID

class ProfileTest {
    @BeforeTest
    fun setup() {
        Database.connect(
            url = "jdbc:h2:mem:profile-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
            driver = "org.h2.Driver",
            user = "sa",
            password = "",
        )
        transaction {
            SchemaUtils.create(
                Users,
                RefreshTokens,
                Competitions,
                CompetitionMembers,
                CompetitionGoals,
                UserReports,
                Goals,
                AppleStepsTable,
                GitHubTable,
            )
            Goals.deleteAll()
            UserReports.deleteAll()
            CompetitionGoals.deleteAll()
            CompetitionMembers.deleteAll()
            Competitions.deleteAll()
            RefreshTokens.deleteAll()
            Users.deleteAll()
        }
    }

    private fun profileTest(block: suspend ApplicationTestBuilder.(HttpClient) -> Unit) =
        testApplication {
            application { configureModule() }
            val client =
                createClient { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } }
            block(client)
        }

    private suspend fun HttpClient.register(username: String): Pair<TokenResponse, UUID> {
        val tokens: TokenResponse =
            post("/api/auth/register") {
                contentType(ContentType.Application.Json)
                setBody(RegisterRequest(username, "$username@example.com", "hunter2pass"))
            }.body()
        val self: SelfResponse = get("/api/user") { bearerAuth(tokens.accessToken) }.body()
        return tokens to UUID.fromString(self.userID)
    }

    /** [owner] starts a competition and [others] join it. */
    private suspend fun HttpClient.competition(owner: TokenResponse, vararg others: UUID): UUID {
        val competition: CompetitionSummary =
            post("/api/competitions") {
                bearerAuth(owner.accessToken)
                contentType(ContentType.Application.Json)
                setBody(CreateCompetitionRequest("Steps"))
            }.body()
        others.forEach { joinCompetition(it, UUID.fromString(competition.id)) }
        return UUID.fromString(competition.id)
    }

    private suspend fun HttpClient.setBio(token: String, bio: String?): HttpResponse =
        put("/api/user/bio") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(UpdateBioRequest(bio))
        }

    private suspend fun HttpClient.profile(token: String, userID: UUID): HttpResponse =
        get("/api/users/$userID/profile") { bearerAuth(token) }

    @Test
    fun `a bio is tidied, shown on your profile, and cleared when blank`() = profileTest { client ->
        val (olive, oliveID) = client.register("olive")

        val set = client.setBio(olive.accessToken, "  Runs before work.  \r\n\r\n\r\n\r\nLikes hills.  ")
        assertEquals(HttpStatusCode.OK, set.status)
        assertEquals("Runs before work.\n\nLikes hills.", set.body<BioResponse>().bio)

        val self: SelfResponse = client.get("/api/user") { bearerAuth(olive.accessToken) }.body()
        assertEquals("Runs before work.\n\nLikes hills.", self.bio)

        val own = client.profile(olive.accessToken, oliveID)
        assertEquals(HttpStatusCode.OK, own.status)
        assertEquals("Runs before work.\n\nLikes hills.", own.body<ProfileResponse>().bio)

        assertEquals(HttpStatusCode.OK, client.setBio(olive.accessToken, "   ").status)
        assertNull(findUserByID(oliveID)?.bio)
    }

    @Test
    fun `a bio over the limit is refused`() = profileTest { client ->
        val (olive, oliveID) = client.register("olive")
        assertEquals(HttpStatusCode.OK, client.setBio(olive.accessToken, "a".repeat(MAX_BIO)).status)
        assertEquals(
            HttpStatusCode.BadRequest,
            client.setBio(olive.accessToken, "a".repeat(MAX_BIO + 1)).status,
        )
        assertEquals("a".repeat(MAX_BIO), findUserByID(oliveID)?.bio)
    }

    @Test
    fun `only someone who shares a competition sees a profile`() = profileTest { client ->
        val (olive, _) = client.register("olive")
        val (milo, miloID) = client.register("milo")
        val (stan, _) = client.register("stan")
        client.setBio(milo.accessToken, "Hi")

        // Not yet in a competition together: milo doesn't exist to olive.
        assertEquals(HttpStatusCode.BadRequest, client.profile(olive.accessToken, miloID).status)

        client.competition(olive, miloID)
        val res = client.profile(olive.accessToken, miloID)
        assertEquals(HttpStatusCode.OK, res.status)
        val profile: ProfileResponse = res.body()
        assertEquals("milo", profile.username)
        assertEquals("Hi", profile.bio)
        assertEquals(findUserByID(miloID)?.createdAt, profile.createdAt)

        assertEquals(HttpStatusCode.BadRequest, client.profile(stan.accessToken, miloID).status)
        assertEquals(
            HttpStatusCode.BadRequest,
            client.get("/api/users/not-a-uuid/profile") { bearerAuth(olive.accessToken) }.status,
        )
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/users/$miloID/profile").status)
    }

    @Test
    fun `a reported bio is kept and can be cleared until it changes`() = profileTest { client ->
        val (olive, oliveID) = client.register("olive")
        val (milo, miloID) = client.register("milo")
        client.competition(olive, miloID)

        suspend fun report() =
            client.post("/api/users/$miloID/report") {
                bearerAuth(olive.accessToken)
                contentType(ContentType.Application.Json)
                setBody(ReportUserRequest(ReportReason.BIO))
            }

        // No bio, nothing to report.
        assertEquals(HttpStatusCode.BadRequest, report().status)

        client.setBio(milo.accessToken, "rude words")
        assertEquals(HttpStatusCode.NoContent, report().status)
        assertEquals(HttpStatusCode.NoContent, report().status)
        val first = transaction { UserReports.selectAll().single() }
        assertEquals("rude words", first[UserReports.bio])

        // A new bio isn't what was reported, so it's left alone.
        client.setBio(milo.accessToken, "kinder words")
        val stale = runCatching {
            resolveReport(first[UserReports.id], oliveID, ReportAction.CLEAR_BIO)
        }
        assertEquals(true, stale.isFailure)
        assertEquals("kinder words", findUserByID(miloID)?.bio)

        report()
        val second =
            transaction { UserReports.selectAll().first { it[UserReports.bio] == "kinder words" } }
        resolveReport(second[UserReports.id], oliveID, ReportAction.CLEAR_BIO)
        assertNull(findUserByID(miloID)?.bio)
        val resolved =
            transaction {
                UserReports.selectAll().single { it[UserReports.id] == second[UserReports.id] }
            }
        assertEquals(ReportResolution.BIO_CLEARED, resolved[UserReports.resolution])
    }

    @Test
    fun `a profile shows personal goals unless hidden, and only shared competitions`() =
        profileTest { client ->
            val (olive, _) = client.register("olive")
            val (milo, miloID) = client.register("milo")
            val (stan, _) = client.register("stan")
            val together = client.competition(olive, miloID)
            val elsewhere = client.competition(stan, miloID)
            upsertCompetitionGoal(together, "apple_steps", "steps", GoalPeriod.DAILY, 1_000)
            upsertCompetitionGoal(elsewhere, "github", "commits", GoalPeriod.WEEKLY, 5)
            upsertGoal(miloID, "apple_steps", "steps", GoalPeriod.DAILY, 5_000)

            val seen: ProfileResponse = client.profile(olive.accessToken, miloID).body()
            assertEquals(true, seen.showsGoals)
            assertEquals(listOf(5_000L), seen.goals.map { it.target })
            // Only the competition olive is in; stan's isn't hers to see.
            assertEquals(listOf(together.toString()), seen.competitionGoals.map { it.competition?.id })

            val off =
                client.put("/api/user/profile-goals") {
                    bearerAuth(milo.accessToken)
                    contentType(ContentType.Application.Json)
                    setBody(UpdateProfileGoalsRequest(false))
                }
            assertEquals(HttpStatusCode.NoContent, off.status)
            assertFalse(client.get("/api/user") { bearerAuth(milo.accessToken) }.body<SelfResponse>().profileGoals)

            val hidden: ProfileResponse = client.profile(olive.accessToken, miloID).body()
            assertFalse(hidden.showsGoals)
            assertEquals(emptyList(), hidden.goals)
            assertEquals(1, hidden.competitionGoals.size)

            // Their own profile still shows them everything.
            val own: ProfileResponse = client.profile(milo.accessToken, miloID).body()
            assertFalse(own.showsGoals)
            assertEquals(1, own.goals.size)
            assertEquals(
                setOf(together.toString(), elsewhere.toString()),
                own.competitionGoals.mapNotNull { it.competition?.id }.toSet(),
            )
        }
}
