package com.accountable.features

import auth.UserIdentities
import auth.JwtConfig
import auth.Totp
import auth.RegisterRequest
import auth.TokenResponse
import configureModule
import features.competition.CompetitionGoalRevisions
import features.competition.CompetitionGoals
import features.competition.CompetitionMembers
import features.competition.CompetitionSummary
import features.competition.Competitions
import features.competition.CreateCompetitionRequest
import features.competition.joinCompetition
import features.moderation.AdminReport
import features.moderation.ReportAction
import features.moderation.ReportReason
import features.moderation.ReportResolution
import features.moderation.ReportUserRequest
import features.moderation.ResolveReportRequest
import features.moderation.UserReports
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.deleteAll
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import user.ImageKind
import user.ImageStorage
import user.Images
import user.LocalImageStorage
import user.RefreshTokens
import user.SelfResponse
import user.Users
import user.findUserByID
import user.setAvatarVersion
import user.Activity
import features.feed.FeedCommentMentions
import features.feed.FeedCommentLikes
import features.feed.FeedComments
import features.feed.FeedLikes
import features.feed.FeedPosts
import features.goals.GoalPeriod
import features.goals.GoalRevisions
import features.goals.Goals
import features.habits.HabitCheckins
import features.habits.Habits
import features.moderation.AdminStats
import integrations.api.UserIntegrations
import notifications.PushDevices
import notifications.PushPlatform
import org.jetbrains.exposed.sql.insert

class AdminTest {
    private lateinit var dir: File
    private lateinit var original: ImageStorage

    @BeforeTest
    fun setup() {
        Database.connect(
            url = "jdbc:h2:mem:admin-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
            driver = "org.h2.Driver",
            user = "sa",
            password = "",
        )
        transaction {
            SchemaUtils.create(
                Users,
                RefreshTokens,
                UserIdentities,
                Competitions,
                CompetitionMembers,
                CompetitionGoals,
                CompetitionGoalRevisions,
                UserReports,
                Goals,
                GoalRevisions,
                Habits,
                HabitCheckins,
                FeedPosts,
                FeedLikes,
                FeedComments,
                FeedCommentMentions,
                FeedCommentLikes,
                UserIntegrations,
                PushDevices,
            )
            PushDevices.deleteAll()
            UserIntegrations.deleteAll()
            FeedCommentLikes.deleteAll()
            FeedCommentMentions.deleteAll()
            FeedComments.deleteAll()
            FeedLikes.deleteAll()
            FeedPosts.deleteAll()
            HabitCheckins.deleteAll()
            Habits.deleteAll()
            GoalRevisions.deleteAll()
            Goals.deleteAll()
            UserReports.deleteAll()
            CompetitionGoalRevisions.deleteAll()
            CompetitionGoals.deleteAll()
            CompetitionMembers.deleteAll()
            Competitions.deleteAll()
            RefreshTokens.deleteAll()
            Users.deleteAll()
        }
        Activity.reset()
        dir = Files.createTempDirectory("admin").toFile()
        original = Images.storage
        Images.storage = LocalImageStorage(dir)
    }

    @AfterTest
    fun teardown() {
        Images.storage = original
        dir.deleteRecursively()
    }

    private fun adminTest(block: suspend ApplicationTestBuilder.(HttpClient) -> Unit) =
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

    /**
     * Make [id] an admin with two-factor set up, and return a session token verified with a code,
     * as the moderation page has after entering one.
     */
    private fun makeAdmin(id: UUID, username: String): String {
        val now = System.currentTimeMillis()
        transaction {
            Users.update({ Users.id eq id }) {
                it[isAdmin] = true
                it[totpSecret] = Totp.newSecret()
                it[totpEnabledAt] = now - 1_000
            }
        }
        return JwtConfig.issueMfaAccessToken(id, username, now)
    }

    /** [owner] starts a competition and [others] join it, so they can report each other. */
    private suspend fun HttpClient.competition(owner: String, vararg others: UUID) {
        val competition: CompetitionSummary =
            post("/api/competitions") {
                bearerAuth(owner)
                contentType(ContentType.Application.Json)
                setBody(CreateCompetitionRequest("Steps"))
            }.body()
        others.forEach { joinCompetition(it, UUID.fromString(competition.id)) }
    }

    private suspend fun HttpClient.report(token: String, userID: UUID, reason: ReportReason) {
        val res =
            post("/api/users/$userID/report") {
                bearerAuth(token)
                contentType(ContentType.Application.Json)
                setBody(ReportUserRequest(reason))
            }
        assertEquals(HttpStatusCode.NoContent, res.status)
    }

    private suspend fun HttpClient.reports(token: String, resolved: Boolean = false): HttpResponse =
        get("/api/admin/reports?resolved=$resolved") { bearerAuth(token) }

    private suspend fun HttpClient.resolve(token: String, id: String, action: ReportAction) =
        post("/api/admin/reports/$id/resolve") {
            bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(ResolveReportRequest(action))
        }

