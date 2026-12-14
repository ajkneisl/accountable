package dev

import api.Cache
import api.initDb
import api.suspendTransaction
import at.favre.lib.crypto.bcrypt.BCrypt
import features.competition.CompetitionGoals
import features.competition.CompetitionMembers
import features.competition.Competitions
import features.competition.createCompetition
import features.competition.joinCompetition
import features.competition.setCompetitionIcon
import features.competition.upsertCompetitionGoal
import features.feed.syncFeedPosts
import features.goals.EVERY_DAY
import features.goals.GoalPeriod
import features.goals.Goals
import features.goals.MS_PER_DAY
import features.goals.upsertGoal
import features.habits.HabitColor
import features.habits.Habits
import features.habits.createHabit
import features.habits.habitsFor
import features.habits.isDueOn
import features.habits.setCheckin
import integrations.ImportedDistanceDay
import integrations.ImportedScreenTimeDay
import integrations.ImportedSleepDay
import integrations.ImportedStepsDay
import integrations.ImportedWorkout
import integrations.WorkoutType
import integrations.importDistance
import integrations.importScreenTime
import integrations.importSleep
import integrations.importSteps
import integrations.importWorkouts
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.random.Random
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import user.Users
import user.createUser
import user.findUserByUsername
import user.updatePassword
import user.zoneOf

// Demo data for a local database: a cast of users (debug123 among them) with goals, habits,
// competitions, and Apple Health, Screen Time and workout data for the last ten weeks up to now.
//
//   ./gradlew seed
//
// Safe to run again: users, goals, habits and competitions are found by name before anything is
// made, and every day's numbers come from a random seed of the user and the date, so a re-run
// rewrites the same values and only adds the days since the last run. Run it whenever the data has
// gone stale (today's numbers grow with the clock, and every run fills up to the current hour).
//
// The demo users' passwords are reset to SEED_PASSWORD (default below) on every run. debug123 keeps
// whatever password it already has; it only gets SEED_PASSWORD when the seed creates it.
//
// Reads the same DATABASE_URL / DATABASE_USER / DATABASE_PASSWORD as the server, and refuses a
// database that isn't on this machine unless passed --allow-remote.

private const val DEFAULT_PASSWORD = "password123"

/** How many days back the data goes, so last week and the streaks have plenty behind them. */
private const val DAYS = 70

/** Competitions, goals and habits are dated from before the first day of data, so all of it counts. */
private const val BACKDATE_DAYS = DAYS + 7L

/**
 * One member of the cast. [diligence] is roughly the share of days they meet each goal; each week
 * moves it a little so the rankings change from week to week.
 */
private data class Persona(
    val username: String,
    val diligence: Double,
    val workoutsPerWeek: Int,
    /** A throwaway demo account, whose password the seed owns. */
    val demo: Boolean = true,
)

private val CAST =
    listOf(
        Persona("debug123", diligence = 0.8, workoutsPerWeek = 3, demo = false),
        Persona("maya", diligence = 0.9, workoutsPerWeek = 4),
        Persona("priya", diligence = 0.75, workoutsPerWeek = 3),
        Persona("jordan", diligence = 0.6, workoutsPerWeek = 2),
        Persona("sam", diligence = 0.7, workoutsPerWeek = 3),
        Persona("leo", diligence = 0.45, workoutsPerWeek = 1),
    )

private val WORKOUT_TYPES =
    listOf(
        WorkoutType.RUN,
        WorkoutType.CYCLING,
        WorkoutType.WEIGHTLIFTING,
        WorkoutType.HIIT,
        WorkoutType.YOGA,
        WorkoutType.SWIM,
        WorkoutType.WALK,
    )

fun main(args: Array<String>) {
    val url = System.getenv("DATABASE_URL")
    if (url != null && !isLocal(url) && "--allow-remote" !in args) {
        System.err.println("Refusing to seed $url: it isn't on this machine. Pass --allow-remote to anyway.")
        exitProcess(1)
    }
    initDb()
    runBlocking { seed(System.currentTimeMillis()) }
}

private fun isLocal(url: String) = Regex("//(localhost|127\\.0\\.0\\.1|\\[::1])[:/]").containsMatchIn(url)

