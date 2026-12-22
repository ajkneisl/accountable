package com.accountable.notifications

import features.competition.CompetitionGoalRevisions
import features.competition.CompetitionGoals
import features.competition.CompetitionMembers
import features.competition.Competitions
import features.competition.createCompetition
import features.competition.joinCompetition
import features.competition.upsertCompetitionGoal
import features.goals.GoalPeriod
import features.goals.GoalRevisions
import features.goals.Goals
import features.goals.MS_PER_DAY
import features.goals.createGoal
import features.goals.upsertGoal
import features.habits.HabitCheckins
import features.habits.HabitColor
import features.habits.Habits
import features.habits.createHabit
import features.habits.setCheckin
import integrations.AppleFitnessTable
import integrations.AppleFitnessWorkouts
import integrations.AppleHealthImports
import integrations.AppleStepsTable
import integrations.ImportedWorkout
import integrations.WorkoutType
import integrations.importWorkoutsDetailed
import integrations.GitHubTable
import integrations.api.UserIntegrations
import integrations.api.startOfUtcDay
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import notifications.NotificationKind
import notifications.NotificationOptOuts
import notifications.NotificationSends
import notifications.competitionStandings
import notifications.stepsClose
import notifications.screenTimeClose
import notifications.screenTimeUrgentFrom
import notifications.workoutProgress
import notifications.NotificationWorker
import notifications.PushDevices
import notifications.competitionRecap
import features.goals.dayMask
import integrations.AppleSleepTable
import integrations.ScreenTimeTable
import notifications.goalsStatus
import notifications.setEnabled
import notifications.streakRisk
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.deleteAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.upsert
import user.Users
import user.createUser

/**
 * What the scheduled notifications say and when they're due. Users are in UTC so day starts are
 * exact. `now` is Wed 2024-01-10 17:00 UTC; the week before ran Mon 2024-01-01 to Sun 2024-01-07.
 */
class NotificationTest {
    private val now = Instant.parse("2024-01-10T17:00:00Z").toEpochMilli()
    private val today = startOfUtcDay(now)
    private val todayDate = LocalDate.of(2024, 1, 10)