    @Test
    fun `only an admin's own session gets in`() = adminTest { client ->
        val (oliveSession, oliveID) = client.register("olive")
        val (milo, miloID) = client.register("milo")
        val olive = makeAdmin(oliveID, "olive")

        assertEquals(HttpStatusCode.Forbidden, client.reports(milo).status)
        assertEquals(HttpStatusCode.Unauthorized, client.reports("not.a.jwt").status)
        assertEquals(HttpStatusCode.OK, client.reports(olive).status)

        // Signing in with a password alone isn't enough: the session needs a code.
        assertEquals(HttpStatusCode.Forbidden, client.reports(oliveSession).status)
        // Nor is a code from before two-factor was last set up, or one that's too old.
        val early = System.currentTimeMillis() - 60_000
        assertEquals(
            HttpStatusCode.Forbidden,
            client.reports(JwtConfig.issueMfaAccessToken(oliveID, "olive", early)).status,
        )

        // The admin's billboard link can read, but not as a moderator.
        val display = JwtConfig.issueDisplayToken(oliveID, "olive")
        assertEquals(HttpStatusCode.Forbidden, client.reports(display).status)

        // Nor can a non-admin act.
        assertEquals(
            HttpStatusCode.Forbidden,
            client.delete("/api/admin/users/$oliveID") { bearerAuth(milo) }.status,
        )

        val self: SelfResponse = client.get("/api/user") { bearerAuth(olive) }.body()
        assertTrue(self.isAdmin)
        val other: SelfResponse = client.get("/api/user") { bearerAuth(milo) }.body()
        assertFalse(other.isAdmin)
        assertTrue(findUserByID(miloID) != null)
    }

    @Test
    fun `removing a picture closes every report of it`() = adminTest { client ->
        val (_, adminID) = client.register("admin")
        val (olive, _) = client.register("olive")
        val (nora, noraID) = client.register("nora")
        val (_, milo) = client.register("milo")
        val admin = makeAdmin(adminID, "admin")
        client.competition(olive, milo, noraID)

        val picture = byteArrayOf(1, 2, 3)
        Images.storage.put(ImageKind.AVATAR, milo, picture)
        setAvatarVersion(milo, 42L)
        client.report(olive, milo, ReportReason.AVATAR)
        client.report(nora, milo, ReportReason.AVATAR)

        val open: List<AdminReport> = client.reports(admin).body()
        assertEquals(2, open.size)
        val first = open.first()
        assertEquals("milo", first.reported.username)
        assertFalse(first.changedSince)

        // The kept copy is served to admins.
        val kept = client.get("/api/admin/reports/${first.id}/picture") { bearerAuth(admin) }
        assertEquals(HttpStatusCode.OK, kept.status)
        assertContentEquals(picture, kept.readRawBytes())

        // A picture report can't reset a name.
        assertEquals(
            HttpStatusCode.BadRequest,
            client.resolve(admin, first.id, ReportAction.RESET_USERNAME).status,
        )
        assertEquals(
            HttpStatusCode.NoContent,
            client.resolve(admin, first.id, ReportAction.REMOVE_PICTURE).status,
        )

        assertNull(findUserByID(milo)!!.avatarVersion)
        assertNull(Images.storage.get(ImageKind.AVATAR, milo))
        assertEquals(0, client.reports(admin).body<List<AdminReport>>().size)
        val resolved: List<AdminReport> = client.reports(admin, resolved = true).body()
        assertEquals(2, resolved.size)
        assertTrue(resolved.all { it.resolution == ReportResolution.PICTURE_REMOVED })
        assertTrue(resolved.all { it.resolvedBy == "admin" })

        // Resolving it again is refused.
        assertEquals(
            HttpStatusCode.BadRequest,
            client.resolve(admin, first.id, ReportAction.DISMISS).status,
        )
    }

    @Test
    fun `a picture changed since the report is left alone`() = adminTest { client ->
        val (_, adminID) = client.register("admin")
        val (olive, _) = client.register("olive")
        val (_, milo) = client.register("milo")
        val admin = makeAdmin(adminID, "admin")
        client.competition(olive, milo)

        Images.storage.put(ImageKind.AVATAR, milo, byteArrayOf(1))
        setAvatarVersion(milo, 42L)
        client.report(olive, milo, ReportReason.AVATAR)
        setAvatarVersion(milo, 43L)

        val report = client.reports(admin).body<List<AdminReport>>().single()
        assertTrue(report.changedSince)
        assertEquals(
            HttpStatusCode.BadRequest,
            client.resolve(admin, report.id, ReportAction.REMOVE_PICTURE).status,
        )
        assertEquals(43L, findUserByID(milo)!!.avatarVersion)
        assertEquals(
            HttpStatusCode.NoContent,
            client.resolve(admin, report.id, ReportAction.DISMISS).status,
        )
    }

