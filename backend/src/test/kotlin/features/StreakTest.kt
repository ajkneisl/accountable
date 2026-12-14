package com.accountable.features

import features.goals.Goal
import features.goals.GoalPeriod
import features.goals.GoalRevisions
import features.goals.Goals
import features.goals.MS_PER_DAY
import features.goals.currentWindow
import features.goals.metricByDay
import features.goals.perDayValues
import features.goals.progressFor
import features.goals.sumInRange
import features.goals.sumMetric
import features.goals.upsertGoal
import features.streak.DayStatus
import features.streak.currentStreak
import features.goals.dayMask
import features.streak.streakFor
import features.streak.StreakDayGoal
import features.streak.StreakGoal
import features.competition.CompetitionGoalRevisions
import features.competition.CompetitionGoals
import features.competition.CompetitionMembers
import features.competition.Competitions
import features.competition.createCompetition
import features.competition.joinCompetition
import features.competition.upsertCompetitionGoal
import features.streak.streakDays
import features.streak.streakHistory
import integrations.GitHubTable
import integrations.LeetCodeTable
import integrations.ScreenTimeTable
import integrations.api.UserIntegrations
import integrations.api.startOfUtcDay
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.deleteAll
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import user.Users
import user.createUser
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Unit tests for the streak/goal aggregation math. These exercise the in-memory aggregation path
 * ([metricByDay] + [sumInRange]) that replaced the per-day SQL queries, pinning the day/week window
 * semantics so the optimization can't silently drift from the original behavior.
 *
 * All users are created in UTC so day starts are exact (no DST), letting day offsets be computed by
 * plain millisecond arithmetic. `now` is fixed at Wed 2024-01-10 12:00 UTC; 2024-01-01 and
 * 2024-01-08 are both Mondays, so offset -9 is the Monday two weeks back.
 */
class StreakTest {

    private val now = Instant.parse("2024-01-10T12:00:00Z").toEpochMilli()
    private val today = startOfUtcDay(now)

    /** Start-of-day epoch [offset] days from today (negative = past). Exact in UTC. */
    private fun dayStart(offset: Int): Long = today + offset * MS_PER_DAY

    @BeforeTest
    fun setupDb() {
        Database.connect(
            url = "jdbc:h2:mem:streak-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
            driver = "org.h2.Driver",
            user = "sa",
            password = "",
        )
        transaction {
            SchemaUtils.create(
                Users,
                UserIntegrations,
                Goals,
                GoalRevisions,
                Competitions,
                CompetitionMembers,
                CompetitionGoals,
                CompetitionGoalRevisions,
                GitHubTable,
                LeetCodeTable,
                ScreenTimeTable,
            )
            CompetitionGoalRevisions.deleteAll()
            CompetitionGoals.deleteAll()
            CompetitionMembers.deleteAll()
            Competitions.deleteAll()
            UserIntegrations.deleteAll()
            GitHubTable.deleteAll()
            ScreenTimeTable.deleteAll()
            LeetCodeTable.deleteAll()
            GoalRevisions.deleteAll()
            Goals.deleteAll()
            Users.deleteAll()
        }
    }

    private fun newUser(): UUID =
        createUser("u${UUID.randomUUID().toString().take(8)}", "${UUID.randomUUID()}@e.com", "hash", "UTC").id

    private fun seedGithub(userID: UUID, offset: Int, commits: Long) = transaction {
        GitHubTable.insert {
            it[GitHubTable.userID] = userID
            it[date] = dayStart(offset)
            it[GitHubTable.commits] = commits
        }
    }

    private fun seedLeetEasy(userID: UUID, offset: Int, easy: Long) = transaction {
        LeetCodeTable.insert {
            it[LeetCodeTable.userID] = userID
            it[date] = dayStart(offset)
            it[LeetCodeTable.easy] = easy
            it[medium] = 0
            it[hard] = 0
        }
    }

    private fun seedScreenTime(userID: UUID, offset: Int, minutes: Long) = transaction {
        ScreenTimeTable.insert {
            it[ScreenTimeTable.userID] = userID
            it[date] = dayStart(offset)
            it[ScreenTimeTable.minutes] = minutes
        }
    }

