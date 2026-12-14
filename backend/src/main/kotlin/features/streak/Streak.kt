package features.streak

import features.goals.Goal
import features.goals.GoalDefinition
import features.goals.GoalPeriod
import features.goals.goalRevisionsFor
import features.goals.spans
import features.goals.currentWindow
import features.goals.goalsFor
import features.goals.isMet
import features.goals.isRequiredOn
import features.competition.CompetitionGoal
import features.competition.competitionGoalRevisions
import features.competition.competitionsFor
import features.competition.spans as competitionSpans
import features.competition.goalsForCompetition
import features.competition.membersOf
import features.goals.connectedIntegrations
import features.goals.metricByDay
import features.goals.sumInRange
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable
import user.zoneOf

/** Safety cap on how far back the streak walker will scan. */
private const val MAX_STREAK_DAYS = 366

/**
 * Count of consecutive days (in [userID]'s timezone) ending at today where they honored every
 * entry in [goals].
 *
 * Today is still in progress, so it only adds to the streak once it passes; until then the streak
 * is the run ending yesterday, and it breaks at midnight if today never passes. Otherwise this
 * would read 0 every morning, however long the run before it.
 *
 * Walks backward day by day from today. A day [D] counts iff:
 * - every daily goal due on [D] (see [isRequiredOn]) met its target (see [isMet]), AND
 * - if [D] is in a *completed* week (i.e. before this week), every weekly goal's metric summed
 *   across that week reached its target.
 *
 * A day with nothing due passes without adding to the count, so a Mon/Wed/Fri goal keeps its streak
 * through Tuesday and goes up by one on Wednesday.
 *
 * Weekly goals for the current (in-progress) week never break the streak — they're still being
 * worked on. The walk also stops once [dayStart] would dip below [floor], which lets competition
 * streaks bound themselves to a member's join date. Empty [goals] returns 0.
 *
 * A goal with an entry in [startedAt] only applies from the day it was created, and the walk ends
 * at the first day none of [goals] existed yet: the streak can't predate the goals it measures. A
 * goal with an entry in [endsAt] stops applying then: an earlier version of an edited goal.
 *
 * @param floor Earliest day-start (inclusive) the walker is allowed to consider. Defaults to
 *   no bound.
 * @param startedAt Ms-epoch each goal was created; a goal missing from it applies on every day.
 * @param endsAt Ms-epoch (exclusive) each goal stopped applying; a goal missing from it still does.
 */
suspend fun streakFor(
    userID: UUID,
    goals: List<GoalDefinition>,
    now: Long,
    floor: Long = Long.MIN_VALUE,
    startedAt: Map<GoalDefinition, Long> = emptyMap(),
    endsAt: Map<GoalDefinition, Long> = emptyMap(),
): Int {
    if (goals.isEmpty()) return 0

    val zone = zoneOf(userID)
    val dailyGoals = goals.filter { it.period == GoalPeriod.DAILY }
    val weeklyGoals = goals.filter { it.period == GoalPeriod.WEEKLY }
    val currentWeekStart = currentWindow(GoalPeriod.WEEKLY, now, zone).first

    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    // Pull every goal's per-day values for the whole scannable range up front (one query each),
    // then walk in memory — avoids a transaction per (goal, day).
    val (dailyValues, weeklyValues) =
        loadMetricWindows(userID, today, MAX_STREAK_DAYS, dailyGoals, weeklyGoals, zone)
    val firstDays = firstDays(startedAt, zone)
    val connected = connectedIntegrations(userID)

    var streak = 0
    var day = today

    repeat(MAX_STREAK_DAYS) {
        val dayStart = startMs(day, zone)
        if (dayStart < floor) return streak
        // Before the first goal was made there was nothing to keep a streak on.
        val active = goals.activeOn(day, dayStart, firstDays, endsAt)
        if (active.isEmpty()) return streak
        val activeWeekly = active.filter { it.period == GoalPeriod.WEEKLY }
        val dayEnd = startMs(day.plusDays(1), zone)

        val due = active.filter { it.period == GoalPeriod.DAILY && it.isRequiredOn(day.dayOfWeek) }
        val dailyPassed =
            due.all { goal ->
                goal.isMet(dailyValues.getValue(goal).sumInRange(dayStart, dayEnd), goal.integration in connected)
            }
        if (!dailyPassed) {
            if (day != today) return streak
            day = day.minusDays(1)
            return@repeat
        }

        if (dayStart < currentWeekStart) {
            val (weekStart, weekEnd) = currentWindow(GoalPeriod.WEEKLY, dayStart, zone)
            val weeklyPassed =
                activeWeekly.all { goal ->
                    goal.isMet(weeklyValues.getValue(goal).sumInRange(weekStart, weekEnd), goal.integration in connected)
                }
            if (!weeklyPassed) return streak
        }

        if (due.isNotEmpty() || activeWeekly.isNotEmpty()) streak++
        day = day.minusDays(1)
    }
    return streak
}

/** Ms-epoch of the start of [date] in [zone]. */
private fun startMs(date: LocalDate, zone: ZoneId): Long =
    date.atStartOfDay(zone).toInstant().toEpochMilli()