private suspend fun seed(now: Long) {
    val password = System.getenv("SEED_PASSWORD") ?: DEFAULT_PASSWORD
    val hash = BCrypt.withDefaults().hashToString(12, password.toCharArray())
    val since = now - BACKDATE_DAYS * MS_PER_DAY

    val ids = CAST.associate { it.username to ensureUser(it, hash, since) }
    fun id(username: String) = ids.getValue(username)

    for (persona in CAST) {
        val userID = id(persona.username)
        seedGoals(userID, persona.username == "debug123")
        seedActivity(userID, persona, now)
    }
    seedHabits(id("debug123"), now, since)

    val competitions =
        listOf(
            ensureCompetition(
                owner = id("maya"),
                name = "Fall Fitness Cup",
                icon = "🏃",
                members = listOf("priya", "jordan", "sam", "leo", "debug123").map(::id),
                since = since,
            ) {
                upsertCompetitionGoal(it, "apple_steps", "steps", GoalPeriod.DAILY, 8_000)
                upsertCompetitionGoal(it, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 3)
                upsertCompetitionGoal(it, "apple_sleep", "minutes", GoalPeriod.DAILY, 420)
            },
            ensureCompetition(
                owner = id("jordan"),
                name = "Screens Off",
                icon = "📵",
                members = listOf("maya", "sam", "priya", "debug123").map(::id),
                since = since,
            ) {
                upsertCompetitionGoal(it, "screen_time", "minutes", GoalPeriod.DAILY, 180)
            },
            ensureCompetition(
                owner = id("debug123"),
                name = "Step Squad",
                icon = "👟",
                members = listOf("priya", "leo").map(::id),
                since = since,
            ) {
                upsertCompetitionGoal(it, "apple_steps", "steps", GoalPeriod.DAILY, 10_000)
                upsertCompetitionGoal(it, "apple_steps", "steps", GoalPeriod.WEEKLY, 60_000)
            },
        )

    // Feed cards for today and yesterday, now that everyone's data and goals are in.
    for (userID in ids.values) {
        syncFeedPosts(userID, now)
        Cache.invalidateUser(userID)
    }
    competitions.forEach { Cache.invalidateCompetition(it) }

    println("Seeded ${CAST.size} users, ${competitions.size} competitions and $DAYS days of data.")
    println("Demo logins: ${CAST.filter { it.demo }.joinToString { it.username }} / $password")
    println("debug123 keeps its existing password (or $password if this run created it).")
}

/** The persona's user, made if it's missing, and dated from before the data starts. */
private suspend fun ensureUser(persona: Persona, hash: String, since: Long): UUID {
    val existing = findUserByUsername(persona.username)
    val userID =
        if (existing != null) {
            if (persona.demo) updatePassword(existing.id, hash)
            existing.id
        } else {
            println("Creating ${persona.username}")
            val email = "${persona.username}@demo.beacc.app"
            createUser(persona.username, email, hash, ZoneId.systemDefault().id).id
        }
    suspendTransaction {
        Users.update({ (Users.id eq userID) and (Users.createdAt greater since) }) {
            it[Users.createdAt] = since
        }
    }
    return userID
}

/** Personal goals; debug123 gets one from every source that has data. */
private suspend fun seedGoals(userID: UUID, full: Boolean) {
    upsertGoal(userID, "apple_steps", "steps", GoalPeriod.DAILY, 8_000)
    if (full) {
        upsertGoal(userID, "apple_sleep", "minutes", GoalPeriod.DAILY, 480)
        upsertGoal(userID, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 3)
        upsertGoal(userID, "screen_time", "minutes", GoalPeriod.DAILY, 180)
    } else {
        upsertGoal(userID, "apple_sleep", "minutes", GoalPeriod.DAILY, 420)
    }
    // A goal shows nothing from before it was made, so it's dated from before the data.
    val since = System.currentTimeMillis() - BACKDATE_DAYS * MS_PER_DAY
    suspendTransaction {
        Goals.update({ (Goals.userID eq userID) and (Goals.createdAt greater since) }) {
            it[Goals.createdAt] = since
        }
    }
}

/**
 * Steps, distance, sleep, screen time and workouts for each of the last [DAYS] days and today so
 * far. Every value comes from a [Random] seeded by the user, the date and the metric, so the same
 * day always gets the same numbers.
 */