    /** Move every goal of [userID] to [createdAt]: [upsertGoal] stamps the real clock, not [now]. */
    private fun backdateGoals(userID: UUID, createdAt: Long = dayStart(-30)) = transaction {
        Goals.update({ Goals.userID eq userID }) { it[Goals.createdAt] = createdAt }
    }

    /** [this] personal goals as [currentStreak] counts them, each from when it was made. */
    private fun List<Goal>.counted() = map { StreakGoal(it, it.createdAt) }

    /** Connect screen time for [userID], as the app's first import does. */
    private fun connectScreenTime(userID: UUID) = transaction {
        UserIntegrations.insert {
            it[UserIntegrations.userID] = userID
            it[integration] = "screen_time"
            it[externalID] = "apple_screen_time"
        }
    }

    private fun dailyScreenTimeLimit(userID: UUID, target: Long) =
        Goal(userID, "screen_time", "minutes", GoalPeriod.DAILY, target, now)

    private fun dailyCommitGoal(userID: UUID, target: Long = 1) =
        Goal(userID, "github", "commits", GoalPeriod.DAILY, target, now)

    private fun weeklyEasyGoal(userID: UUID, target: Long) =
        Goal(userID, "leetcode", "easy", GoalPeriod.WEEKLY, target, now)

    // --- pure helpers ---

    @Test
    fun `sumInRange sums only keys in the half-open window`() {
        val map = mapOf(0L to 1L, 100L to 2L, 200L to 4L, 300L to 8L)
        assertEquals(6L, map.sumInRange(100L, 300L)) // 100 and 200, not 300
        assertEquals(0L, map.sumInRange(400L, 500L))
        assertEquals(15L, map.sumInRange(0L, 301L))
    }

    @Test
    fun `currentWindow daily is the calendar day`() {
        val (start, end) = currentWindow(GoalPeriod.DAILY, now, ZoneOffset.UTC)
        assertEquals(today, start)
        assertEquals(today + MS_PER_DAY, end)
    }

    @Test
    fun `currentWindow weekly starts on Monday`() {
        val (start, end) = currentWindow(GoalPeriod.WEEKLY, now, ZoneOffset.UTC)
        assertEquals(dayStart(-2), start) // Mon 2024-01-08
        assertEquals(dayStart(5), end) // Mon 2024-01-15
    }

    // --- metricByDay ---

    @Test
    fun `metricByDay buckets each day and omits absent days`() = runBlocking {
        val user = newUser()
        seedGithub(user, -1, 3)
        seedGithub(user, 0, 5)
        val map = metricByDay(user, dailyCommitGoal(user), dayStart(-2), dayStart(1))
        assertEquals(mapOf(dayStart(-1) to 3L, today to 5L), map)
    }

    @Test
    fun `metricByDay is empty for an unregistered metric`() = runBlocking {
        val user = newUser()
        val bogus = Goal(user, "github", "nope", GoalPeriod.DAILY, 1, now)
        assertEquals(emptyMap(), metricByDay(user, bogus, dayStart(-7), dayStart(1)))
    }

    // --- sumMetric / progressFor ---

    @Test
    fun `sumMetric and progressFor agree on the current daily window`() = runBlocking {
        val user = newUser()
        seedGithub(user, 0, 4)
        seedGithub(user, -1, 9) // outside today's window
        val goal = dailyCommitGoal(user)
        assertEquals(4L, sumMetric(user, goal, today, today + MS_PER_DAY))
        assertEquals(4L, progressFor(user, goal, now))
    }

    @Test
    fun `progressFor on a weekly goal sums the whole week`() = runBlocking {
        val user = newUser()
        // current week is Mon -2 .. Sun +4; seed three days inside it
        seedLeetEasy(user, -2, 1)
        seedLeetEasy(user, -1, 2)
        seedLeetEasy(user, 0, 3)
        assertEquals(6L, progressFor(user, weeklyEasyGoal(user, target = 5), now))
    }

    // --- perDayValues ---