/** The day, in [zone], each goal in [startedAt] was created. */
private fun firstDays(startedAt: Map<GoalDefinition, Long>, zone: ZoneId): Map<GoalDefinition, LocalDate> =
    startedAt.mapValues { (_, ms) -> Instant.ofEpochMilli(ms).atZone(zone).toLocalDate() }

/**
 * The goals that apply on [day] (starting at [dayStart]): made on or before it, or with no creation
 * day in [firstDays], and not yet ended by [endsAt].
 */
private fun List<GoalDefinition>.activeOn(
    day: LocalDate,
    dayStart: Long,
    firstDays: Map<GoalDefinition, LocalDate>,
    endsAt: Map<GoalDefinition, Long>,
): List<GoalDefinition> = filter { goal ->
    (firstDays[goal]?.let { !day.isBefore(it) } ?: true) &&
        (endsAt[goal]?.let { dayStart < it } ?: true)
}

/**
 * A goal [userID]'s own streak counts: one of their personal goals, or a goal of a competition
 * they're in. [since] is when it started to apply to them: when it was made, or for a competition
 * goal, when they joined if that's later. [competition] names the competition it's from. [until]
 * is when it stopped applying, for an earlier version of an edited goal (see [withRevisions]).
 * [name] is what the goal is called, if it's been named.
 */
data class StreakGoal(
    val goal: GoalDefinition,
    val since: Long,
    val competition: String? = null,
    val until: Long? = null,
    val name: String? = null,
)

/** Every goal [userID]'s own streak counts: their personal goals and their competitions'. */
suspend fun streakGoalsFor(userID: UUID): List<StreakGoal> =
    goalsFor(userID).map { StreakGoal(it, it.createdAt, name = it.name) } +
        competitionsFor(userID).flatMap { competition ->
            val joined =
                membersOf(competition.id).find { it.userID == userID }?.joinedAt
                    ?: competition.createdAt
            goalsForCompetition(competition.id).map {
                StreakGoal(it, maxOf(it.createdAt, joined), competition.name, name = it.name)
            }
        }

/** Each goal's start, as [streakFor] takes it. */
private fun startsOf(goals: List<StreakGoal>): Map<GoalDefinition, Long> =
    goals.associate { it.goal to it.since }

/** Each goal's end, as [streakFor] takes it: only the earlier versions of edited goals have one. */
private fun endsOf(goals: List<StreakGoal>): Map<GoalDefinition, Long> =
    goals.mapNotNull { goal -> goal.until?.let { goal.goal to it } }.toMap()

/**
 * [goals] with each split at its edits, so a day is judged by the goal as it stood that week (see
 * [features.goals.GoalRevisions] and [features.competition.CompetitionGoalRevisions]): each earlier
 * version applies from the previous one's end until its own, and the goal as it stands now from
 * its last edit on.
 */
private suspend fun withRevisions(userID: UUID, goals: List<StreakGoal>): List<StreakGoal> {
    val personal = if (goals.any { it.goal is Goal }) goalRevisionsFor(userID) else emptyList()
    val competitionRevisions =
        goals
            .mapNotNull { (it.goal as? CompetitionGoal)?.competitionID }
            .distinct()
            .associateWith { competitionGoalRevisions(it) }
    val zone = zoneOf(userID)
    return goals.flatMap { streakGoal ->
        val spans =
            when (val goal = streakGoal.goal) {
                is Goal -> goal.spans(personal, streakGoal.since)
                is CompetitionGoal ->
                    goal.competitionSpans(competitionRevisions.getValue(goal.competitionID), streakGoal.since, zone)
                else -> return@flatMap listOf(streakGoal)
            }
        spans.map { StreakGoal(it.definition, it.from, streakGoal.competition, it.until, streakGoal.name) }
    }
}

/**
 * Fetch each goal's per-day metric values covering the last [days] days ending at [today], widened
 * back to the Monday of the earliest day so weekly windows are fully covered. One query per goal.
 */
private suspend fun loadMetricWindows(
    userID: UUID,
    today: LocalDate,
    days: Int,
    dailyGoals: List<GoalDefinition>,
    weeklyGoals: List<GoalDefinition>,
    zone: ZoneId,
): Pair<Map<GoalDefinition, Map<Long, Long>>, Map<GoalDefinition, Map<Long, Long>>> {
    val earliestDay = today.minusDays((days - 1).toLong())
    val queryStart = currentWindow(GoalPeriod.WEEKLY, startMs(earliestDay, zone), zone).first
    val queryEnd = startMs(today.plusDays(1), zone)
    val dailyValues = dailyGoals.associateWith { metricByDay(userID, it, queryStart, queryEnd) }
    val weeklyValues = weeklyGoals.associateWith { metricByDay(userID, it, queryStart, queryEnd) }
    return dailyValues to weeklyValues
}

/**
 * [userID]'s streak against their personal goals and their competitions' (see [streakGoalsFor]),
 * each counted from the day it started to apply to them.
 */
suspend fun currentStreak(userID: UUID, now: Long): Int =
    currentStreak(userID, streakGoalsFor(userID), now)

