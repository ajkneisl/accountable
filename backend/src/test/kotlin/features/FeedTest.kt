package com.accountable.features

import auth.UserIdentities
import api.Error
import auth.RegisterRequest
import auth.TokenResponse
import configureModule
import features.competition.CompetitionGoalRevisions
import features.competition.CompetitionGoals
import features.competition.CompetitionMembers
import features.competition.Competitions
import features.competition.createCompetition
import features.competition.joinCompetition
import features.competition.leaveCompetition
import features.competition.upsertCompetitionGoal
import features.feed.feedPhotosOf
import features.feed.setWorkoutCaption
import features.feed.ChessDetail
import features.feed.DistanceDetail
import features.feed.FeedCursor
import features.feed.FeedCommentMentions
import features.feed.FeedCommentLikes
import features.feed.FeedComments
import features.feed.FeedLikes
import features.feed.FeedPostGoals
import features.feed.FeedPostMentions
import features.feed.FeedPostView
import features.feed.FeedPosts
import features.feed.GitHubDetail
import features.feed.LEGACY_FEED_SOURCES
import features.feed.StatusDetail
import features.feed.WorkoutDetail
import features.feed.deleteStatus
import features.feed.postStatus
import features.feed.statusMentionableFor
import features.feed.deleteWorkoutPost
import features.feed.feedFor
import features.feed.likePost
import features.feed.postLikersFor
import features.feed.syncFeedPosts
import features.feed.unlikePost
import features.goals.GoalPeriod
import features.goals.GoalRevisions
import features.goals.Goals
import features.goals.upsertGoal
import integrations.AppleDistanceTable
import integrations.AppleFitnessTable
import integrations.AppleFitnessWorkouts
import integrations.AppleHealthImports
import integrations.AppleStepsTable
import integrations.ChessComTable
import integrations.GitHubTable
import integrations.ImportedWorkout
import integrations.WorkoutProof
import features.feed.MAX_COMMENT
import features.feed.MAX_COMMENT_PHOTOS
import features.feed.workoutOfPost
import features.feed.addComment
import features.feed.commentLikersFor
import features.feed.commentsFor
import features.feed.deleteComment
import features.feed.likeComment
import features.feed.unlikeComment
import features.feed.mentionableFor
import features.moderation.ReportAction
import features.moderation.ReportReason
import features.moderation.UserReports
import features.moderation.reportComment
import features.moderation.reportCopyID
import features.moderation.reportStatus
import features.moderation.reportCaption
import features.moderation.reportWorkoutPhoto
import features.moderation.resolveReport
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import user.ImageKind
import user.Images
import user.LocalImageStorage
import kotlin.test.AfterTest
import kotlin.test.assertNotNull
import integrations.ScreenTimeTable
import integrations.WorkoutType
import integrations.addWorkout
import integrations.importWorkouts
import integrations.api.IntegrationTable
import integrations.api.UserIntegrations
import integrations.removeWorkout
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
import io.ktor.server.testing.testApplication
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.deleteAll
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.statements.UpdateBuilder
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import user.RefreshTokens
import user.SelfResponse
import user.Users
import user.createUser
import user.updateFeedDetails

private const val DAY_MS = 24L * 60 * 60 * 1000

class FeedTest {
    private val now = System.currentTimeMillis()
    private val todayStart = now - Math.floorMod(now, DAY_MS)
    private val yesterdayStart = todayStart - DAY_MS

    private lateinit var imageDir: java.io.File
    private lateinit var originalImages: user.ImageStorage

    @AfterTest
    fun teardown() {
        Images.storage = originalImages
        imageDir.deleteRecursively()
    }

    @BeforeTest
    fun setup() {
        imageDir = java.nio.file.Files.createTempDirectory("feed-images").toFile()
        originalImages = Images.storage
        Images.storage = LocalImageStorage(imageDir)
        Database.connect(
            url = "jdbc:h2:mem:feed-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
            driver = "org.h2.Driver",
            user = "sa",
            password = "",
        )
        transaction {
            SchemaUtils.create(
                Users,
                RefreshTokens,
                UserIdentities,
                UserIntegrations,
                Goals,
                GoalRevisions,
                Competitions,
                CompetitionMembers,
                CompetitionGoals,
                CompetitionGoalRevisions,
                GitHubTable,
                ChessComTable,
                AppleStepsTable,
                AppleDistanceTable,
                ScreenTimeTable,
                AppleFitnessTable,
                AppleFitnessWorkouts,
                AppleHealthImports,
                FeedPosts,
                FeedPostGoals,
                FeedPostMentions,
                FeedLikes,
                FeedComments,
                FeedCommentMentions,
                FeedCommentLikes,
                UserReports,
            )
            UserReports.deleteAll()
            FeedCommentLikes.deleteAll()
            FeedCommentMentions.deleteAll()
            FeedComments.deleteAll()
            FeedLikes.deleteAll()
            FeedPostGoals.deleteAll()
            FeedPostMentions.deleteAll()
            FeedPosts.deleteAll()
            AppleHealthImports.deleteAll()
            AppleFitnessWorkouts.deleteAll()
            AppleFitnessTable.deleteAll()
            ScreenTimeTable.deleteAll()
            AppleDistanceTable.deleteAll()
            AppleStepsTable.deleteAll()
            ChessComTable.deleteAll()
            GitHubTable.deleteAll()
            CompetitionGoalRevisions.deleteAll()
            CompetitionGoals.deleteAll()
            CompetitionMembers.deleteAll()
            Competitions.deleteAll()
            GoalRevisions.deleteAll()
            Goals.deleteAll()
            UserIntegrations.deleteAll()
            RefreshTokens.deleteAll()
            Users.deleteAll()
        }
    }

    private fun newUser(): UUID =
        createUser("u${UUID.randomUUID().toString().take(8)}", "${UUID.randomUUID()}@e.com", "hash", "UTC").id

    /** Two users in one competition with a shared goal on [integration]. */
    private suspend fun pair(
        integration: String = "github",
        metric: String = "commits",
        period: GoalPeriod = GoalPeriod.WEEKLY,
        target: Long = 5,
    ): Triple<UUID, UUID, UUID> {
        val actor = newUser()
        val viewer = newUser()
        val competition = createCompetition(actor, "Rivals").id
        joinCompetition(viewer, competition)
        upsertCompetitionGoal(competition, integration, metric, period, target)
        // Joining is stamped with the clock; anything after this is newer than both joins.
        Thread.sleep(5)
        return Triple(actor, viewer, competition)
    }

    private fun <T : IntegrationTable> row(
        table: T,
        userID: UUID,
        date: Long,
        fill: T.(UpdateBuilder<*>) -> Unit,
    ) = transaction {
        table.insert {
            it[table.userID] = userID
            it[table.date] = date
            table.fill(it)
        }
    }

    private fun commits(
        userID: UUID,
        count: Long,
        date: Long = todayStart,
        repos: String? = null,
        private: Long = 0,
    ) =
        row(GitHubTable, userID, date) {
            it[GitHubTable.commits] = count
            it[GitHubTable.repos] = repos
            it[GitHubTable.privateCommits] = private
        }

    private fun setCommits(userID: UUID, count: Long) = transaction {
        GitHubTable.update({ GitHubTable.userID eq userID }) { it[GitHubTable.commits] = count }
    }

    private fun steps(userID: UUID, count: Long, date: Long = todayStart) =
        row(AppleStepsTable, userID, date) { it[AppleStepsTable.steps] = count }

    private fun chess(userID: UUID, games: Long, wins: Long, draws: Long) =
        row(ChessComTable, userID, todayStart) {
            it[ChessComTable.games] = games
            it[ChessComTable.wins] = wins
            it[ChessComTable.draws] = draws
        }

    private fun distance(userID: UUID, meters: Long) =
        row(AppleDistanceTable, userID, todayStart) { it[AppleDistanceTable.meters] = meters }

    private fun screenTime(userID: UUID, minutes: Long, date: Long) =
        row(ScreenTimeTable, userID, date) { it[ScreenTimeTable.minutes] = minutes }

    private suspend fun posts(viewer: UUID): List<FeedPostView> = feedFor(viewer, null, 50).posts

    private suspend fun syncNow(userID: UUID) = syncFeedPosts(userID, System.currentTimeMillis())

    // --- profiles

    @Test
    fun `a profile's feed is that person's cards, and their personal goals unless hidden`() = runBlocking {
        val (actor, viewer) = pair()
        val stranger = newUser()
        upsertGoal(actor, "apple_steps", "steps", GoalPeriod.DAILY, 1_000)
        Thread.sleep(5)
        commits(actor, 3)
        steps(actor, 2_000)
        syncNow(actor)
        commits(viewer, 2)
        syncNow(viewer)

        fun ids(posts: List<FeedPostView>) = posts.map { it.integration }.toSet()

        // The home feed only has what the competition shares; the personal steps goal isn't there.
        assertEquals(setOf("github"), ids(posts(viewer).filter { it.actor.userID == actor.toString() }))

        // The profile adds the card the personal goal earned, with that goal on it.
        val profile = feedFor(viewer, null, 50, actor = actor).posts
        assertTrue(profile.all { it.actor.userID == actor.toString() })
        assertEquals(setOf("github", "apple_steps"), ids(profile))
        val chip = profile.single { it.integration == "apple_steps" }.goals.single()
        assertNull(chip.competitionID)
        assertEquals(1_000L, chip.target)

        // Hidden, it's back to what the feed shares.
        transaction { Users.update({ Users.id eq actor }) { it[Users.profileGoals] = false } }
        assertEquals(setOf("github"), ids(feedFor(viewer, null, 50, actor = actor).posts))

        // Someone who shares nothing with them sees nothing, and they see all their own.
        assertTrue(feedFor(stranger, null, 50, actor = actor).posts.isEmpty())
        assertEquals(setOf("github", "apple_steps"), ids(feedFor(actor, null, 50, actor = actor).posts))
    }