    @Test
    fun `perDayValues returns oldest-first with zeros for missing days`() = runBlocking {
        val user = newUser()
        seedGithub(user, 0, 5)
        seedGithub(user, -2, 2)
        val vals = perDayValues(user, dailyCommitGoal(user), days = 4, now = now)
        // offsets -3, -2, -1, 0
        assertEquals(listOf(0L, 2L, 0L, 5L), vals)
    }

    // --- streakFor: daily ---

    @Test
    fun `streakFor counts consecutive passing days and stops at the first miss`() = runBlocking {
        val user = newUser()
        for (offset in 0 downTo -4) seedGithub(user, offset, 1) // today..-4 pass, -5 absent
        assertEquals(5, streakFor(user, listOf(dailyCommitGoal(user)), now))
    }

    @Test
    fun `streakFor holds yesterday's run while today is unfinished`() = runBlocking {
        val user = newUser()
        seedGithub(user, 0, 1)
        for (offset in -1 downTo -3) seedGithub(user, offset, 5)
        assertEquals(3, streakFor(user, listOf(dailyCommitGoal(user, target = 2)), now))
    }

    @Test
    fun `streakFor counts today once it passes`() = runBlocking {
        val user = newUser()
        for (offset in 0 downTo -3) seedGithub(user, offset, 5)
        assertEquals(4, streakFor(user, listOf(dailyCommitGoal(user, target = 2)), now))
    }

    @Test
    fun `streakFor is 0 when neither today nor yesterday passed`() = runBlocking {
        val user = newUser()
        seedGithub(user, 0, 1)
        seedGithub(user, -2, 5)
        assertEquals(0, streakFor(user, listOf(dailyCommitGoal(user, target = 2)), now))
    }

    @Test
    fun `streakFor counts screen time days at or under the limit`() = runBlocking {
        val user = newUser()
        connectScreenTime(user)
        seedScreenTime(user, 0, 60)
        seedScreenTime(user, -1, 120) // exactly the limit still passes
        seedScreenTime(user, -2, 121)
        assertEquals(2, streakFor(user, listOf(dailyScreenTimeLimit(user, target = 120)), now))
    }

    @Test
    fun `a screen time limit fails without screen time connected`() = runBlocking {
        // Nothing synced reads as 0 minutes, which is under any limit: it mustn't pass.
        val user = newUser()
        assertEquals(0, streakFor(user, listOf(dailyScreenTimeLimit(user, target = 120)), now))

        connectScreenTime(user)
        for (offset in 0 downTo -2) seedScreenTime(user, offset, 30)
        seedScreenTime(user, -3, 200)
        assertEquals(3, streakFor(user, listOf(dailyScreenTimeLimit(user, target = 120)), now))
    }