/** [currentStreak] against [goals], [streakGoalsFor] already in hand. */
suspend fun currentStreak(userID: UUID, goals: List<StreakGoal>, now: Long): Int {
    val spans = withRevisions(userID, goals)
    return streakFor(userID, spans.map { it.goal }, now, startedAt = startsOf(spans), endsAt = endsOf(spans))
}

/** Per-day outcome reported by [streakHistory]. */
enum class DayStatus {
    /** Every goal applicable to this day was met. */
    ON,
    /** At least one goal applicable to this day was missed. */
    MISS,
    /** The current UTC day — outcome depends on goal progress so far. */
    TODAY,
    /**
     * No goal was due on this day: the user has none (or hadn't made any yet), or it's a rest day
     * for all of them.
     */
    NONE,
}

/**
 * How one goal stood on a [StreakDay]: a daily goal's value for that day, or a weekly goal's total
 * for the completed week the day is in.
 */
@Serializable
data class StreakDayGoal(
    val integration: String,
    val metric: String,
    val period: GoalPeriod,
    val value: Long,
    val target: Long,
    val met: Boolean,
    /** The competition the goal is from; null for a personal goal. */
    val competition: String? = null,
    /** What the goal is called; null shows it by its metric. */
    val name: String? = null,
)

/**
 * One day of [streakDays]: its [status] and the goals that decided it. [goals] holds the daily
 * goals due that day and, once the day's week is over, the weekly goals it was checked against.
 *
 * @param date Start of the day, ms epoch, in the user's timezone.
 */
@Serializable
data class StreakDay(val date: Long, val status: DayStatus, val goals: List<StreakDayGoal>)

/**
 * Per-day pass/miss for the last [days] days (in the user's timezone) against the goals their streak
 * counts ([streakGoalsFor]), oldest first. A goal only applies from the day it started to, so days
 * before every goal are [DayStatus.NONE].
 * Today is [DayStatus.TODAY] if its daily goals are already met, [DayStatus.MISS] otherwise.
 */
suspend fun streakHistory(userID: UUID, days: Int, now: Long): List<DayStatus> =
    streakDays(userID, days, now).map { it.status }

/** [streakHistory], with the goals that decided each day. */
suspend fun streakDays(userID: UUID, days: Int, now: Long): List<StreakDay> {
    require(days > 0) { "days must be positive" }
    val streakGoals = withRevisions(userID, streakGoalsFor(userID))
    val goals = streakGoals.map { it.goal }
    val competitionOf = streakGoals.associate { it.goal to it.competition }
    val nameOf = streakGoals.associate { it.goal to it.name }
    val zone = zoneOf(userID)
    if (goals.isEmpty()) {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return (days - 1 downTo 0).map {
            StreakDay(startMs(today.minusDays(it.toLong()), zone), DayStatus.NONE, emptyList())
        }
    }
    val dailyGoals = goals.filter { it.period == GoalPeriod.DAILY }
    val weeklyGoals = goals.filter { it.period == GoalPeriod.WEEKLY }
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val currentWeekStart = currentWindow(GoalPeriod.WEEKLY, now, zone).first
    val (dailyValues, weeklyValues) =
        loadMetricWindows(userID, today, days, dailyGoals, weeklyGoals, zone)
    val firstDays = firstDays(startsOf(streakGoals), zone)
    val endsAt = endsOf(streakGoals)
    val connected = connectedIntegrations(userID)
    fun GoalDefinition.standing(value: Long) =
        StreakDayGoal(
            integration,
            metric,
            period,
            value,
            target,
            isMet(value, integration in connected),
            competitionOf[this],
            nameOf[this],
        )

    return (days - 1 downTo 0).map { offset ->
        val day = today.minusDays(offset.toLong())
        val dayStart = startMs(day, zone)
        val dayEnd = startMs(day.plusDays(1), zone)
        val active = goals.activeOn(day, dayStart, firstDays, endsAt)
        val activeWeekly = active.filter { it.period == GoalPeriod.WEEKLY }
        val due = active.filter { it.period == GoalPeriod.DAILY && it.isRequiredOn(day.dayOfWeek) }
        val daily = due.map { goal -> goal.standing(dailyValues.getValue(goal).sumInRange(dayStart, dayEnd)) }
        // Weekly goals for the week in progress aren't checked yet.
        val weekly =
            if (dayStart < currentWeekStart) {
                val (weekStart, weekEnd) = currentWindow(GoalPeriod.WEEKLY, dayStart, zone)
                activeWeekly.map { goal ->
                    goal.standing(weeklyValues.getValue(goal).sumInRange(weekStart, weekEnd))
                }
            } else emptyList()

        val status =
            when {
                daily.any { !it.met } -> DayStatus.MISS
                weekly.any { !it.met } -> DayStatus.MISS
                due.isEmpty() && activeWeekly.isEmpty() -> DayStatus.NONE
                offset == 0 -> DayStatus.TODAY
                else -> DayStatus.ON
            }
        StreakDay(dayStart, status, daily + weekly)
    }
}