    @Test
    fun `resetting a name gives a generated one`() = adminTest { client ->
        val (_, adminID) = client.register("admin")
        val (olive, _) = client.register("olive")
        val (_, milo) = client.register("milo")
        val admin = makeAdmin(adminID, "admin")
        client.competition(olive, milo)
        client.report(olive, milo, ReportReason.USERNAME)

        val report = client.reports(admin).body<List<AdminReport>>().single()
        assertEquals("milo", report.reportedUsername)
        assertEquals(
            HttpStatusCode.NoContent,
            client.resolve(admin, report.id, ReportAction.RESET_USERNAME).status,
        )
        val renamed = findUserByID(milo)!!.username
        assertEquals("user_" + milo.toString().replace("-", "").take(8), renamed)

        val resolved = client.reports(admin, resolved = true).body<List<AdminReport>>().single()
        assertEquals(ReportResolution.USERNAME_RESET, resolved.resolution)
        assertEquals("milo", resolved.reportedUsername)
        assertEquals(renamed, resolved.reported.username)
    }

    @Test
    fun `an admin deletes an account, but not another admin's`() = adminTest { client ->
        val (_, adminID) = client.register("admin")
        val (_, otherAdmin) = client.register("mod")
        val (olive, _) = client.register("olive")
        val (_, milo) = client.register("milo")
        val admin = makeAdmin(adminID, "admin")
        makeAdmin(otherAdmin, "mod")
        client.competition(olive, milo)
        client.report(olive, milo, ReportReason.USERNAME)

        assertEquals(
            HttpStatusCode.BadRequest,
            client.delete("/api/admin/users/$otherAdmin") { bearerAuth(admin) }.status,
        )
        assertEquals(
            HttpStatusCode.NoContent,
            client.delete("/api/admin/users/$milo") { bearerAuth(admin) }.status,
        )
        assertNull(findUserByID(milo))
        // Their reports went with them.
        assertEquals(0L, transaction { UserReports.selectAll().count() })
    }

    @Test
    fun `stats count people and what they've made`() = adminTest { client ->
        val (_, adminID) = client.register("admin")
        val admin = makeAdmin(adminID, "admin")
        val (olive, oliveID) = client.register("olive")
        val (_, milo) = client.register("milo")
        client.competition(olive, milo)
        client.report(olive, milo, ReportReason.USERNAME)
        transaction {
            Goals.insert {
                it[userID] = oliveID
                it[integration] = "github"
                it[metric] = "commits"
                it[period] = GoalPeriod.WEEKLY
                it[target] = 10
            }
            listOf(oliveID to "github", milo to "github", milo to "leetcode").forEach { (id, name) ->
                UserIntegrations.insert {
                    it[userID] = id
                    it[integration] = name
                    it[externalID] = "x"
                }
            }
            PushDevices.insert {
                it[token] = "abc"
                it[userID] = milo
                it[platform] = PushPlatform.ANDROID
            }
        }

        // Stats are for admins with a verified session, like the rest.
        assertEquals(
            HttpStatusCode.Forbidden,
            client.get("/api/admin/stats") { bearerAuth(olive) }.status,
        )
        val stats: AdminStats = client.get("/api/admin/stats") { bearerAuth(admin) }.body()

        assertEquals(3, stats.users.total)
        assertEquals(3, stats.users.new7d)
        assertEquals(3, stats.users.active1d)
        assertEquals(1, stats.content.goals)
        assertEquals(1, stats.content.competitions)
        assertEquals(2, stats.content.competitionMembers)
        assertEquals(1, stats.openReports)
        assertEquals("github", stats.integrations.first().name)
        assertEquals(2, stats.integrations.first().count)
        assertEquals(listOf("ANDROID"), stats.platforms.map { it.name })
        assertEquals(setOf("admin", "olive", "milo"), stats.recentlyActive.map { it.username }.toSet())
        assertTrue(stats.recentlyActive.single { it.username == "admin" }.isAdmin)
    }

    @Test
    fun `a person's own requests mark them active, a billboard's don't`() = adminTest { client ->
        val (olive, oliveID) = client.register("olive")
        fun lastActive() = findUserByID(oliveID)!!.lastActiveAt

        // Signing up isn't a request with a token; the first one after is.
        Activity.reset()
        transaction { Users.update({ Users.id eq oliveID }) { it[lastActiveAt] = null } }
        val display = JwtConfig.issueDisplayToken(oliveID, "olive")
        client.get("/api/user") { bearerAuth(display) }
        assertNull(lastActive())

        client.get("/api/user") { bearerAuth(olive) }
        val first = lastActive()
        assertTrue(first != null)

        // Within the interval it isn't written again.
        transaction { Users.update({ Users.id eq oliveID }) { it[lastActiveAt] = 1L } }
        client.get("/api/user") { bearerAuth(olive) }
        assertEquals(1L, lastActive())
    }
}