    @Test
    fun `streakDays marks an unconnected limit as missed`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "screen_time", "minutes", GoalPeriod.DAILY, 120)
        backdateGoals(user)
        val yesterday = streakDays(user, days = 2, now = now).first()
        assertEquals(DayStatus.MISS, yesterday.status)
        assertEquals(
            listOf(StreakDayGoal("screen_time", "minutes", GoalPeriod.DAILY, 0, 120, false)),
            yesterday.goals,
        )
    }

    @Test
    fun `streakFor leaves today out once screen time goes over the limit`() = runBlocking {
        val user = newUser()
        connectScreenTime(user)
        seedScreenTime(user, 0, 200)
        seedScreenTime(user, -1, 30)
        seedScreenTime(user, -2, 121)
        // The day isn't over, so yesterday's run stands until midnight.
        assertEquals(1, streakFor(user, listOf(dailyScreenTimeLimit(user, target = 120)), now))
    }

    @Test
    fun `streakFor returns 0 for no goals`() = runBlocking {
        assertEquals(0, streakFor(newUser(), emptyList(), now))
    }

    @Test
    fun `streakFor stops once the day dips below the floor`() = runBlocking {
        val user = newUser()
        for (offset in 0 downTo -9) seedGithub(user, offset, 1)
        // floor at the start of -5 keeps offsets 0..-5 (6 days) and rejects -6
        val streak = streakFor(user, listOf(dailyCommitGoal(user)), now, floor = dayStart(-5))
        assertEquals(6, streak)
    }

    // --- currentStreak: goal creation ---

    @Test
    fun `currentStreak starts on the day the goal was made`() = runBlocking {
        val user = newUser()
        for (offset in 0 downTo -9) seedGithub(user, offset, 1)
        // Made partway through day -2: that day counts, nothing before it does.
        val goal = Goal(user, "github", "commits", GoalPeriod.DAILY, 1, dayStart(-2) + 3_600_000)
        assertEquals(3, currentStreak(user, listOf(goal).counted(), now))
    }

    @Test
    fun `currentStreak for a goal made today counts today once it passes`() = runBlocking {
        val user = newUser()
        for (offset in -1 downTo -5) seedGithub(user, offset, 1)
        val goal = Goal(user, "github", "commits", GoalPeriod.DAILY, 1, now)
        assertEquals(0, currentStreak(user, listOf(goal).counted(), now))
        seedGithub(user, 0, 1)
        assertEquals(1, currentStreak(user, listOf(goal).counted(), now))
    }

    @Test
    fun `a newer goal doesn't cut short the run of an older one`() = runBlocking {
        val user = newUser()
        for (offset in 0 downTo -9) seedGithub(user, offset, 1)
        for (offset in 0 downTo -1) seedLeetEasy(user, offset, 1)
        val goals =
            listOf(
                Goal(user, "github", "commits", GoalPeriod.DAILY, 1, dayStart(-5)),
                // Made yesterday; it would miss every day before that, having no problems solved.
                Goal(user, "leetcode", "easy", GoalPeriod.DAILY, 1, dayStart(-1)),
            )
        assertEquals(6, currentStreak(user, goals.counted(), now))
    }

    // --- streakFor: required days ---
    // `now` is a Wednesday, so offsets 0, -2, -5, -7 are Wed, Mon, Fri, Wed.

    private fun mwfCommitGoal(userID: UUID) =
        Goal(userID, "github", "commits", GoalPeriod.DAILY, 1, now, requiredDays = dayMask(listOf(0, 2, 4)))

    @Test
    fun `rest days neither break a streak nor add to it`() = runBlocking {
        val user = newUser()
        for (offset in listOf(0, -2, -5, -7)) seedGithub(user, offset, 1)
        assertEquals(4, streakFor(user, listOf(mwfCommitGoal(user)), now))
    }

    @Test
    fun `a missed required day still ends the streak`() = runBlocking {
        val user = newUser()
        for (offset in listOf(0, -5, -7)) seedGithub(user, offset, 1) // Monday missed
        assertEquals(1, streakFor(user, listOf(mwfCommitGoal(user)), now))
    }

    @Test
    fun `an unfinished required today holds the run through rest days`() = runBlocking {
        val user = newUser()
        for (offset in listOf(-2, -5)) seedGithub(user, offset, 1)
        assertEquals(2, streakFor(user, listOf(mwfCommitGoal(user)), now))
    }

    @Test
    fun `a goal due every day is unaffected by rest day handling`() = runBlocking {
        val user = newUser()
        for (offset in listOf(0, -1, -2)) seedGithub(user, offset, 1)
        assertEquals(3, streakFor(user, listOf(dailyCommitGoal(user)), now))
    }

    @Test
    fun `streakHistory marks days with nothing due as NONE`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "github", "commits", GoalPeriod.DAILY, 1, requiredDays = dayMask(listOf(0)))
        backdateGoals(user)
        seedGithub(user, -2, 1)
        assertEquals(
            listOf(DayStatus.ON, DayStatus.NONE, DayStatus.NONE),
            streakHistory(user, 3, now),
        )
    }

    // --- streakFor: weekly interaction ---

    @Test
    fun `streakFor never breaks on the in-progress current week`() = runBlocking {
        val user = newUser()
        // daily passes for the whole current week, weekly goal has zero progress this week
        for (offset in 0 downTo -2) seedGithub(user, offset, 1) // Wed..Mon of current week
        val goals = listOf(dailyCommitGoal(user), weeklyEasyGoal(user, target = 100))
        // -3 (Sun, previous week) has no commits -> daily miss ends it; current week not penalized
        assertEquals(3, streakFor(user, goals, now))
    }

    @Test
    fun `streakFor counts through a completed week that met its weekly target`() = runBlocking {
        val user = newUser()
        for (offset in 0 downTo -9) seedGithub(user, offset, 1) // daily passes -9..0
        for (offset in -9..-3) seedLeetEasy(user, offset, 1) // previous week sum = 7
        val goals = listOf(dailyCommitGoal(user), weeklyEasyGoal(user, target = 5))
        // walks 0..-9 (10 days); -10 has no commits -> daily miss
        assertEquals(10, streakFor(user, goals, now))
    }

    @Test
    fun `streakFor breaks at a completed week that missed its weekly target`() = runBlocking {
        val user = newUser()
        for (offset in 0 downTo -9) seedGithub(user, offset, 1)
        for (offset in -9..-6) seedLeetEasy(user, offset, 1) // previous week sum = 4 < 5
        val goals = listOf(dailyCommitGoal(user), weeklyEasyGoal(user, target = 5))
        // current week days (0,-1,-2) pass; -3 enters the failed previous week -> stop at 3
        assertEquals(3, streakFor(user, goals, now))
    }

    // --- competition goals ---

    @Test
    fun `the streak counts competition goals from when the user joined`() = runBlocking {
        val owner = newUser()
        val user = newUser()
        val competition = createCompetition(owner, "Test")
        upsertCompetitionGoal(competition.id, "leetcode", "easy", GoalPeriod.DAILY, 1)
        transaction {
            CompetitionGoals.update({ CompetitionGoals.competitionID eq competition.id }) {
                it[CompetitionGoals.createdAt] = dayStart(-30)
            }
        }
        upsertGoal(user, "github", "commits", GoalPeriod.DAILY, 1)
        backdateGoals(user)
        for (offset in 0 downTo -9) seedGithub(user, offset, 1)
        // LeetCode only from day -2 on: before then the competition goal would have missed.
        for (offset in 0 downTo -2) seedLeetEasy(user, offset, 1)
        assertEquals(10, currentStreak(user, now))

        // Joined on day -2, so the competition goal counts from then and the run holds.
        joinCompetition(user, competition.id)
        transaction {
            CompetitionMembers.update({ CompetitionMembers.userID eq user }) {
                it[CompetitionMembers.joinedAt] = dayStart(-2)
            }
        }
        assertEquals(10, currentStreak(user, now))
        assertEquals(
            StreakDayGoal("leetcode", "easy", GoalPeriod.DAILY, 1, 1, true, "Test"),
            streakDays(user, days = 1, now = now).single().goals.single { it.competition != null },
        )

        // Had they joined on day -4, the competition goal misses day -3 and the run ends there.
        transaction {
            CompetitionMembers.update({ CompetitionMembers.userID eq user }) {
                it[CompetitionMembers.joinedAt] = dayStart(-4)
            }
        }
        assertEquals(3, currentStreak(user, now))
    }

    // --- streakHistory ---

    @Test
    fun `streakHistory reports per-day status oldest first with today as TODAY`() = runBlocking {
        val user = newUser()
        runBlocking { upsertGoal(user, "github", "commits", GoalPeriod.DAILY, 1) }
        backdateGoals(user)
        seedGithub(user, 0, 1)
        seedGithub(user, -1, 1)
        seedGithub(user, -2, 1)
        // offsets -4,-3,-2,-1,0
        val history = streakHistory(user, days = 5, now = now)
        assertEquals(
            listOf(
                DayStatus.MISS,
                DayStatus.MISS,
                DayStatus.ON,
                DayStatus.ON,
                DayStatus.TODAY,
            ),
            history,
        )
    }

    @Test
    fun `streakHistory shows nothing before the goal was made`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "github", "commits", GoalPeriod.DAILY, 1)
        backdateGoals(user, createdAt = dayStart(-1) + 3_600_000)
        for (offset in 0 downTo -4) seedGithub(user, offset, 1)
        assertEquals(
            listOf(DayStatus.NONE, DayStatus.NONE, DayStatus.NONE, DayStatus.ON, DayStatus.TODAY),
            streakHistory(user, days = 5, now = now),
        )
    }

    @Test
    fun `streakHistory is all NONE when the user has no goals`() = runBlocking {
        val history = streakHistory(newUser(), days = 3, now = now)
        assertEquals(List(3) { DayStatus.NONE }, history)
    }
    @Test
    fun `streakDays says which goals decided each day`() = runBlocking {
        // 2024-01-10 is a Wednesday, so offset -3 (Sunday) ends last week.
        val user = newUser()
        upsertGoal(user, "github", "commits", GoalPeriod.DAILY, 2)
        upsertGoal(user, "leetcode", "easy", GoalPeriod.WEEKLY, 5)
        backdateGoals(user)
        seedGithub(user, -1, 1)
        seedGithub(user, -2, 3)
        seedGithub(user, -3, 2)
        seedLeetEasy(user, -3, 3)

        val days = streakDays(user, days = 4, now = now)
        assertEquals(listOf(dayStart(-3), dayStart(-2), dayStart(-1), dayStart(0)), days.map { it.date })

        // Last week: the daily goal was met, but the weekly one fell short, so the day missed.
        val sunday = days[0]
        assertEquals(DayStatus.MISS, sunday.status)
        assertEquals(
            listOf(
                StreakDayGoal("github", "commits", GoalPeriod.DAILY, 2, 2, true),
                StreakDayGoal("leetcode", "easy", GoalPeriod.WEEKLY, 3, 5, false),
            ),
            sunday.goals,
        )

        // This week: only the daily goal is checked so far.
        assertEquals(DayStatus.ON, days[1].status)
        assertEquals(listOf(StreakDayGoal("github", "commits", GoalPeriod.DAILY, 3, 2, true)), days[1].goals)
        assertEquals(DayStatus.MISS, days[2].status)
        assertEquals(listOf(StreakDayGoal("github", "commits", GoalPeriod.DAILY, 1, 2, false)), days[2].goals)
    }

    /** Record that [goal], on github commits, had [target] for every week before [validUntil]. */
    private fun reviseCommits(goal: Goal, target: Long, validUntil: Long) = transaction {
        GoalRevisions.insert {
            it[goalID] = goal.id
            it[GoalRevisions.userID] = goal.userID
            it[integration] = "github"
            it[metric] = "commits"
            it[GoalRevisions.period] = goal.period
            it[GoalRevisions.validUntil] = validUntil
            it[GoalRevisions.target] = target
        }
    }

    @Test
    fun `an edit to a daily goal leaves earlier weeks judged by the old target`() = runBlocking {
        // Raised from 1 to 2 commits a day this week (Monday is offset -2).
        val user = newUser()
        val goal = upsertGoal(user, "github", "commits", GoalPeriod.DAILY, 2)
        backdateGoals(user)
        reviseCommits(goal, 1, dayStart(-2))
        for (offset in -5..-3) seedGithub(user, offset, 1)
        for (offset in -2..-1) seedGithub(user, offset, 2)

        // Last week's single commits still met the goal as it was then.
        assertEquals(5, currentStreak(user, now))
        val days = streakDays(user, days = 4, now = now)
        assertEquals(StreakDayGoal("github", "commits", GoalPeriod.DAILY, 1, 1, true), days[0].goals.single())
        assertEquals(StreakDayGoal("github", "commits", GoalPeriod.DAILY, 2, 2, true), days[1].goals.single())
    }

    @Test
    fun `an edit to a weekly goal leaves last week judged by the old target`() = runBlocking {
        // Raised from 3 to 10 commits a week this week: last week's 3 still met it.
        val user = newUser()
        val goal = upsertGoal(user, "github", "commits", GoalPeriod.WEEKLY, 10)
        backdateGoals(user, createdAt = dayStart(-9))
        reviseCommits(goal, 3, dayStart(-2))
        seedGithub(user, -4, 3)

        val sunday = streakDays(user, days = 4, now = now)[0]
        assertEquals(DayStatus.ON, sunday.status)
        assertEquals(listOf(StreakDayGoal("github", "commits", GoalPeriod.WEEKLY, 3, 3, true)), sunday.goals)
        assertEquals(10, currentStreak(user, now))
    }
}