private suspend fun seedActivity(userID: UUID, persona: Persona, now: Long) {
    val zone = zoneOf(userID)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val steps = mutableListOf<ImportedStepsDay>()
    val distance = mutableListOf<ImportedDistanceDay>()
    val sleep = mutableListOf<ImportedSleepDay>()
    val screenTime = mutableListOf<ImportedScreenTimeDay>()
    val workouts = mutableListOf<ImportedWorkout>()

    for (daysAgo in DAYS downTo 0) {
        val date = today.minusDays(daysAgo.toLong())
        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        // Today is only as far along as the clock.
        val sofar = if (daysAgo == 0) ((now - dayStart).toDouble() / MS_PER_DAY).coerceIn(0.0, 1.0) else 1.0
        val p = chance(persona, date)
        fun rng(metric: String) = Random("${persona.username}:$date:$metric".hashCode())

        val stepRng = rng("steps")
        val daySteps =
            if (stepRng.nextDouble() < p) stepRng.nextLong(8_000, 14_500) else stepRng.nextLong(2_500, 7_900)
        val stepsSoFar = (daySteps * sofar).toLong()
        steps += ImportedStepsDay(dayStart, stepsSoFar)
        distance += ImportedDistanceDay(dayStart, stepsSoFar * 3 / 4)

        // Sleep counts toward the morning it ended.
        val wokeAt = dayStart + 7 * 60 * 60 * 1000
        if (wokeAt <= now) {
            val sleepRng = rng("sleep")
            val minutes =
                if (sleepRng.nextDouble() < p) sleepRng.nextLong(425, 530) else sleepRng.nextLong(300, 415)
            sleep += ImportedSleepDay(wokeAt, minutes)
        }

        // A limit: under 180 minutes is the good day.
        val screenRng = rng("screen")
        val screenMinutes =
            if (screenRng.nextDouble() < p) screenRng.nextLong(60, 175) else screenRng.nextLong(185, 320)
        screenTime += ImportedScreenTimeDay(dayStart, (screenMinutes * sofar).toLong())

        val workoutRng = rng("workout")
        if (workoutRng.nextDouble() < persona.workoutsPerWeek / 7.0 * (p / persona.diligence)) {
            val at = dayStart + workoutRng.nextLong(7, 20) * 60 * 60 * 1000
            if (at <= now) {
                val minutes = workoutRng.nextLong(25, 70)
                workouts +=
                    ImportedWorkout(
                        externalID = "seed:${persona.username}:$date",
                        type = WORKOUT_TYPES[workoutRng.nextInt(WORKOUT_TYPES.size)],
                        durationMin = minutes,
                        calories = minutes * workoutRng.nextLong(7, 12),
                        happenedAt = at,
                    )
            }
        }
    }

    importSteps(userID, steps)
    importDistance(userID, distance)
    importSleep(userID, sleep)
    importScreenTime(userID, screenTime)
    importWorkouts(userID, workouts)
}

/** How likely [persona] is to meet a goal on [date]: their diligence, moved a little each week. */
private fun chance(persona: Persona, date: LocalDate): Double {
    val monday = date.minusDays((date.dayOfWeek.value - 1).toLong())
    val swing = Random("${persona.username}:$monday".hashCode()).nextDouble(-0.15, 0.15)
    return (persona.diligence + swing).coerceIn(0.05, 0.98)
}

/** debug123's habits, checked off on most past days and left open today. */
private suspend fun seedHabits(userID: UUID, now: Long, since: Long) {
    val weekdays = 0b0011111
    val habits =
        listOf(
            Triple("Read 20 minutes", HabitColor.INDIGO, EVERY_DAY),
            Triple("Stretch", HabitColor.TEAL, EVERY_DAY),
            Triple("Meditate", HabitColor.PLUM, weekdays),
        )
    val existing = habitsFor(userID).associateBy { it.name }
    val today = Instant.ofEpochMilli(now).atZone(zoneOf(userID)).toLocalDate()
    for ((name, color, days) in habits) {
        val habitID = existing[name]?.id ?: createHabit(userID, name, color, days).id
        for (daysAgo in DAYS downTo 1) {
            val date = today.minusDays(daysAgo.toLong())
            val done = isDueOn(days, date.dayOfWeek) && Random("$userID:$name:$date".hashCode()).nextDouble() < 0.8
            setCheckin(userID, habitID, date, done)
        }
    }
    suspendTransaction {
        Habits.update({ (Habits.userID eq userID) and (Habits.createdAt greater since) }) {
            it[Habits.createdAt] = since
        }
    }
}

/**
 * The competition [owner] has named [name], made if it's missing, with [members] in it and its
 * goals set by [goals]. It and everyone's membership are dated from before the data starts, since
 * days before someone joined don't count for them.
 */
private suspend fun ensureCompetition(
    owner: UUID,
    name: String,
    icon: String,
    members: List<UUID>,
    since: Long,
    goals: suspend (UUID) -> Unit,
): UUID {
    val existing = suspendTransaction {
        Competitions.selectAll()
            .where { (Competitions.ownerID eq owner) and (Competitions.name eq name) }
            .firstOrNull()
            ?.get(Competitions.id)
    }
    val competitionID = existing ?: createCompetition(owner, name).id
    members.forEach { joinCompetition(it, competitionID) }
    setCompetitionIcon(competitionID, icon)
    goals(competitionID)
    suspendTransaction {
        Competitions.update({
            (Competitions.id eq competitionID) and (Competitions.createdAt greater since)
        }) {
            it[Competitions.createdAt] = since
        }
        CompetitionMembers.update({
            (CompetitionMembers.competitionID eq competitionID) and (CompetitionMembers.joinedAt greater since)
        }) {
            it[CompetitionMembers.joinedAt] = since
        }
        CompetitionGoals.update({
            (CompetitionGoals.competitionID eq competitionID) and (CompetitionGoals.createdAt greater since)
        }) {
            it[CompetitionGoals.createdAt] = since
        }
    }
    return competitionID
}
