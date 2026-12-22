package features.goals

import api.suspendTransaction
import integrations.AppleDistanceTable
import integrations.AppleFitnessTable
import integrations.AppleFitnessWorkouts
import integrations.AppleSleepTable
import integrations.AppleStepsTable
import integrations.ChessComTable
import integrations.GitHubTable
import integrations.LeetCodeTable
import integrations.ScreenTimeTable
import integrations.api.IntegrationTable
import integrations.api.integrationsFor
import integrations.api.startOfDay
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.jetbrains.exposed.sql.Column
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.selectAll
import user.zoneOf

const val MS_PER_DAY = 24L * 60 * 60 * 1000

/** The international mile, for distance goals set in miles: they're stored in metres. */
const val METERS_PER_MILE = 1609.344

/** Ms-epoch of the start of [this] local date in [zone]. */
private fun LocalDate.startMs(zone: ZoneId): Long =
    atStartOfDay(zone).toInstant().toEpochMilli()

/** The local date in [zone] containing the ms-epoch [now]. */
private fun localDate(now: Long, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

/** Which side of a goal's target counts as meeting it. */
enum class GoalDirection {
    /** Reach the target or more (commits, steps). */
    AT_LEAST,

    /** Stay at or under the target (screen time). */
    AT_MOST,
}

/**
 * A metric a [Goal] can track. Pairs a provider name + metric key with the [IntegrationTable]
 * columns whose per-day values get summed to compute progress, and the [direction] its goals run.
 * A metric over several [columns] counts their total each day (e.g. LeetCode problems of any
 * difficulty).
 */
data class GoalMetric(
    val integration: String,
    val metric: String,
    val table: IntegrationTable,
    val columns: List<Column<Long>>,
    val direction: GoalDirection = GoalDirection.AT_LEAST,
) {
    constructor(
        integration: String,
        metric: String,
        table: IntegrationTable,
        column: Column<Long>,
        direction: GoalDirection = GoalDirection.AT_LEAST,
    ) : this(integration, metric, table, listOf(column), direction)

    /** This metric's value in one day's [row] of [table]. */
    fun valueOf(row: ResultRow): Long = columns.sumOf { row[it] }
}

/** Registry of every metric a user is allowed to set a goal against. */
object GoalMetrics {
    val all: List<GoalMetric> =
        listOf(
            GoalMetric("github", "commits", GitHubTable, GitHubTable.commits),
            GoalMetric("leetcode", "easy", LeetCodeTable, LeetCodeTable.easy),
            GoalMetric("leetcode", "medium", LeetCodeTable, LeetCodeTable.medium),
            GoalMetric("leetcode", "hard", LeetCodeTable, LeetCodeTable.hard),
            GoalMetric(
                "leetcode",
                "any",
                LeetCodeTable,
                listOf(LeetCodeTable.easy, LeetCodeTable.medium, LeetCodeTable.hard),
            ),
            GoalMetric(
                "apple_fitness",
                "workouts",
                AppleFitnessTable,
                AppleFitnessTable.workouts,
            ),
            GoalMetric(
                "apple_fitness",
                "calories",
                AppleFitnessTable,
                AppleFitnessTable.calories,
            ),
            // Stored in minutes; the app sets and shows these goals in hours.
            GoalMetric("apple_sleep", "minutes", AppleSleepTable, AppleSleepTable.minutes),
            GoalMetric("apple_steps", "steps", AppleStepsTable, AppleStepsTable.steps),
            // Stored in metres. The two metrics are the one figure: which of them a goal names is
            // only the unit it was set in, and is shown in, so its target is in metres either way.
            GoalMetric("apple_distance", "km", AppleDistanceTable, AppleDistanceTable.meters),
            GoalMetric("apple_distance", "mi", AppleDistanceTable, AppleDistanceTable.meters),
            GoalMetric("chess_com", "games", ChessComTable, ChessComTable.games),
            GoalMetric("chess_com", "wins", ChessComTable, ChessComTable.wins),
            // Stored in minutes like sleep, but a limit: the goal is to stay under it.
            GoalMetric(
                "screen_time",
                "minutes",
                ScreenTimeTable,
                ScreenTimeTable.minutes,
                GoalDirection.AT_MOST,
            ),
        )

    val byKey: Map<Pair<String, String>, GoalMetric> =
        all.associateBy { it.integration to it.metric }
}

/** [this] goal's [GoalDirection], from its registered metric; unregistered metrics count up. */
val GoalDefinition.direction: GoalDirection
    get() = GoalMetrics.byKey[integration to metric]?.direction ?: GoalDirection.AT_LEAST

/** Whether [value] over one of [this] goal's windows meets its target, honoring [direction]. */
fun GoalDefinition.isMet(value: Long): Boolean =
    when (direction) {
        GoalDirection.AT_LEAST -> value >= target
        GoalDirection.AT_MOST -> value <= target
    }

/**
 * [isMet] for a user who has or hasn't [connected] this goal's integration. Without it, a limit's
 * value is a stand-in 0 that would pass it, so the goal fails instead. A goal that counts up fails
 * on 0 anyway.
 */
fun GoalDefinition.isMet(value: Long, connected: Boolean): Boolean =
    (connected || direction == GoalDirection.AT_LEAST) && isMet(value)

/** The integrations [userID] has connected, for [isMet]. */
suspend fun connectedIntegrations(userID: UUID): Set<String> = integrationsFor(userID).toSet()

/**
 * Start (inclusive) and end (exclusive) ms-epoch bounds of the current [period] window containing
 * [now], evaluated in [zone]. Daily windows are that local calendar day; weekly windows start on
 * the local Monday. Computed via calendar arithmetic so DST transitions stay correct.
 */
fun currentWindow(period: GoalPeriod, now: Long, zone: ZoneId): Pair<Long, Long> {
    val date = localDate(now, zone)
    return when (period) {
        GoalPeriod.DAILY -> date.startMs(zone) to date.plusDays(1).startMs(zone)
        GoalPeriod.WEEKLY -> {
            val daysFromMonday = (date.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong()
            val monday = date.minusDays(daysFromMonday)
            monday.startMs(zone) to monday.plusWeeks(1).startMs(zone)
        }
    }
}

/**
 * Monday-anchored start (inclusive) and end (exclusive) ms-epoch bounds of the ISO week containing
 * [now], shifted back [weeksAgo] weeks (0 = the current week). Evaluated in [zone] via calendar
 * arithmetic so DST transitions stay correct. With [weeksAgo] = 0 this matches
 * [currentWindow] for [GoalPeriod.WEEKLY].
 */
fun weekWindow(now: Long, zone: ZoneId, weeksAgo: Int): Pair<Long, Long> {
    val date = localDate(now, zone)
    val daysFromMonday = (date.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong()
    val monday = date.minusDays(daysFromMonday).minusWeeks(weeksAgo.toLong())
    return monday.startMs(zone) to monday.plusWeeks(1).startMs(zone)
}

/**
 * The seven per-day values of [goal]'s metric for the week beginning at [weekStart] (a Monday
 * start-of-day ms epoch, as returned by [weekWindow]), Monday first. Missing days are 0. One query.
 */
suspend fun weekValues(
    userID: UUID,
    goal: GoalDefinition,
    weekStart: Long,
    zone: ZoneId,
): List<Long> {
    val monday = localDate(weekStart, zone)
    return metricByDay(userID, goal, weekStart, monday.plusWeeks(1).startMs(zone)).weekOf(weekStart, zone)
}

/**
 * The seven per-day values in [this] map (keyed by day start, as [metricByDay] returns) for the week
 * beginning at [weekStart] in [zone], Monday first. Missing days are 0.
 */
fun Map<Long, Long>.weekOf(weekStart: Long, zone: ZoneId): List<Long> {
    val monday = localDate(weekStart, zone)
    return (0 until 7).map { this[monday.plusDays(it.toLong()).startMs(zone)] ?: 0L }
}

/**
 * Per-day value of [goal]'s metric in [start, end) over only the workouts that count toward it, if
 * [goal] [filtersWorkouts]; null otherwise: the count of qualifying workouts for a workouts goal, or
 * their calories for a calories goal. Days are the user's current ones, worked out from when each
 * workout happened: its stored `day_start` is from whatever timezone they were in when it was added.
 * Must run inside a transaction.
 */
private fun qualifyingWorkoutsByDay(
    userID: UUID,
    goal: GoalDefinition,
    start: Long,
    end: Long,
): Map<Long, Long>? {
    if (!goal.filtersWorkouts) return null
    val minMinutes = goal.minWorkoutMin.takeIf { goal.metric == "workouts" }
    val types = goal.workoutTypes
    val zone = zoneOf(userID)
    return AppleFitnessWorkouts.selectAll()
        .where {
            var condition =
                (AppleFitnessWorkouts.userID eq userID) and
                    (AppleFitnessWorkouts.happenedAt greaterEq start) and
                    (AppleFitnessWorkouts.happenedAt less end)
            if (minMinutes != null) {
                condition = condition and (AppleFitnessWorkouts.durationMin greaterEq minMinutes)
            }
            if (types != null) condition = condition and (AppleFitnessWorkouts.type inList types)
            condition
        }
        .groupBy { startOfDay(it[AppleFitnessWorkouts.happenedAt], zone) }
        .mapValues { (_, rows) ->
            if (goal.metric == "calories") rows.sumOf { it[AppleFitnessWorkouts.calories] }
            else rows.size.toLong()
        }
}

/**
 * Sum [goal]'s metric column over [start, end). Returns 0 if the metric is not registered or no
 * rows fall in the window.
 */
suspend fun sumMetric(userID: UUID, goal: GoalDefinition, start: Long, end: Long): Long {
    if (goal.filtersWorkouts) {
        suspendTransaction { qualifyingWorkoutsByDay(userID, goal, start, end) }
            ?.let { return it.values.sum() }
    }
    val metric = GoalMetrics.byKey[goal.integration to goal.metric] ?: return 0L
    return suspendTransaction {
        metric.table
            .selectAll()
            .where {
                (metric.table.userID eq userID) and
                    (metric.table.date greaterEq start) and
                    (metric.table.date less end)
            }
            .sumOf { metric.valueOf(it) }
    }
}

/**
 * Every per-day value of [goal]'s metric with row date in [start, end), keyed by start-of-day epoch.
 * One query covering the whole range; absent days are simply missing (treat as 0).
 *
 * This is the batched alternative to calling [sumMetric] once per day: callers that need to evaluate
 * many consecutive days (streaks, history) fetch the range once and aggregate in memory via
 * [sumInRange] instead of issuing a transaction per day.
 */
suspend fun metricByDay(
    userID: UUID,
    goal: GoalDefinition,
    start: Long,
    end: Long,
): Map<Long, Long> {
    val metric = GoalMetrics.byKey[goal.integration to goal.metric] ?: return emptyMap()
    return suspendTransaction {
        qualifyingWorkoutsByDay(userID, goal, start, end)?.let { return@suspendTransaction it }
        metric.table
            .selectAll()
            .where {
                (metric.table.userID eq userID) and
                    (metric.table.date greaterEq start) and
                    (metric.table.date less end)
            }
            .associate { it[metric.table.date] to metric.valueOf(it) }
    }
}

/** Sum the values whose day key falls in [start, end). Mirrors [sumMetric] over an in-memory map. */
fun Map<Long, Long>.sumInRange(start: Long, end: Long): Long =
    entries.sumOf { (date, value) -> if (date in start until end) value else 0L }

/**
 * Sum [goal]'s metric column over its current [GoalPeriod] window. Returns 0 if the metric is not
 * registered or no rows exist in the window.
 */
suspend fun progressFor(userID: UUID, goal: GoalDefinition, now: Long): Long {
    val (start, end) = currentWindow(goal.period, now, zoneOf(userID))
    return sumMetric(userID, goal, start, end)
}

/**
 * Per-day metric values for the last [days] UTC days, oldest first. Missing days are 0. Single
 * query against the goal's integration table.
 */
suspend fun perDayValues(userID: UUID, goal: GoalDefinition, days: Int, now: Long): List<Long> {
    require(days > 0) { "days must be positive" }
    val zone = zoneOf(userID)
    val today = localDate(now, zone)
    val windowStart = today.minusDays((days - 1).toLong()).startMs(zone)
    val windowEnd = today.plusDays(1).startMs(zone)

    val byDay = metricByDay(userID, goal, windowStart, windowEnd)

    return (days - 1 downTo 0).map { offset ->
        byDay[today.minusDays(offset.toLong()).startMs(zone)] ?: 0L
    }
}