    @BeforeTest
    fun setupDb() {
        Database.connect(
            url = "jdbc:h2:mem:notification-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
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
                Habits,
                HabitCheckins,
                Competitions,
                CompetitionMembers,
                CompetitionGoals,
                CompetitionGoalRevisions,
                PushDevices,
                NotificationOptOuts,
                NotificationSends,
                AppleFitnessWorkouts,
                AppleHealthImports,
                AppleFitnessTable,
                GitHubTable,
                AppleStepsTable,
                AppleSleepTable,
                ScreenTimeTable,
            )
            NotificationOptOuts.deleteAll()
            NotificationSends.deleteAll()
            AppleHealthImports.deleteAll()
            AppleFitnessWorkouts.deleteAll()
            AppleFitnessTable.deleteAll()
            PushDevices.deleteAll()
            CompetitionGoalRevisions.deleteAll()
            CompetitionGoals.deleteAll()
            CompetitionMembers.deleteAll()
            Competitions.deleteAll()
            HabitCheckins.deleteAll()
            Habits.deleteAll()
            GoalRevisions.deleteAll()
            Goals.deleteAll()
            AppleStepsTable.deleteAll()
            AppleSleepTable.deleteAll()
            ScreenTimeTable.deleteAll()
            GitHubTable.deleteAll()
            UserIntegrations.deleteAll()
            Users.deleteAll()
        }
    }

    private fun newUser(name: String = "u${UUID.randomUUID().toString().take(8)}"): UUID =
        createUser(name, "${UUID.randomUUID()}@e.com", "hash", "UTC").id

    /** Record [steps] on the day [offset] days from today (negative = past). */
    /**
     * Move [competitionID], its members' joining and its goals back a month: they stamp the real
     * clock, not [now], and a week from before any of them doesn't count them.
     */
    private fun backdateCompetition(competitionID: UUID) = transaction {
        val then = now - 30 * MS_PER_DAY
        Competitions.update({ Competitions.id eq competitionID }) { it[createdAt] = then }
        CompetitionMembers.update({ CompetitionMembers.competitionID eq competitionID }) { it[joinedAt] = then }
        CompetitionGoals.update({ CompetitionGoals.competitionID eq competitionID }) { it[createdAt] = then }
    }

    private fun seedSteps(userID: UUID, offset: Int, steps: Long) = transaction {
        AppleStepsTable.upsert {
            it[AppleStepsTable.userID] = userID
            it[date] = today + offset * MS_PER_DAY
            it[AppleStepsTable.steps] = steps
        }
    }

    @Test
    fun `each step goal gets its own nudge`() = runBlocking {
        val user = newUser()
        createGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 5_000)
        createGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 10_000)

        seedSteps(user, 0, 4_500)
        assertTrue("5,000" in stepsClose(user, now)!!.body)
        assertNull(stepsClose(user, now))
        seedSteps(user, 0, 9_000)
        assertTrue("10,000" in stepsClose(user, now)!!.body)
    }

    @Test
    fun `goals status lists what's left today`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 10_000)
        upsertGoal(user, "github", "commits", GoalPeriod.WEEKLY, 5)
        createHabit(user, "Read", HabitColor.LIME)
        seedSteps(user, 0, 6_900)

        val push = goalsStatus(user, now)!!
        assertEquals("/goals", push.path)
        // Goals are listed newest first, but both are created within the same millisecond here,
        // so either order is right.
        assertTrue(
            push.body in
                listOf(
                    "0 of 2 goals on track. Still to go: 5 commits this week and 3,100 more steps. " +
                        "Habits left: Read.",
                    "0 of 2 goals on track. Still to go: 3,100 more steps and 5 commits this week. " +
                        "Habits left: Read.",
                ),
            push.body,
        )
    }

    @Test
    fun `goals status celebrates a finished day`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 10_000)
        val habit = createHabit(user, "Read", HabitColor.LIME)
        setCheckin(user, habit.id, todayDate, true)
        seedSteps(user, 0, 10_500)

        assertEquals("Everything's on track today. Nice work.", goalsStatus(user, now)!!.body)
    }

    @Test
    fun `goals status is skipped with nothing to report`() = runBlocking {
        assertNull(goalsStatus(newUser(), now))
    }

    @Test
    fun `streak risk names the streaks that end tonight`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 10_000)
        // upsertGoal stamps the real clock; the streak only counts days since the goal was made.
        transaction {
            Goals.update({ Goals.userID eq user }) { it[Goals.createdAt] = now - 30 * MS_PER_DAY }
        }
        (-3..-1).forEach { seedSteps(user, it, 12_000) }
        seedSteps(user, 0, 4_000)
        val habit = createHabit(user, "Read", HabitColor.LIME)
        setCheckin(user, habit.id, todayDate.minusDays(1), true)
        setCheckin(user, habit.id, todayDate.minusDays(2), true)

        assertEquals(
            "Your 3-day goal streak ends at midnight: 6,000 more steps to go. " +
                "Read (2 days) isn't done yet today.",
            streakRisk(user, now)!!.body,
        )
    }

    /** Record [minutes] asleep on the day [offset] days from today. */
    private fun seedSleep(userID: UUID, offset: Int, minutes: Long) = transaction {
        AppleSleepTable.upsert {
            it[AppleSleepTable.userID] = userID
            it[date] = today + offset * MS_PER_DAY
            it[AppleSleepTable.minutes] = minutes
        }
    }

    @Test
    fun `goals status doesn't ask for more of last night's sleep`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_sleep", "minutes", GoalPeriod.DAILY, 480)
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 10_000)
        seedSleep(user, 0, 450)
        seedSteps(user, 0, 6_900)

        assertEquals(
            "0 of 2 goals on track. Still to go: 3,100 more steps. Off track: sleep.",
            goalsStatus(user, now)!!.body,
        )
    }

    @Test
    fun `goals status lists a broken limit as off track, not still to go`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "screen_time", "minutes", GoalPeriod.DAILY, 120)
        transaction {
            ScreenTimeTable.upsert {
                it[ScreenTimeTable.userID] = user
                it[date] = today
                it[ScreenTimeTable.minutes] = 200
            }
        }

        assertEquals("0 of 1 goals on track. Off track: screen time.", goalsStatus(user, now)!!.body)
    }

    @Test
    fun `streak risk stays quiet when today's sleep fell short`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_sleep", "minutes", GoalPeriod.DAILY, 480)
        (-3..-1).forEach { seedSleep(user, it, 500) }
        seedSleep(user, 0, 450)

        assertNull(streakRisk(user, now))
    }

    /** Every weekday except today, so a goal with this schedule is resting. */
    private fun everyDayButToday(): Int =
        dayMask((0..6).filter { it != todayDate.dayOfWeek.value - 1 })

    @Test
    fun `goals status leaves out a goal that isn't due today`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 10_000, requiredDays = everyDayButToday())
        assertNull(goalsStatus(user, now))

        upsertGoal(user, "github", "commits", GoalPeriod.DAILY, 2)
        assertEquals("0 of 1 goals on track. Still to go: 2 more commits.", goalsStatus(user, now)!!.body)
    }

    @Test
    fun `streak risk stays quiet on a rest day`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 10_000, requiredDays = everyDayButToday())
        (-3..-1).forEach { seedSteps(user, it, 12_000) }

        assertNull(streakRisk(user, now))
    }

    @Test
    fun `streak risk stays quiet once today is done`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 10_000)
        (-3..0).forEach { seedSteps(user, it, 12_000) }

        assertNull(streakRisk(user, now))
    }

    @Test
    fun `competition recap ranks last week`() = runBlocking {
        val winner = newUser("winner")
        val other = newUser("other")
        val competition = createCompetition(winner, "Steps")
        joinCompetition(other, competition.id)
        upsertCompetitionGoal(competition.id, "apple_steps", "steps", GoalPeriod.DAILY, 1_000)
        backdateCompetition(competition.id)
        // Mon–Sun of last week: today (Wed) is offset 0, so last Monday is -9.
        (-9..-3).forEach { seedSteps(winner, it, 1_000) }

        assertEquals(
            "You won last week with 1 of 1 goals hit.",
            competitionRecap(winner, now)!!.body,
        )
        val recap = competitionRecap(other, now)!!
        assertEquals("Steps", recap.title)
        assertEquals("/recap", recap.path)
        assertEquals(
            "You finished 2nd of 2 with 0 of 1 goals hit. winner took 1st with 1.",
            recap.body,
        )
    }

    @Test
    fun `competition recap skips a competition with no one to beat`() = runBlocking {
        val user = newUser()
        val competition = createCompetition(user, "Solo")
        upsertCompetitionGoal(competition.id, "apple_steps", "steps", GoalPeriod.DAILY, 1_000)

        assertNull(competitionRecap(user, now))
    }

    @Test
    fun `competition recap sums up every competition in one push`() = runBlocking {
        val me = newUser("me")
        val rival = newUser("rival")
        val steps = createCompetition(me, "Steps")
        val walks = createCompetition(rival, "Walks")
        joinCompetition(rival, steps.id)
        joinCompetition(me, walks.id)
        upsertCompetitionGoal(steps.id, "apple_steps", "steps", GoalPeriod.DAILY, 1_000)
        upsertCompetitionGoal(walks.id, "apple_steps", "steps", GoalPeriod.DAILY, 5_000)
        backdateCompetition(steps.id)
        backdateCompetition(walks.id)
        // Last week, Mon–Sun: I met Steps' goal every day; only rival met Walks'.
        (-9..-3).forEach { seedSteps(me, it, 1_000) }
        (-9..-3).forEach { seedSteps(rival, it, 5_000) }

        val push = competitionRecap(me, now)!!
        assertEquals("Last week's results", push.title)
        assertEquals("/recap", push.path)
        assertTrue(
            push.body in
                listOf(
                    "You tied for 1st in Steps and finished 2nd of 2 in Walks.",
                    "You finished 2nd of 2 in Walks and tied for 1st in Steps.",
                ),
            push.body,
        )
    }

    @Test
    fun `notifications go out at their local hour unless switched off`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 10_000)

        assertEquals("Goals check-in", NotificationWorker.pushesDue(user, now).single().title)
        assertTrue(NotificationWorker.pushesDue(user, now - 5 * 60 * 60 * 1000).isEmpty())

        setEnabled(user, mapOf(NotificationKind.GOALS_STATUS to false))
        assertTrue(NotificationWorker.pushesDue(user, now).isEmpty())
    }

    @Test
    fun `competition standings rank the week so far`() = runBlocking {
        val leader = newUser("leader")
        val other = newUser("other")
        val competition = createCompetition(leader, "Steps")
        joinCompetition(other, competition.id)
        upsertCompetitionGoal(competition.id, "apple_steps", "steps", GoalPeriod.DAILY, 1_000)
        backdateCompetition(competition.id)
        // Wednesday: on pace means the goal was met on Monday and Tuesday. Today is still open, and
        // a big Monday doesn't make up for a missed Tuesday.
        seedSteps(leader, -2, 1_000)
        seedSteps(leader, -1, 1_000)
        seedSteps(other, -2, 2_500)

        assertEquals(
            "You're in 1st of 2, on pace for 1 of 1 goals.",
            competitionStandings(leader, now)!!.body,
        )
        val standing = competitionStandings(other, now)!!
        assertEquals("/competition/${competition.id}", standing.path)
        assertEquals("You're 2nd of 2, on pace for 0 of 1 goals. leader leads with 1.", standing.body)
    }

    @Test
    fun `competition standings sum up every competition in one push`() = runBlocking {
        val me = newUser("me")
        val rival = newUser("rival")
        val steps = createCompetition(me, "Steps")
        val walks = createCompetition(rival, "Walks")
        joinCompetition(rival, steps.id)
        joinCompetition(me, walks.id)
        upsertCompetitionGoal(steps.id, "apple_steps", "steps", GoalPeriod.DAILY, 1_000)
        upsertCompetitionGoal(walks.id, "apple_steps", "steps", GoalPeriod.DAILY, 5_000)
        backdateCompetition(steps.id)
        backdateCompetition(walks.id)
        seedSteps(me, -2, 1_000)
        seedSteps(me, -1, 1_000)
        seedSteps(rival, -2, 5_000)
        seedSteps(rival, -1, 5_000)

        val push = competitionStandings(me, now)!!
        assertEquals("Competition standings", push.title)
        assertEquals("/competitions", push.path)
        assertTrue(
            push.body in
                listOf(
                    "Steps: tied for 1st, 1 of 1 on pace. Walks: 2nd of 2, 0 of 1 on pace (rival leads with 1).",
                    "Walks: 2nd of 2, 0 of 1 on pace (rival leads with 1). Steps: tied for 1st, 1 of 1 on pace.",
                ),
            push.body,
        )
    }

    @Test
    fun `competition standings go out at 1pm except on Monday`() = runBlocking {
        val user = newUser()
        val competition = createCompetition(user, "Steps")
        joinCompetition(newUser(), competition.id)
        upsertCompetitionGoal(competition.id, "apple_steps", "steps", GoalPeriod.DAILY, 1_000)
        val onePm = now - 4 * 60 * 60 * 1000

        assertEquals("Steps", NotificationWorker.pushesDue(user, onePm).single().title)
        assertTrue(NotificationWorker.pushesDue(user, onePm - 2 * MS_PER_DAY).isEmpty())
    }

    @Test
    fun `workout progress reports the goals today's workout counts toward`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 3, minWorkoutMin = 20)
        upsertGoal(user, "apple_fitness", "calories", GoalPeriod.DAILY, 300)
        val earlier = ImportedWorkout("hk-1", WorkoutType.RUN, 30, 250, now - MS_PER_DAY)
        val run = ImportedWorkout("hk-2", WorkoutType.RUN, 30, 320, now - 60 * 60 * 1000)

        // A workout from an earlier day is a backfill, not news.
        assertNull(workoutProgress(user, importWorkoutsDetailed(user, listOf(earlier)).added, now))

        val push = workoutProgress(user, importWorkoutsDetailed(user, listOf(earlier, run)).added, now)!!
        assertEquals("Workout logged", push.title)
        assertTrue(
            push.body in
                listOf(
                    "2 of 3 workouts this week, 1 to go. You've hit your goal of 300 calories today.",
                    "You've hit your goal of 300 calories today. 2 of 3 workouts this week, 1 to go.",
                ),
            push.body,
        )
    }

    @Test
    fun `workout progress skips a workout too short to count`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 3, minWorkoutMin = 20)
        val walk = ImportedWorkout("hk-1", WorkoutType.WALK, 10, 40, now - 60 * 60 * 1000)

        assertNull(workoutProgress(user, importWorkoutsDetailed(user, listOf(walk)).added, now))
    }

    @Test
    fun `steps close goes out once a day, only when the goal is nearly met`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 10_000)

        seedSteps(user, 0, 7_900)
        assertNull(stepsClose(user, now))

        seedSteps(user, 0, 8_800)
        assertEquals("1,200 more steps to reach 10,000 today.", stepsClose(user, now)!!.body)
        seedSteps(user, 0, 9_400)
        assertNull(stepsClose(user, now))

        // The next day starts over.
        seedSteps(user, 1, 9_000)
        assertEquals("1,000 more steps to reach 10,000 today.", stepsClose(user, now + MS_PER_DAY)!!.body)
        seedSteps(user, 1, 10_500)
        assertNull(stepsClose(user, now + MS_PER_DAY))
    }

    /** Record [minutes] of screen time on the day [offset] days from today. */
    private fun seedScreenTime(userID: UUID, offset: Int, minutes: Long) = transaction {
        ScreenTimeTable.upsert {
            it[ScreenTimeTable.userID] = userID
            it[date] = today + offset * MS_PER_DAY
            it[ScreenTimeTable.minutes] = minutes
        }
    }

    @Test
    fun `screen time close warns once a day as a daily limit runs out`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "screen_time", "minutes", GoalPeriod.DAILY, 120)

        seedScreenTime(user, 0, 80)
        assertNull(screenTimeClose(user, now))
        // The phone should post straight away from 90 minutes, when 30 are left.
        assertEquals(90L, screenTimeUrgentFrom(user, now))

        seedScreenTime(user, 0, 95)
        assertEquals(
            "25m left of your 2h daily limit. Put the phone down to keep the goal.",
            screenTimeClose(user, now)!!.body,
        )
        // Once warned, there's no hurry, and no second warning.
        assertNull(screenTimeUrgentFrom(user, now))
        seedScreenTime(user, 0, 110)
        assertNull(screenTimeClose(user, now))

        // Over the limit, it's lost: nothing to warn about.
        seedScreenTime(user, 1, 130)
        assertNull(screenTimeClose(user, now + MS_PER_DAY))
        assertNull(screenTimeUrgentFrom(user, now + MS_PER_DAY))

        // The next day starts over.
        seedScreenTime(user, 2, 100)
        assertEquals(
            "20m left of your 2h daily limit. Put the phone down to keep the goal.",
            screenTimeClose(user, now + 2 * MS_PER_DAY)!!.body,
        )
    }

    @Test
    fun `screen time close counts a weekly competition limit's other days`() = runBlocking {
        val user = newUser()
        val competition = createCompetition(user, "Offline")
        upsertCompetitionGoal(competition.id, "screen_time", "minutes", GoalPeriod.WEEKLY, 600)
        // Monday and Tuesday this week.
        seedScreenTime(user, -2, 200)
        seedScreenTime(user, -1, 200)
        seedScreenTime(user, 0, 100)

        assertNull(screenTimeClose(user, now))
        // 400 already spent, so close (60 left) comes at 140 minutes today.
        assertEquals(140L, screenTimeUrgentFrom(user, now))

        seedScreenTime(user, 0, 150)
        val push = screenTimeClose(user, now)!!
        assertEquals("50m left of your 10h weekly limit in Offline. Put the phone down to keep the goal.", push.body)
        assertEquals("/competition/${competition.id}", push.path)
    }

    @Test
    fun `screen time warnings switched off ask the phone for no hurry`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "screen_time", "minutes", GoalPeriod.DAILY, 120)
        seedScreenTime(user, 0, 10)
        assertEquals(90L, screenTimeUrgentFrom(user, now))
        setEnabled(user, mapOf(NotificationKind.SCREEN_TIME_CLOSE to false))
        assertNull(screenTimeUrgentFrom(user, now))
    }
}