    // --- publishing

    @Test
    fun `syncing twice leaves one unchanged card`() = runBlocking {
        val (actor) = pair()
        commits(actor, 3)
        syncFeedPosts(actor, now)
        val first = posts(actor).single()
        syncFeedPosts(actor, now + 60_000)
        val second = posts(actor).single()
        assertEquals(first.id, second.id)
        assertEquals(first.lastActivityAt, second.lastActivityAt)
    }

    @Test
    fun `a card grows and rises without losing its likes`() = runBlocking {
        val (actor, viewer) = pair()
        commits(actor, 3)
        syncNow(actor)
        val card = posts(viewer).single()
        likePost(viewer, UUID.fromString(card.id))

        setCommits(actor, 7)
        Thread.sleep(5)
        syncNow(actor)

        val grown = posts(viewer).single()
        assertEquals(card.id, grown.id)
        assertEquals(7L, (grown.detail as GitHubDetail).commits)
        assertEquals(1L, grown.likeCount)
        assertTrue(grown.lastActivityAt > card.lastActivityAt)
    }

    @Test
    fun `a source without a goal does not post`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 100)
        commits(user, 3)
        syncFeedPosts(user, now)
        assertTrue(posts(user).isEmpty())
    }

    @Test
    fun `a card goes away when its activity does`() = runBlocking {
        val (actor) = pair()
        commits(actor, 3)
        syncNow(actor)
        assertEquals(1, posts(actor).size)
        setCommits(actor, 0)
        syncNow(actor)
        assertTrue(posts(actor).isEmpty())
    }

    @Test
    fun `github names the busiest repos and sums the rest`() = runBlocking {
        val (actor) = pair()
        val repos =
            """[{"repo":"a/one","commits":4},{"repo":"a/two","commits":3},""" +
                """{"repo":"a/three","commits":2},{"repo":"a/four","commits":1}]"""
        commits(actor, 150, repos = repos)
        syncFeedPosts(actor, now)
        val detail = posts(actor).single().detail as GitHubDetail
        assertEquals(listOf("a/one", "a/two", "a/three"), detail.repos.map { it.repo })
        assertEquals(141L, detail.otherCommits)
    }

    @Test
    fun `github counts private work apart from the rest`() = runBlocking {
        val (actor) = pair()
        commits(actor, 10, repos = """[{"repo":"a/one","commits":4}]""", private = 5)
        syncFeedPosts(actor, now)
        val detail = posts(actor).single().detail as GitHubDetail
        assertEquals(10L, detail.commits)
        assertEquals(5L, detail.privateCommits)
        assertEquals(1L, detail.otherCommits)
    }

    @Test
    fun `rows from before repos existed show only the count`() = runBlocking {
        val (actor) = pair()
        commits(actor, 5, repos = null)
        syncFeedPosts(actor, now)
        val detail = posts(actor).single().detail as GitHubDetail
        assertTrue(detail.repos.isEmpty())
        assertEquals(5L, detail.otherCommits)
    }

    // --- goal-met sources

    @Test
    fun `steps post only once a goal is met`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 10_000)
        steps(user, 9_000)
        syncFeedPosts(user, now)
        assertTrue(posts(user).isEmpty())

        transaction { AppleStepsTable.update { it[AppleStepsTable.steps] = 10_500 } }
        syncFeedPosts(user, now)
        assertEquals(1, posts(user).size)
    }

    @Test
    fun `chess posts whenever games were played, with how they went`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "chess_com", "games", GoalPeriod.DAILY, 10)
        chess(user, games = 0, wins = 0, draws = 0)
        syncFeedPosts(user, now)
        assertTrue(posts(user).isEmpty())

        transaction {
            ChessComTable.update {
                it[ChessComTable.games] = 5
                it[ChessComTable.wins] = 3
                it[ChessComTable.draws] = 1
            }
        }
        syncFeedPosts(user, now)
        assertEquals(ChessDetail(games = 5, wins = 3, draws = 1, losses = 1), posts(user).single().detail)
    }

    @Test
    fun `distance posts only once a goal is met, whichever unit it was set in`() = runBlocking {
        val user = newUser()
        // 3 miles, held in metres like every distance goal.
        upsertGoal(user, "apple_distance", "mi", GoalPeriod.DAILY, 4_828)
        distance(user, 4_000)
        syncFeedPosts(user, now)
        assertTrue(posts(user).isEmpty())

        transaction { AppleDistanceTable.update { it[AppleDistanceTable.meters] = 5_000 } }
        syncFeedPosts(user, now)
        val detail = posts(user).single().detail
        assertEquals(DistanceDetail(5_000), detail)
        assertEquals("5.0 km (3.1 mi)", detail.summary())
    }

    @Test
    fun `an app only gets cards for the sources it knows`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "chess_com", "games", GoalPeriod.DAILY, 1)
        upsertGoal(user, "github", "commits", GoalPeriod.WEEKLY, 5)
        chess(user, games = 2, wins = 1, draws = 0)
        commits(user, 3)
        syncFeedPosts(user, now)

        // An app from before chess existed doesn't say what it knows, and is spared the card.
        assertEquals(
            listOf("github"),
            feedFor(user, null, 50, LEGACY_FEED_SOURCES).posts.map { it.integration },
        )
        assertEquals(
            setOf("github", "chess_com"),
            feedFor(user, null, 50, LEGACY_FEED_SOURCES + "chess_com").posts.map { it.integration }.toSet(),
        )
    }

    @Test
    fun `a weekly goal posts on the day it is crossed, not the days after`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.WEEKLY, 10_000)
        val monday = LocalDate.of(2026, 11, 2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val tuesdayNoon = monday + DAY_MS + DAY_MS / 2
        steps(user, 6_000, monday)
        steps(user, 5_000, monday + DAY_MS)

        syncFeedPosts(user, tuesdayNoon)
        val card = posts(user).single()
        assertEquals("2026-11-03", card.day)
        assertEquals(11_000L, card.goals.single().value)
        assertTrue(card.goals.single().met)

        // A later day's steps don't post again now the goal's been reached.
        steps(user, 5_000, monday + 2 * DAY_MS)
        syncFeedPosts(user, tuesdayNoon + DAY_MS)
        assertEquals(1, posts(user).size)
    }

    @Test
    fun `daily and weekly goals on one metric each read their own window`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 5_000)
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.WEEKLY, 10_000)
        val monday = LocalDate.of(2026, 11, 2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        steps(user, 6_000, monday)
        steps(user, 5_000, monday + DAY_MS)

        syncFeedPosts(user, monday + DAY_MS + DAY_MS / 2)

        val tuesday = posts(user).first { it.day == "2026-11-03" }
        assertEquals(5_000L, tuesday.goals.first { it.period == GoalPeriod.DAILY }.value)
        assertEquals(11_000L, tuesday.goals.first { it.period == GoalPeriod.WEEKLY }.value)
    }

    // --- screen time

    @Test
    fun `screen time does not post while the day is open`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "screen_time", "minutes", GoalPeriod.DAILY, 180)
        screenTime(user, 60, todayStart)
        syncFeedPosts(user, now)
        assertTrue(posts(user).isEmpty())
    }

    @Test
    fun `a day with no screen time data does not count as under the limit`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "screen_time", "minutes", GoalPeriod.DAILY, 180)
        syncFeedPosts(user, now)
        assertTrue(posts(user).isEmpty())
    }

    @Test
    fun `a finished day under the limit posts, and over it does not`() = runBlocking {
        val under = newUser()
        upsertGoal(under, "screen_time", "minutes", GoalPeriod.DAILY, 180)
        screenTime(under, 120, yesterdayStart)
        syncFeedPosts(under, now)
        assertEquals(1, posts(under).size)

        val over = newUser()
        upsertGoal(over, "screen_time", "minutes", GoalPeriod.DAILY, 180)
        screenTime(over, 240, yesterdayStart)
        syncFeedPosts(over, now)
        assertTrue(posts(over).isEmpty())
    }

    // --- workouts

    @Test
    fun `each workout gets a card, and deleting one removes it`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4)
        val run = addWorkout(user, WorkoutType.RUN, 30, 300, System.currentTimeMillis())
        addWorkout(user, WorkoutType.BASKETBALL, 45, 400, System.currentTimeMillis())
        syncNow(user)
        assertEquals(2, posts(user).size)

        val id = UUID.fromString(run.id)
        removeWorkout(user, id)
        deleteWorkoutPost(user, id)
        syncNow(user)
        assertEquals(WorkoutType.BASKETBALL, (posts(user).single().detail as WorkoutDetail).workoutType)
    }

    /** A fixed Monday to build each week's workouts from, UTC. */
    private val monday = LocalDate.of(2026, 11, 2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private val hour = DAY_MS / 24

    private suspend fun workoutProgress(user: UUID, metric: String = "workouts"): Map<WorkoutType?, Long> =
        posts(user).associate { post ->
            (post.detail as WorkoutDetail).workoutType to post.goals.single { it.metric == metric }.value
        }

    @Test
    fun `each workout shows the week as of that workout`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 5)
        val tuesday = monday + DAY_MS
        addWorkout(user, WorkoutType.PICKLEBALL, 30, 100, monday + 8 * hour)
        addWorkout(user, WorkoutType.RUN, 30, 100, tuesday + 8 * hour)
        addWorkout(user, WorkoutType.WEIGHTLIFTING, 30, 100, tuesday + 20 * hour)

        syncFeedPosts(user, tuesday + 21 * hour)

        assertEquals(
            mapOf<WorkoutType?, Long>(
                WorkoutType.PICKLEBALL to 1L,
                WorkoutType.RUN to 2L,
                WorkoutType.WEIGHTLIFTING to 3L,
            ),
            workoutProgress(user),
        )
    }

    @Test
    fun `calories add up workout by workout, and only the one reaching the goal is met`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_fitness", "calories", GoalPeriod.DAILY, 500)
        addWorkout(user, WorkoutType.RUN, 30, 300, monday + 8 * hour)
        addWorkout(user, WorkoutType.WEIGHTLIFTING, 30, 300, monday + 20 * hour)

        syncFeedPosts(user, monday + 21 * hour)

        val goals = posts(user).associate { (it.detail as WorkoutDetail).workoutType to it.goals.single() }
        assertEquals(300L, goals.getValue(WorkoutType.RUN).value)
        assertFalse(goals.getValue(WorkoutType.RUN).met)
        assertEquals(600L, goals.getValue(WorkoutType.WEIGHTLIFTING).value)
        assertTrue(goals.getValue(WorkoutType.WEIGHTLIFTING).met)
    }

    @Test
    fun `a workout shorter than the goal's minimum does not count toward it`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4, minWorkoutMin = 20)
        addWorkout(user, WorkoutType.RUN, 30, 100, monday + 8 * hour)
        addWorkout(user, WorkoutType.WALK, 5, 20, monday + 12 * hour)
        addWorkout(user, WorkoutType.WEIGHTLIFTING, 45, 200, monday + 18 * hour)

        syncFeedPosts(user, monday + 19 * hour)

        assertEquals(
            mapOf<WorkoutType?, Long>(
                WorkoutType.RUN to 1L,
                WorkoutType.WALK to 1L,
                WorkoutType.WEIGHTLIFTING to 2L,
            ),
            workoutProgress(user),
        )
    }

    @Test
    fun `workouts at the same moment still number one by one`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 5)
        addWorkout(user, WorkoutType.RUN, 30, 100, monday + 8 * hour)
        addWorkout(user, WorkoutType.BASKETBALL, 30, 100, monday + 8 * hour)

        syncFeedPosts(user, monday + 9 * hour)

        assertEquals(setOf(1L, 2L), workoutProgress(user).values.toSet())
    }

    @Test
    fun `a workout logged late renumbers the cards after it`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 5)
        val tuesday = monday + DAY_MS
        addWorkout(user, WorkoutType.RUN, 30, 100, tuesday + 8 * hour)
        syncFeedPosts(user, tuesday + 9 * hour)
        assertEquals(1L, workoutProgress(user).getValue(WorkoutType.RUN))

        addWorkout(user, WorkoutType.PICKLEBALL, 30, 100, monday + 8 * hour)
        syncFeedPosts(user, tuesday + 10 * hour)

        assertEquals(
            mapOf<WorkoutType?, Long>(WorkoutType.PICKLEBALL to 1L, WorkoutType.RUN to 2L),
            workoutProgress(user),
        )
    }

    @Test
    fun `a card past the lookback keeps its number`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 5)
        addWorkout(user, WorkoutType.RUN, 30, 100, monday + 8 * hour)
        syncFeedPosts(user, monday + 9 * hour)

        // Three days on, an earlier-in-the-week workout turns up. Monday's card has settled.
        addWorkout(user, WorkoutType.PICKLEBALL, 30, 100, monday + 7 * hour)
        addWorkout(user, WorkoutType.BASKETBALL, 30, 100, monday + 3 * DAY_MS)
        syncFeedPosts(user, monday + 3 * DAY_MS + hour)

        val progress = workoutProgress(user)
        assertEquals(1L, progress.getValue(WorkoutType.RUN))
        assertEquals(3L, progress.getValue(WorkoutType.BASKETBALL))
    }

    @Test
    fun `manual workouts are marked, and count the same as imported ones`() = runBlocking {
        val (actor, viewer) = pair(integration = "apple_fitness", metric = "workouts")
        // Both after the join, or the viewer wouldn't be allowed to see them.
        importWorkouts(
            actor,
            listOf(ImportedWorkout("hk-1", WorkoutType.RUN, 30, 300, System.currentTimeMillis())),
        )
        Thread.sleep(5)
        addWorkout(actor, WorkoutType.WEIGHTLIFTING, 30, 300, System.currentTimeMillis())
        Thread.sleep(5)
        syncNow(actor)

        val cards = posts(viewer).associateBy { (it.detail as WorkoutDetail).workoutType }
        val imported = cards.getValue(WorkoutType.RUN)
        val manual = cards.getValue(WorkoutType.WEIGHTLIFTING)
        assertFalse((imported.detail as WorkoutDetail).manual)
        assertTrue((manual.detail as WorkoutDetail).manual)
        assertEquals(1L, imported.goals.single().value)
        assertEquals(2L, manual.goals.single().value)

        // Turning details off doesn't hide that it was logged by hand.
        updateFeedDetails(actor, false)
        val hidden = posts(viewer).map { it.detail as WorkoutDetail }
        assertTrue(hidden.all { it.workoutType == null })
        assertEquals(1, hidden.count { it.manual })
    }

    @Test
    fun `an old workout does not post`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4)
        addWorkout(user, WorkoutType.RUN, 30, 300, System.currentTimeMillis() - 3 * DAY_MS)
        syncNow(user)
        assertTrue(posts(user).isEmpty())
    }

    // --- who sees what

    @Test
    fun `someone outside the competition sees nothing`() = runBlocking {
        val (actor) = pair()
        commits(actor, 3)
        syncNow(actor)
        assertTrue(posts(newUser()).isEmpty())
    }

    @Test
    fun `leaving a competition stops sharing immediately`() = runBlocking {
        val (actor, viewer, competition) = pair()
        commits(actor, 3)
        syncNow(actor)
        assertEquals(1, posts(viewer).size)
        leaveCompetition(viewer, competition)
        assertTrue(posts(viewer).isEmpty())
    }

    @Test
    fun `cards from before someone joined stay hidden from them`() = runBlocking {
        val (actor, _, competition) = pair()
        commits(actor, 3)
        syncNow(actor)
        Thread.sleep(5)
        val late = newUser()
        joinCompetition(late, competition)
        assertTrue(posts(late).isEmpty())
    }

    @Test
    fun `a source the competition has no goal on stays private`() = runBlocking {
        val (actor, viewer) = pair(integration = "apple_steps", metric = "steps", target = 100)
        upsertGoal(actor, "github", "commits", GoalPeriod.WEEKLY, 1)
        commits(actor, 3)
        syncNow(actor)
        assertEquals(1, posts(actor).size)
        assertTrue(posts(viewer).isEmpty())
    }

    @Test
    fun `personal goal chips are only shown to their owner`() = runBlocking {
        val (actor, viewer, competition) = pair()
        upsertGoal(actor, "github", "commits", GoalPeriod.DAILY, 1)
        commits(actor, 3)
        syncNow(actor)

        assertEquals(2, posts(actor).single().goals.size)
        val seen = posts(viewer).single().goals.single()
        assertEquals("Rivals", seen.competitionName)
        assertEquals(competition.toString(), seen.competitionID)
        assertEquals(GoalPeriod.WEEKLY, seen.period)
    }

    @Test
    fun `a card earned by a private goal does not reach competition members`() = runBlocking {
        val (actor, viewer) =
            pair(integration = "apple_steps", metric = "steps", period = GoalPeriod.DAILY, target = 20_000)
        upsertGoal(actor, "apple_steps", "steps", GoalPeriod.DAILY, 5_000)
        steps(actor, 10_000)
        syncNow(actor)
        assertEquals(1, posts(actor).size)
        assertTrue(posts(viewer).isEmpty())

        transaction { AppleStepsTable.update { it[AppleStepsTable.steps] = 25_000 } }
        syncNow(actor)
        assertEquals(1, posts(viewer).size)
    }

    @Test
    fun `turning details off leaves others only the totals`() = runBlocking {
        val (actor, viewer) = pair()
        commits(actor, 3, repos = """[{"repo":"a/secret","commits":3}]""")
        syncNow(actor)
        assertEquals("a/secret", (posts(viewer).single().detail as GitHubDetail).repos.single().repo)

        updateFeedDetails(actor, false)

        val theirs = posts(viewer).single().detail as GitHubDetail
        assertTrue(theirs.repos.isEmpty())
        assertEquals(3L, theirs.commits)
        assertEquals(3L, theirs.otherCommits)
        // The owner still sees their own.
        assertEquals(1, (posts(actor).single().detail as GitHubDetail).repos.size)
    }

    @Test
    fun `turning details off hides what a workout was`() = runBlocking {
        val (actor, viewer) = pair(integration = "apple_fitness", metric = "workouts")
        addWorkout(actor, WorkoutType.RUN, 30, 300, System.currentTimeMillis())
        syncNow(actor)
        updateFeedDetails(actor, false)
        val detail = posts(viewer).single().detail as WorkoutDetail
        assertNull(detail.workoutType)
        assertNull(detail.durationMin)
        assertNull(detail.calories)
    }

    // --- likes

    @Test
    fun `liking is idempotent`() = runBlocking {
        val (actor, viewer) = pair()
        commits(actor, 3)
        syncNow(actor)
        val id = UUID.fromString(posts(viewer).single().id)

        assertEquals(1L, likePost(viewer, id).likes.likeCount)
        assertEquals(1L, likePost(viewer, id).likes.likeCount)
        assertTrue(posts(viewer).single().likedByMe)
        assertFalse(posts(actor).single().likedByMe)

        assertEquals(0L, unlikePost(viewer, id).likeCount)
        assertEquals(0L, unlikePost(viewer, id).likeCount)
    }

    @Test
    fun `only the first like of a card notifies, even after unliking`() = runBlocking {
        val (actor, viewer) = pair()
        commits(actor, 3)
        syncNow(actor)
        val id = UUID.fromString(posts(viewer).single().id)

        assertTrue(likePost(viewer, id).firstLike)
        assertFalse(likePost(viewer, id).firstLike)
        unlikePost(viewer, id)
        assertFalse(likePost(viewer, id).firstLike)
    }

    @Test
    fun `a card you can't see can't be liked`() = runBlocking {
        val (actor) = pair()
        commits(actor, 3)
        syncNow(actor)
        val id = UUID.fromString(posts(actor).single().id)
        val stranger = newUser()

        assertEquals(404, assertFailsWith<Error> { likePost(stranger, id) }.statusCode)
        assertEquals(404, assertFailsWith<Error> { unlikePost(stranger, id) }.statusCode)
        assertEquals(404, assertFailsWith<Error> { likePost(stranger, UUID.randomUUID()) }.statusCode)
    }

    @Test
    fun `you can like your own card`() = runBlocking {
        val (actor) = pair()
        commits(actor, 3)
        syncNow(actor)
        val id = UUID.fromString(posts(actor).single().id)
        assertEquals(1L, likePost(actor, id).likes.likeCount)
        assertTrue(posts(actor).single().likedByMe)
        assertEquals(0L, unlikePost(actor, id).likeCount)
    }

    @Test
    fun `likers are listed newest first, without people the viewer can't see`() = runBlocking {
        val (actor, viewer) = pair()
        val stranger = newUser()
        // In another of actor's competitions, but not viewer's.
        val outsider = newUser()
        val elsewhere = createCompetition(actor, "Elsewhere").id
        joinCompetition(outsider, elsewhere)
        upsertCompetitionGoal(elsewhere, "github", "commits", GoalPeriod.WEEKLY, 5)
        Thread.sleep(5)
        commits(actor, 3)
        syncNow(actor)
        val postID = UUID.fromString(posts(viewer).single().id)
        val commentID = UUID.fromString(addComment(viewer, postID, "mine").comment.id)
        val hidden = UUID.fromString(addComment(outsider, postID, "who's this?").comment.id)

        for (person in listOf(actor, outsider, viewer)) {
            likePost(person, postID)
            Thread.sleep(5)
        }
        likeComment(viewer, postID, commentID)
        Thread.sleep(5)
        likeComment(actor, postID, commentID)

        // The actor knows everyone; the viewer isn't told who the outsider is, only that they count.
        fun ids(vararg people: UUID) = people.map { it.toString() }
        assertEquals(ids(viewer, outsider, actor), postLikersFor(actor, postID).people.map { it.userID })
        val seen = postLikersFor(viewer, postID)
        assertEquals(ids(viewer, actor), seen.people.map { it.userID })
        assertEquals(3L, seen.likeCount)
        assertEquals(ids(viewer, actor), commentsFor(viewer, postID).likers.map { it.userID })
        assertEquals(
            ids(actor, viewer),
            commentLikersFor(viewer, postID, commentID).people.map { it.userID },
        )

        unlikePost(viewer, postID)
        assertEquals(ids(actor), postLikersFor(viewer, postID).people.map { it.userID })

        assertEquals(404, assertFailsWith<Error> { postLikersFor(stranger, postID) }.statusCode)
        assertEquals(404, assertFailsWith<Error> { commentLikersFor(stranger, postID, commentID) }.statusCode)
        assertFailsWith<Error> { commentLikersFor(viewer, postID, hidden) }
        Unit
    }

    // --- over HTTP, with the real JSON and status codes

    private suspend fun HttpClient.register(username: String): String =
        post("/api/auth/register") {
                contentType(ContentType.Application.Json)
                setBody(RegisterRequest(username, "$username@example.com", "hunter2pass"))
            }
            .body<TokenResponse>()
            .accessToken

    private suspend fun HttpClient.feed(token: String): List<JsonObject> =
        Json.parseToJsonElement(get("/api/feed") { bearerAuth(token) }.bodyAsText())
            .jsonObject
            .getValue("posts")
            .jsonArray
            .map { it.jsonObject }

    @Test
    fun `a logged workout reaches a competitor, who can like it`() = testApplication {
        application { configureModule() }
        val client = createClient {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }
        val actor = client.register("actor")
        val viewer = client.register("viewer")
        val stranger = client.register("stranger")
        val actorID =
            UUID.fromString(client.get("/api/user") { bearerAuth(actor) }.body<SelfResponse>().userID)
        val viewerID =
            UUID.fromString(client.get("/api/user") { bearerAuth(viewer) }.body<SelfResponse>().userID)
        val competition = createCompetition(actorID, "Rivals").id
        joinCompetition(viewerID, competition)
        upsertCompetitionGoal(competition, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4)
        Thread.sleep(5)

        val workout = """{"type":"RUN","durationMin":30,"calories":300}"""
        // An app from before photos is told to update, and a photo is required.
        val old =
            client.post("/api/integrations/apple_fitness/workouts") {
                bearerAuth(actor)
                contentType(ContentType.Application.Json)
                setBody(workout)
            }
        assertEquals(HttpStatusCode.BadRequest, old.status)
        assertEquals(HttpStatusCode.BadRequest, client.logWorkout(actor, workout, photo = null).status)
        assertTrue(client.feed(viewer).isEmpty())

        val created = client.logWorkout(actor, workout, photo = png())
        assertEquals(HttpStatusCode.Created, created.status)
        val workoutID =
            Json.parseToJsonElement(created.bodyAsText()).jsonObject.getValue("id").jsonPrimitive.content

        val card = client.feed(viewer).single()
        val detail = card.getValue("detail").jsonObject
        assertEquals("apple_fitness", detail.getValue("type").jsonPrimitive.content)
        assertEquals("RUN", detail.getValue("workoutType").jsonPrimitive.content)
        val photoID = detail.getValue("photoID").jsonPrimitive.content
        val served = client.get("/api/images/workouts/$photoID")
        assertEquals(HttpStatusCode.OK, served.status)
        assertEquals(ContentType.Image.JPEG, served.contentType()?.withoutParameters())
        val id = card.getValue("id").jsonPrimitive.content

        assertEquals(HttpStatusCode.NotFound, client.put("/api/feed/$id/like") { bearerAuth(stranger) }.status)
        assertEquals(HttpStatusCode.OK, client.put("/api/feed/$id/like") { bearerAuth(actor) }.status)
        val likers = client.get("/api/feed/$id/likes") { bearerAuth(viewer) }
        assertEquals(HttpStatusCode.OK, likers.status)
        assertTrue(likers.bodyAsText().contains(actorID.toString()))
        assertEquals(HttpStatusCode.NotFound, client.get("/api/feed/$id/likes") { bearerAuth(stranger) }.status)
        assertEquals(HttpStatusCode.OK, client.delete("/api/feed/$id/like") { bearerAuth(actor) }.status)
        val liked = client.put("/api/feed/$id/like") { bearerAuth(viewer) }
        assertEquals(HttpStatusCode.OK, liked.status)
        assertTrue(liked.bodyAsText().contains("\"likedByMe\""))
        assertEquals("1", client.feed(actor).single().getValue("likeCount").jsonPrimitive.content)
        assertEquals(HttpStatusCode.OK, client.delete("/api/feed/$id/like") { bearerAuth(viewer) }.status)

        // Turning details off shows through to the competitor straight away.
        val off =
            client.put("/api/user/feed-details") {
                bearerAuth(actor)
                contentType(ContentType.Application.Json)
                setBody("""{"enabled":false}""")
            }
        assertEquals(HttpStatusCode.NoContent, off.status)
        assertFalse(client.get("/api/user") { bearerAuth(actor) }.body<SelfResponse>().feedDetails)
        val hidden = client.feed(viewer).single().getValue("detail").jsonObject
        assertEquals("null", hidden.getValue("workoutType").toString())
        // The proof isn't a detail they can hide.
        assertEquals(photoID, hidden.getValue("photoID").jsonPrimitive.content)

        val removed =
            client.delete("/api/integrations/apple_fitness/workouts/$workoutID") { bearerAuth(actor) }
        assertEquals(HttpStatusCode.NoContent, removed.status)
        assertTrue(client.feed(viewer).isEmpty())
        // The photo goes with the workout.
        assertEquals(HttpStatusCode.NotFound, client.get("/api/images/workouts/$photoID").status)
    }

    /** A small PNG, as a phone's camera would send (after shrinking). */
    private fun png(): ByteArray {
        val img = java.awt.image.BufferedImage(40, 30, java.awt.image.BufferedImage.TYPE_INT_RGB)
        return java.io.ByteArrayOutputStream()
            .also { javax.imageio.ImageIO.write(img, "png", it) }
            .toByteArray()
    }

    private suspend fun HttpClient.logWorkout(token: String, workout: String, photo: ByteArray?) =
        submitFormWithBinaryData(
            url = "/api/integrations/apple_fitness/workouts",
            formData =
                formData {
                    append("workout", workout)
                    if (photo != null) {
                        append(
                            "photo",
                            photo,
                            Headers.build {
                                append(HttpHeaders.ContentType, "image/png")
                                append(HttpHeaders.ContentDisposition, "filename=\"proof.png\"")
                            },
                        )
                    }
                },
        ) {
            bearerAuth(token)
        }

    // --- proof

    @Test
    fun `an imported workout carries its proof, which fills in once but isn't news`() = runBlocking {
        val (actor, viewer) = pair("apple_fitness", "workouts", GoalPeriod.WEEKLY, 4)
        val at = System.currentTimeMillis()
        importWorkouts(actor, listOf(ImportedWorkout("hk-1", WorkoutType.RUN, 30, 300, at)))
        syncNow(actor)
        val bare = posts(viewer).single()
        assertNull((bare.detail as WorkoutDetail).proof)

        val proof = WorkoutProof(142, 171, 5_200, "Apple Watch", "Workout")
        Thread.sleep(5)
        importWorkouts(actor, listOf(ImportedWorkout("hk-1", WorkoutType.RUN, 30, 300, at, proof)))
        syncNow(actor)
        val proved = posts(viewer).single()
        assertEquals(proof, (proved.detail as WorkoutDetail).proof)
        assertEquals(bare.lastActivityAt, proved.lastActivityAt)

        // It only fills in a workout that had none; nonsense is dropped.
        importWorkouts(
            actor,
            listOf(ImportedWorkout("hk-1", WorkoutType.RUN, 30, 300, at, WorkoutProof(heartRateAvg = 90))),
        )
        importWorkouts(
            actor,
            listOf(ImportedWorkout("hk-2", WorkoutType.WALK, 20, 100, at + 1, WorkoutProof(heartRateAvg = 900))),
        )
        syncNow(actor)
        val byType = posts(viewer).associateBy { (it.detail as WorkoutDetail).workoutType }
        assertEquals(proof, (byType.getValue(WorkoutType.RUN).detail as WorkoutDetail).proof)
        assertNull((byType.getValue(WorkoutType.WALK).detail as WorkoutDetail).proof)
    }

    @Test
    fun `a recorded workout's owner can add a photo from its card`() = testApplication {
        application { configureModule() }
        val client = createClient {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }
        val actor = client.register("actor")
        val viewer = client.register("viewer")
        val actorID =
            UUID.fromString(client.get("/api/user") { bearerAuth(actor) }.body<SelfResponse>().userID)
        val viewerID =
            UUID.fromString(client.get("/api/user") { bearerAuth(viewer) }.body<SelfResponse>().userID)
        val competition = createCompetition(actorID, "Rivals").id
        joinCompetition(viewerID, competition)
        upsertCompetitionGoal(competition, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4)
        Thread.sleep(5)

        val imported =
            client.post("/api/integrations/apple_fitness/workouts/import") {
                bearerAuth(actor)
                contentType(ContentType.Application.Json)
                setBody(
                    """{"workouts":[{"externalID":"hk-1","type":"RUN","durationMin":30,""" +
                        """"calories":300,"happenedAt":${System.currentTimeMillis()}}]}"""
                )
            }
        assertEquals(HttpStatusCode.OK, imported.status)
        val card = client.feed(viewer).single()
        val id = card.getValue("id").jsonPrimitive.content
        fun photoOf(post: JsonObject) = post.getValue("detail").jsonObject["photoID"] ?: JsonNull
        assertEquals(JsonNull, photoOf(card))

        // Only its owner can.
        assertEquals(HttpStatusCode.NotFound, client.putPhoto(viewer, id).status)

        val added = client.putPhoto(actor, id)
        assertEquals(HttpStatusCode.OK, added.status)
        val photoID =
            Json.parseToJsonElement(added.bodyAsText()).jsonObject.getValue("photoID").jsonPrimitive.content
        val shown = client.feed(viewer).single()
        assertEquals(photoID, photoOf(shown).jsonPrimitive.content)
        assertEquals(HttpStatusCode.OK, client.get("/api/images/workouts/$photoID").status)
        // It isn't news.
        assertEquals(card.getValue("lastActivityAt"), shown.getValue("lastActivityAt"))

        // Replacing it drops the old one.
        val replaced =
            Json.parseToJsonElement(client.putPhoto(actor, id).bodyAsText())
                .jsonObject.getValue("photoID").jsonPrimitive.content
        assertNotEquals(photoID, replaced)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/images/workouts/$photoID").status)

        // And it can come off again.
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/feed/$id/photo") { bearerAuth(viewer) }.status)
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/feed/$id/photo") { bearerAuth(actor) }.status)
        assertEquals(JsonNull, photoOf(client.feed(viewer).single()))
        assertEquals(HttpStatusCode.NotFound, client.get("/api/images/workouts/$replaced").status)

        // A manual workout keeps the photo it was logged with.
        val logged = client.logWorkout(actor, """{"type":"WALK","durationMin":20,"calories":100}""", png())
        assertEquals(HttpStatusCode.Created, logged.status)
        val manual =
            client.feed(actor)
                .single { it.getValue("detail").jsonObject["manual"]?.jsonPrimitive?.content == "true" }
                .getValue("id").jsonPrimitive.content
        assertEquals(HttpStatusCode.BadRequest, client.putPhoto(actor, manual).status)
        assertEquals(HttpStatusCode.BadRequest, client.delete("/api/feed/$manual/photo") { bearerAuth(actor) }.status)
    }

    @Test
    fun `an older workout's card follows its photo too`() = testApplication {
        application { configureModule() }
        val client = createClient {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }
        val actor = client.register("actor")
        val viewer = client.register("viewer")
        val actorID =
            UUID.fromString(client.get("/api/user") { bearerAuth(actor) }.body<SelfResponse>().userID)
        val viewerID =
            UUID.fromString(client.get("/api/user") { bearerAuth(viewer) }.body<SelfResponse>().userID)
        val competition = createCompetition(actorID, "Rivals").id
        joinCompetition(viewerID, competition)
        upsertCompetitionGoal(competition, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4)
        Thread.sleep(5)
        importWorkouts(
            actorID,
            listOf(ImportedWorkout("hk-1", WorkoutType.RUN, 30, 300, System.currentTimeMillis())),
        )
        syncNow(actorID)
        // Past the window publishing looks back over, so only a direct change reaches the card.
        transaction {
            AppleFitnessWorkouts.update({ AppleFitnessWorkouts.userID eq actorID }) {
                it[happenedAt] = System.currentTimeMillis() - 5L * 24 * 60 * 60 * 1000
            }
        }
        val card = client.feed(viewer).single()
        val id = card.getValue("id").jsonPrimitive.content
        suspend fun shown() =
            (client.feed(viewer).single().getValue("detail").jsonObject["photoID"] ?: JsonNull)
                .jsonPrimitive.contentOrNull
        suspend fun put() =
            Json.parseToJsonElement(client.putPhoto(actor, id).bodyAsText())
                .jsonObject.getValue("photoID").jsonPrimitive.content

        val first = put()
        assertEquals(first, shown())
        val second = put()
        assertNotEquals(first, second)
        assertEquals(second, shown())
        assertEquals(card.getValue("lastActivityAt"), client.feed(viewer).single().getValue("lastActivityAt"))
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/feed/$id/photo") { bearerAuth(actor) }.status)
        assertNull(shown())

        // A moderator taking it down reaches the card as well.
        put()
        reportWorkoutPhoto(viewerID, UUID.fromString(id), null)
        val reportID = transaction { UserReports.selectAll().single()[UserReports.id] }
        resolveReport(reportID, viewerID, ReportAction.REMOVE_PHOTO)
        assertNull(shown())
    }

    @Test
    fun `a comment is only pushed to earlier commenters who can see it`() = runBlocking {
        val (actor, viewer) = pair()
        val outsider = newUser()
        val elsewhere = createCompetition(actor, "Elsewhere").id
        joinCompetition(outsider, elsewhere)
        upsertCompetitionGoal(elsewhere, "github", "commits", GoalPeriod.WEEKLY, 5)
        Thread.sleep(5)
        commits(actor, 3)
        syncNow(actor)
        val postID = UUID.fromString(posts(viewer).single().id)

        addComment(viewer, postID, "hi")
        // They don't share a competition, so neither can see what the other wrote.
        assertTrue(addComment(outsider, postID, "hello").earlierAuthors.isEmpty())
        assertEquals(setOf(viewer, outsider), addComment(actor, postID, "thanks").earlierAuthors)

        // Having left, they can't see the card any more.
        leaveCompetition(outsider, elsewhere)
        assertEquals(setOf(viewer), addComment(actor, postID, "bye").earlierAuthors)
    }

    @Test
    fun `deleting an account lists the photos in the competitions it owns`() = runBlocking {
        val owner = newUser()
        val member = newUser()
        val competition = createCompetition(owner, "Theirs").id
        joinCompetition(member, competition)
        val post = postStatus(member, "look", competition, listOf(png()))
        addComment(member, UUID.fromString(post.id), "again", listOf(png()))
        val elsewhere = postStatus(member, "my own feed", null, listOf(png()))

        val photos = feedPhotosOf(owner).map { it.toString() }
        assertEquals(2, photos.size)
        assertTrue((post.detail as StatusDetail).photoIDs.single() in photos)
        assertTrue((elsewhere.detail as StatusDetail).photoIDs.single() !in photos)
    }

    private suspend fun HttpClient.putPhoto(token: String, postID: String) =
        submitFormWithBinaryData(
            url = "/api/feed/$postID/photo",
            formData =
                formData {
                    append(
                        "photo",
                        png(),
                        Headers.build {
                            append(HttpHeaders.ContentType, "image/png")
                            append(HttpHeaders.ContentDisposition, "filename=\"proof.png\"")
                        },
                    )
                },
        ) {
            method = HttpMethod.Put
            bearerAuth(token)
        }

    // --- comments

    @Test
    fun `comments show on the card to those who can see it and those they can see`() = runBlocking {
        val (actor, viewer) = pair()
        val stranger = newUser()
        // In another of actor's competitions, but not viewer's.
        val outsider = newUser()
        val elsewhere = createCompetition(actor, "Elsewhere").id
        joinCompetition(outsider, elsewhere)
        upsertCompetitionGoal(elsewhere, "github", "commits", GoalPeriod.WEEKLY, 5)
        Thread.sleep(5)
        commits(actor, 3)
        syncNow(actor)
        val postID = UUID.fromString(posts(viewer).single().id)

        assertFailsWith<Throwable> { addComment(stranger, postID, "hi") }
        assertFailsWith<Throwable> { addComment(viewer, postID, "   ") }
        assertFailsWith<Throwable> { addComment(viewer, postID, "a".repeat(MAX_COMMENT + 1)) }

        val first = addComment(viewer, postID, "  Nice work!  ")
        assertEquals("Nice work!", first.comment.text)
        assertEquals(actor, first.postActor)
        assertTrue(first.earlierAuthors.isEmpty())
        val reply = addComment(actor, postID, "thanks")
        assertEquals(setOf(viewer), reply.earlierAuthors)
        addComment(outsider, postID, "who's this?")

        // The viewer sees their own and the actor's, not the outsider's, whom they don't know.
        val card = posts(viewer).single()
        assertEquals(2L, card.commentCount)
        assertEquals(listOf("Nice work!", "thanks"), card.comments.map { it.text })
        assertEquals(listOf(true, false), card.comments.map { it.canDelete })
        assertEquals(3, commentsFor(actor, postID).comments.size)
        assertTrue(commentsFor(actor, postID).comments.all { it.canDelete })

        // Only its author or the card's owner can delete a comment.
        val outsiders = commentsFor(actor, postID).comments.last().id.let(UUID::fromString)
        assertFailsWith<Throwable> { deleteComment(viewer, postID, outsiders) }
        deleteComment(actor, postID, outsiders)
        deleteComment(viewer, postID, UUID.fromString(first.comment.id))
        assertEquals(listOf("thanks"), commentsFor(viewer, postID).comments.map { it.text })
    }

    @Test
    fun `liking a comment is idempotent and shows to everyone who sees it`() = runBlocking {
        val (actor, viewer) = pair()
        commits(actor, 3)
        syncNow(actor)
        val postID = UUID.fromString(posts(viewer).single().id)
        val commentID = UUID.fromString(addComment(viewer, postID, "Nice work!").comment.id)

        val first = likeComment(actor, postID, commentID)
        assertTrue(first.firstLike)
        assertEquals(viewer, first.authorID)
        assertEquals("Nice work!", first.text)
        assertEquals(1L, first.likes.likeCount)
        assertEquals(1L, likeComment(actor, postID, commentID).likes.likeCount)

        val mine = commentsFor(actor, postID).comments.single()
        assertEquals(1L, mine.likeCount)
        assertTrue(mine.likedByMe)
        val theirs = posts(viewer).single().comments.single()
        assertEquals(1L, theirs.likeCount)
        assertFalse(theirs.likedByMe)

        assertEquals(0L, unlikeComment(actor, postID, commentID).likeCount)
        assertEquals(0L, unlikeComment(actor, postID, commentID).likeCount)
        // Liking again doesn't notify a second time.
        assertFalse(likeComment(actor, postID, commentID).firstLike)
    }

    @Test
    fun `a comment you can't see can't be liked, but your own can`() = runBlocking {
        val (actor, viewer) = pair()
        val stranger = newUser()
        // In another of actor's competitions, but not viewer's.
        val outsider = newUser()
        val elsewhere = createCompetition(actor, "Elsewhere").id
        joinCompetition(outsider, elsewhere)
        upsertCompetitionGoal(elsewhere, "github", "commits", GoalPeriod.WEEKLY, 5)
        Thread.sleep(5)
        commits(actor, 3)
        syncNow(actor)
        val postID = UUID.fromString(posts(viewer).single().id)
        val own = UUID.fromString(addComment(viewer, postID, "mine").comment.id)
        val hidden = UUID.fromString(addComment(outsider, postID, "who's this?").comment.id)

        assertEquals(1L, likeComment(viewer, postID, own).likes.likeCount)
        assertEquals(404, assertFailsWith<Error> { likeComment(stranger, postID, own) }.statusCode)
        assertEquals(404, assertFailsWith<Error> { unlikeComment(stranger, postID, own) }.statusCode)
        // A missing comment on a visible card is Error.notFound, as for deleting or reporting one.
        assertEquals(400, assertFailsWith<Error> { likeComment(viewer, postID, hidden) }.statusCode)
        assertEquals(400, assertFailsWith<Error> { likeComment(viewer, postID, UUID.randomUUID()) }.statusCode)

        // Deleting the comment takes its likes with it.
        likeComment(actor, postID, own)
        deleteComment(viewer, postID, own)
        assertEquals(400, assertFailsWith<Error> { unlikeComment(actor, postID, own) }.statusCode)
    }

    @Test
    fun `a comment mentions only people who could see it`() = runBlocking {
        val (actor, viewer, competition) = pair()
        val friend = newUser()
        joinCompetition(friend, competition)
        // Shares a competition with the actor, but not with the viewer.
        val outsider = newUser()
        val elsewhere = createCompetition(actor, "Elsewhere").id
        joinCompetition(outsider, elsewhere)
        upsertCompetitionGoal(elsewhere, "github", "commits", GoalPeriod.WEEKLY, 5)
        val stranger = newUser()
        Thread.sleep(5)
        commits(actor, 3)
        syncNow(actor)
        val postID = UUID.fromString(posts(viewer).single().id)
        val name = { id: UUID -> user.findUserByID(id)!!.username }

        assertEquals(
            setOf(actor, friend).map { it.toString() }.toSet(),
            mentionableFor(viewer, postID).people.map { it.userID }.toSet(),
        )

        val added =
            addComment(
                viewer,
                postID,
                "@${name(actor).uppercase()} and @${name(friend)}, not @${name(outsider)} " +
                    "or @${name(stranger)} or me@${name(friend)}.com or @${name(viewer)}",
            )
        assertEquals(setOf(actor, friend), added.mentioned)
        assertEquals(listOf(actor, friend).map { it.toString() }, added.comment.mentions.map { it.userID })
        assertEquals(
            listOf(actor, friend).map { it.toString() },
            commentsFor(friend, postID).comments.single().mentions.map { it.userID },
        )

        // The outsider can't be mentioned by the viewer, but the actor can mention them; only
        // those who can see the outsider see the mention.
        val reply = addComment(actor, postID, "@${name(outsider)} look")
        assertEquals(setOf(outsider), reply.mentioned)
        assertEquals(1, commentsFor(outsider, postID).comments.last().mentions.size)
        assertTrue(commentsFor(viewer, postID).comments.last().mentions.isEmpty())

        deleteComment(viewer, postID, UUID.fromString(added.comment.id))
        assertEquals(1L, transaction { FeedCommentMentions.selectAll().count() })
    }

    @Test
    fun `a reported comment or photo can be taken down`() = runBlocking {
        val (actor, viewer) = pair("apple_fitness", "workouts", GoalPeriod.WEEKLY, 4)
        val photoID = UUID.randomUUID()
        Images.storage.put(ImageKind.WORKOUT, photoID, png())
        addWorkout(actor, WorkoutType.RUN, 30, 300, System.currentTimeMillis(), photoID = photoID)
        syncNow(actor)
        val postID = UUID.fromString(posts(viewer).single().id)
        val comment = addComment(actor, postID, "rude words").comment

        assertFailsWith<Throwable> { reportWorkoutPhoto(actor, postID, null) }
        reportComment(viewer, postID, UUID.fromString(comment.id), "mean")
        reportComment(viewer, postID, UUID.fromString(comment.id), null)
        reportWorkoutPhoto(viewer, postID, null)
        val reports = transaction { UserReports.selectAll().toList() }
        assertEquals(2, reports.size)
        assertNotNull(Images.storage.get(ImageKind.REPORT, reports.single { it[UserReports.reason] == ReportReason.WORKOUT_PHOTO }[UserReports.id]))

        fun reportOf(reason: ReportReason) = reports.single { it[UserReports.reason] == reason }[UserReports.id]
        resolveReport(reportOf(ReportReason.COMMENT), viewer, ReportAction.DELETE_COMMENT)
        resolveReport(reportOf(ReportReason.WORKOUT_PHOTO), viewer, ReportAction.REMOVE_PHOTO)

        val card = posts(viewer).single()
        assertEquals(0L, card.commentCount)
        assertNull((card.detail as WorkoutDetail).photoID)
        assertNull(Images.storage.get(ImageKind.WORKOUT, photoID))
    }

    @Test
    fun `a comment can be just photos, which go when it does`() = runBlocking {
        val (actor, viewer) = pair()
        val postID = UUID.fromString(postStatus(actor, "hello", null).id)

        assertFailsWith<Error> { addComment(viewer, postID, "", List(MAX_COMMENT_PHOTOS + 1) { png() }) }
        // A bad photo leaves no comment.
        assertFailsWith<Error> { addComment(viewer, postID, "hi", listOf(png(), byteArrayOf(1))) }
        assertTrue(commentsFor(actor, postID).comments.isEmpty())

        val added = addComment(viewer, postID, "  ", listOf(png(), png())).comment
        assertEquals("", added.text)
        assertEquals(2, added.photoIDs.size)
        assertEquals(added.photoIDs, commentsFor(actor, postID).comments.single().photoIDs)
        assertEquals(added.photoIDs, posts(actor).single().comments.single().photoIDs)
        added.photoIDs.forEach { assertNotNull(Images.storage.get(ImageKind.POST, UUID.fromString(it))) }

        deleteComment(actor, postID, UUID.fromString(added.id))
        added.photoIDs.forEach { assertNull(Images.storage.get(ImageKind.POST, UUID.fromString(it))) }
    }

    @Test
    fun `a comment's photos go with its card, its author or the card's owner`() = runBlocking {
        val (actor, viewer) = pair("apple_fitness", "workouts", GoalPeriod.WEEKLY, 4)
        suspend fun commentOn(postID: UUID, author: UUID): UUID =
            UUID.fromString(addComment(author, postID, "look", listOf(png())).comment.photoIDs.single())
        fun stored(photoID: UUID) = Images.storage.get(ImageKind.POST, photoID) != null

        val status = UUID.fromString(postStatus(actor, "hello", null).id)
        val onStatus = commentOn(status, viewer)
        assertTrue(stored(onStatus))
        deleteStatus(actor, status)
        assertFalse(stored(onStatus))

        val workoutID = UUID.randomUUID()
        addWorkout(actor, WorkoutType.RUN, 30, 300, System.currentTimeMillis())
        syncNow(actor)
        val card = posts(viewer).single()
        val onWorkout = commentOn(UUID.fromString(card.id), viewer)
        deleteWorkoutPost(actor, workoutID)
        assertTrue(stored(onWorkout))
        deleteWorkoutPost(actor, workoutOfPost(actor, UUID.fromString(card.id))!!)
        assertFalse(stored(onWorkout))

        val theirs = commentOn(UUID.fromString(postStatus(actor, "mine", null).id), viewer)
        val elsewhere = commentOn(UUID.fromString(postStatus(viewer, "yours", null).id), actor)
        auth.Auth.purgeAccount(actor)
        assertFalse(stored(theirs))
        assertFalse(stored(elsewhere))
    }

    @Test
    fun `a reported comment keeps a copy of its photos`() = runBlocking {
        val (actor, viewer) = pair()
        val postID = UUID.fromString(postStatus(actor, "hello", null).id)
        val comment = addComment(actor, postID, "", listOf(png(), png())).comment
        reportComment(viewer, postID, UUID.fromString(comment.id), null)
        val report = transaction { UserReports.selectAll().single() }
        assertEquals("", report[UserReports.comment])
        assertEquals(2, report[UserReports.postPhotos])

        resolveReport(report[UserReports.id], viewer, ReportAction.DELETE_COMMENT)
        comment.photoIDs.forEach { assertNull(Images.storage.get(ImageKind.POST, UUID.fromString(it))) }
        (0..1).forEach {
            assertNotNull(Images.storage.get(ImageKind.REPORT, reportCopyID(report[UserReports.id], it)))
        }
    }

    // --- captions

    @Test
    fun `a workout can be logged with a caption, or given one from its card`() = testApplication {
        application { configureModule() }
        val client = createClient {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }
        val actor = client.register("actor")
        val viewer = client.register("viewer")
        val actorID =
            UUID.fromString(client.get("/api/user") { bearerAuth(actor) }.body<SelfResponse>().userID)
        val viewerID =
            UUID.fromString(client.get("/api/user") { bearerAuth(viewer) }.body<SelfResponse>().userID)
        val competition = createCompetition(actorID, "Rivals").id
        joinCompetition(viewerID, competition)
        upsertCompetitionGoal(competition, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4)
        Thread.sleep(5)
        fun captionOf(post: JsonObject) =
            (post.getValue("detail").jsonObject["caption"] ?: JsonNull).jsonPrimitive.contentOrNull
        suspend fun put(token: String, id: String, caption: String) =
            client.put("/api/feed/$id/caption") {
                bearerAuth(token)
                contentType(ContentType.Application.Json)
                setBody("""{"caption":"$caption"}""")
            }

        val long = "a".repeat(281)
        assertEquals(
            HttpStatusCode.BadRequest,
            client.logWorkout(actor, """{"type":"WALK","durationMin":20,"calories":0,"caption":"$long"}""", png()).status,
        )
        val logged =
            client.logWorkout(actor, """{"type":"WALK","durationMin":20,"calories":0,"caption":" New shoes "}""", png())
        assertEquals(HttpStatusCode.Created, logged.status)
        val manual = client.feed(viewer).single()
        assertEquals("New shoes", captionOf(manual))

        importWorkouts(
            actorID,
            listOf(ImportedWorkout("hk-1", WorkoutType.RUN, 30, 300, System.currentTimeMillis())),
        )
        syncNow(actorID)
        val card = client.feed(viewer).single { it.getValue("id") != manual.getValue("id") }
        val id = card.getValue("id").jsonPrimitive.content
        suspend fun shown() = client.feed(viewer).single { it.getValue("id").jsonPrimitive.content == id }
        assertNull(captionOf(card))

        // Only its owner can, and it isn't news.
        assertEquals(HttpStatusCode.NotFound, put(viewer, id, "mine now").status)
        assertEquals(HttpStatusCode.BadRequest, put(actor, id, long).status)
        assertEquals(HttpStatusCode.OK, put(actor, id, "Personal best").status)
        assertEquals("Personal best", captionOf(shown()))
        assertEquals(card.getValue("lastActivityAt"), shown().getValue("lastActivityAt"))
        // It's kept with the workout, so publishing again doesn't lose it.
        syncNow(actorID)
        assertEquals("Personal best", captionOf(shown()))

        assertEquals(HttpStatusCode.OK, put(actor, id, "  ").status)
        assertNull(captionOf(shown()))
        syncNow(actorID)
        assertNull(captionOf(shown()))
    }

    @Test
    fun `a reported caption can be taken down, unless it's changed since`() = runBlocking {
        val (actor, viewer) = pair("apple_fitness", "workouts", GoalPeriod.WEEKLY, 4)
        addWorkout(actor, WorkoutType.RUN, 30, 300, System.currentTimeMillis(), caption = "rude words")
        syncNow(actor)
        val postID = UUID.fromString(posts(viewer).single().id)
        fun openReport() = transaction {
            UserReports.selectAll().where { UserReports.resolution.isNull() }.single()[UserReports.id]
        }
        suspend fun caption() = (posts(viewer).single().detail as WorkoutDetail).caption

        assertFailsWith<Throwable> { reportCaption(actor, postID, null) }
        reportCaption(viewer, postID, null)
        reportCaption(viewer, postID, null)
        val first = openReport()
        setWorkoutCaption(postID, "worse words", owner = actor)
        assertFailsWith<Throwable> { resolveReport(first, viewer, ReportAction.REMOVE_CAPTION) }
        resolveReport(first, viewer, ReportAction.DISMISS)

        reportCaption(viewer, postID, null)
        assertFalse(features.moderation.listReports(resolved = false).single().changedSince)
        resolveReport(openReport(), viewer, ReportAction.REMOVE_CAPTION)
        assertNull(caption())
        syncNow(actor)
        assertNull(caption())
    }

    // --- written updates

    @Test
    fun `an update to your own feed reaches everyone you share a competition with`() = runBlocking {
        val author = newUser()
        val friend = newUser()
        val other = newUser()
        val stranger = newUser()
        // No goals in either: written updates don't need one.
        val first = createCompetition(author, "First").id
        joinCompetition(friend, first)
        val second = createCompetition(other, "Second").id
        joinCompetition(author, second)
        Thread.sleep(5)

        val posted = postStatus(author, "  Hit a new PR today!\n\n\n\nFeeling good  ", null)
        assertEquals("status", posted.integration)
        assertEquals(StatusDetail("Hit a new PR today!\n\nFeeling good"), posted.detail)
        assertNull(posted.competition)

        for (viewer in listOf(author, friend, other)) {
            assertEquals(posted.id, posts(viewer).single().id)
        }
        assertTrue(posts(stranger).isEmpty())
        assertEquals(posted.id, feedFor(friend, null, 50, actor = author).posts.single().id)

        // Only the author can delete it, and it's gone for everyone.
        val postID = UUID.fromString(posted.id)
        assertFailsWith<Error> { deleteStatus(friend, postID) }
        deleteStatus(author, postID)
        assertTrue(posts(friend).isEmpty())
        assertTrue(posts(author).isEmpty())
    }

    @Test
    fun `an update to a competition only reaches its members`() = runBlocking {
        val (author, member, competition) = pair()
        val outsider = newUser()
        val elsewhere = createCompetition(outsider, "Elsewhere").id
        joinCompetition(author, elsewhere)
        Thread.sleep(5)

        val posted = postStatus(author, "Who's up for a run?", competition)
        assertEquals(competition.toString(), posted.competition?.id)
        assertEquals("Rivals", posted.competition?.name)

        assertEquals(posted.id, posts(member).single().id)
        assertEquals(competition.toString(), posts(member).single().competition?.id)
        // Sharing a different competition with the author isn't enough.
        assertTrue(posts(outsider).isEmpty())
        assertTrue(feedFor(outsider, null, 50, actor = author).posts.isEmpty())

        // Anyone who can see it can like and comment on it.
        val postID = UUID.fromString(posted.id)
        likePost(member, postID)
        addComment(member, postID, "Count me in")
        assertEquals(1L, posts(author).single().commentCount)

        // Leaving the competition stops sharing it.
        leaveCompetition(member, competition)
        assertTrue(posts(member).isEmpty())
    }

    @Test
    fun `an update can't go to a competition you're not in, or be empty`() = runBlocking {
        val author = newUser()
        val owner = newUser()
        val notMine = createCompetition(owner, "Not mine").id
        assertFailsWith<Error> { postStatus(author, "hi", notMine) }
        assertFailsWith<Error> { postStatus(author, "   \n  ", null) }
        assertFailsWith<Error> { postStatus(author, "five", null, List(5) { png() }) }
        assertFailsWith<Error> { postStatus(author, "", null, listOf("not a picture".toByteArray())) }
        assertFailsWith<Error> { postStatus(author, "x".repeat(501), null) }
        assertTrue(posts(owner).isEmpty())
    }

    @Test
    fun `an update to a competition can mention its members, and only them`() = runBlocking {
        val (author, member, competition) = pair()
        val outsider = newUser()
        val elsewhere = createCompetition(outsider, "Elsewhere").id
        joinCompetition(author, elsewhere)
        Thread.sleep(5)
        val memberName = findUserByIDForTest(member)
        val outsiderName = findUserByIDForTest(outsider)

        // Who can be picked depends on where it's going.
        assertEquals(
            listOf(memberName),
            statusMentionableFor(author, competition).people.map { it.username },
        )
        assertEquals(
            setOf(memberName, outsiderName),
            statusMentionableFor(author, null).people.map { it.username }.toSet(),
        )
        assertFailsWith<Error> { statusMentionableFor(outsider, competition) }

        val posted = postStatus(author, "Nice run @$outsiderName and @${memberName.uppercase()}!", competition)
        // The outsider won't see it, so they're just text.
        assertEquals(listOf(memberName), posted.mentions.map { it.username })
        assertEquals(listOf(memberName), posts(member).single().mentions.map { it.username })

        // To their own feed, both can be named, in the order written.
        val open = postStatus(author, "@$outsiderName @$memberName thanks", null)
        assertEquals(listOf(outsiderName, memberName), open.mentions.map { it.username })
    }

    private fun findUserByIDForTest(id: UUID): String = user.findUserByID(id)!!.username

    @Test
    fun `an update can be just photos, which go when it does`() = runBlocking {
        val (author, member) = pair()
        val posted = postStatus(author, "  ", null, listOf(png(), png()))
        val detail = posted.detail as StatusDetail
        assertEquals("", detail.text)
        assertEquals(2, detail.photoIDs.size)
        val photoIDs = detail.photoIDs.map(UUID::fromString)
        photoIDs.forEach { assertNotNull(Images.storage.get(ImageKind.POST, it)) }
        assertEquals(detail, posts(member).single().detail)

        deleteStatus(author, UUID.fromString(posted.id))
        photoIDs.forEach { assertNull(Images.storage.get(ImageKind.POST, it)) }
    }

    @Test
    fun `a reported update can be deleted by a moderator, photos and all`() = runBlocking {
        val (author, member) = pair()
        val stranger = newUser()
        val posted = postStatus(author, "something rude", null, listOf(png(), png()))
        val postID = UUID.fromString(posted.id)
        val photoIDs = (posted.detail as StatusDetail).photoIDs.map(UUID::fromString)

        assertFailsWith<Error> { reportStatus(author, postID, null) }
        assertFailsWith<Error> { reportStatus(stranger, postID, null) }
        reportStatus(member, postID, "not ok")
        reportStatus(member, postID, null)
        val report = transaction { UserReports.selectAll().single() }
        assertEquals(ReportReason.POST, report[UserReports.reason])
        assertEquals("something rude", report[UserReports.postText])
        assertEquals(2, report[UserReports.postPhotos])
        val reportID = report[UserReports.id]
        // A copy of each photo is kept, in case it's gone by the time anyone looks.
        (0..1).forEach { assertNotNull(Images.storage.get(ImageKind.REPORT, reportCopyID(reportID, it))) }

        resolveReport(reportID, member, ReportAction.DELETE_POST)
        assertTrue(posts(member).isEmpty())
        assertTrue(posts(author).isEmpty())
        photoIDs.forEach { assertNull(Images.storage.get(ImageKind.POST, it)) }
        assertNotNull(Images.storage.get(ImageKind.REPORT, reportID))
        Unit
    }

    @Test
    fun `only a written update can be reported as one`() = runBlocking {
        val (actor, viewer) = pair()
        commits(actor, 3)
        syncNow(actor)
        assertFailsWith<Error> { reportStatus(viewer, UUID.fromString(posts(viewer).single().id), null) }
        Unit
    }

    @Test
    fun `a data card can't be deleted as if it were an update`() = runBlocking {
        val (actor) = pair()
        commits(actor, 3)
        syncNow(actor)
        val card = posts(actor).single()
        assertFailsWith<Error> { deleteStatus(actor, UUID.fromString(card.id)) }
        assertEquals(card.id, posts(actor).single().id)
    }

    @Test
    fun `updates are posted and deleted over HTTP`() = testApplication {
        application { configureModule() }
        val client = createClient {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }
        val author = client.register("status_author")
        val member = client.register("status_member")
        val authorID =
            UUID.fromString(client.get("/api/user") { bearerAuth(author) }.body<SelfResponse>().userID)
        val memberID =
            UUID.fromString(client.get("/api/user") { bearerAuth(member) }.body<SelfResponse>().userID)
        val competition = createCompetition(authorID, "Crew").id
        joinCompetition(memberID, competition)
        Thread.sleep(5)

        val created =
            client.post("/api/feed") {
                bearerAuth(author)
                contentType(ContentType.Application.Json)
                setBody("""{"text":"Morning all","competitionID":"$competition"}""")
            }
        assertEquals(HttpStatusCode.Created, created.status)
        val post = Json.parseToJsonElement(created.bodyAsText()).jsonObject
        val id = post["id"]!!.jsonPrimitive.content
        assertEquals("status", post["detail"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("Crew", post["competition"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        // An app that doesn't list the source doesn't get the card.
        val legacy = Json.parseToJsonElement(client.get("/api/feed") { bearerAuth(member) }.bodyAsText())
        assertTrue(legacy.jsonObject["posts"]!!.jsonArray.isEmpty())
        val current =
            Json.parseToJsonElement(
                client.get("/api/feed?sources=github,status") { bearerAuth(member) }.bodyAsText()
            )
        assertEquals(id, current.jsonObject["posts"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content)

        // With photos, it goes as multipart.
        val withPhoto =
            client.submitFormWithBinaryData(
                url = "/api/feed",
                formData =
                    formData {
                        append("status", """{"text":"Look at this"}""")
                        append(
                            "photo",
                            png(),
                            Headers.build {
                                append(HttpHeaders.ContentType, "image/png")
                                append(HttpHeaders.ContentDisposition, "filename=\"a.png\"")
                            },
                        )
                    },
            ) {
                bearerAuth(author)
            }
        assertEquals(HttpStatusCode.Created, withPhoto.status)
        val photoID =
            Json.parseToJsonElement(withPhoto.bodyAsText())
                .jsonObject["detail"]!!
                .jsonObject["photoIDs"]!!
                .jsonArray
                .single()
                .jsonPrimitive
                .content
        assertEquals(HttpStatusCode.OK, client.get("/api/images/posts/$photoID").status)

        // Comments take photos the same way.
        val comment =
            client.submitFormWithBinaryData(
                url = "/api/feed/$id/comments",
                formData =
                    formData {
                        append("comment", """{"text":""}""")
                        append(
                            "photo",
                            png(),
                            Headers.build {
                                append(HttpHeaders.ContentType, "image/png")
                                append(HttpHeaders.ContentDisposition, "filename=\"a.png\"")
                            },
                        )
                    },
            ) {
                bearerAuth(member)
            }
        assertEquals(HttpStatusCode.Created, comment.status)
        val commentPhoto =
            Json.parseToJsonElement(comment.bodyAsText())
                .jsonObject["photoIDs"]!!
                .jsonArray
                .single()
                .jsonPrimitive
                .content
        assertEquals(HttpStatusCode.OK, client.get("/api/images/posts/$commentPhoto").status)
        val photoPostID = Json.parseToJsonElement(withPhoto.bodyAsText()).jsonObject["id"]!!.jsonPrimitive.content
        val reported =
            client.post("/api/feed/$photoPostID/report") {
                bearerAuth(member)
                contentType(ContentType.Application.Json)
                setBody("""{"details":"spam"}""")
            }
        assertEquals(HttpStatusCode.NoContent, reported.status)

        assertEquals(HttpStatusCode.NotFound, client.delete("/api/feed/$id") { bearerAuth(member) }.status)
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/feed/$id") { bearerAuth(author) }.status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/api/feed/$id") { bearerAuth(author) }.status)
    }

    // --- paging

    @Test
    fun `paging walks every card once, newest first`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4)
        repeat(5) { i -> addWorkout(user, WorkoutType.RUN, 30, 300, System.currentTimeMillis() - i * 1000L) }
        syncNow(user)

        val first = feedFor(user, null, 2)
        val second = feedFor(user, FeedCursor.parse(first.nextCursor!!), 2)
        val third = feedFor(user, FeedCursor.parse(second.nextCursor!!), 2)
        assertNull(third.nextCursor)

        val all = first.posts + second.posts + third.posts
        assertEquals(5, all.distinctBy { it.id }.size)
        assertEquals(all.map { it.lastActivityAt }.sortedDescending(), all.map { it.lastActivityAt })
    }

    @Test
    fun `a card is dated with its owner's local day`() = runBlocking {
        val (actor) = pair()
        commits(actor, 3)
        syncFeedPosts(actor, now)
        val expected = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().toString()
        assertEquals(expected, posts(actor).single().day)
    }
}
