package notifications

import features.competition.Competition
import features.competition.CompetitionGoal
import features.competition.competitionGoalRevisions
import features.competition.definitionForWeek
import features.competition.competitionDetailView
import features.competition.competitionsFor
import features.competition.countsFrom
import features.competition.firstCountedDay
import features.competition.metWeek
import features.competition.onPace
import features.competition.goalsForCompetition
import features.competition.membersOf
import features.goals.METERS_PER_MILE
import features.goals.GoalDefinition
import features.goals.GoalDirection
import features.goals.GoalPeriod
import features.goals.countsWorkout
import features.goals.connectedIntegrations
import features.goals.currentWindow
import features.goals.direction
import features.goals.goalsFor
import features.goals.isMet
import features.goals.isRequiredOn
import features.goals.progressFor
import features.goals.weekValues
import features.goals.weekWindow
import features.habits.Habit
import features.habits.checkinsFor
import features.habits.habitStreak
import features.habits.isDueOn
import features.habits.habitsFor
import features.streak.currentStreak
import features.streak.streakGoalsFor
import integrations.ImportedWorkout
import integrations.ScreenTimeTable
import integrations.api.startOfDay
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToLong
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.selectAll
import user.zoneOf

// What each scheduled notification says. Pace and standings follow the app's rules
// (frontend/app/src/features/dashboard/types.ts and competition/standings.ts), so a
// notification never disagrees with the screen it opens.

/** A streak shorter than this isn't worth a reminder. */
private const val MIN_STREAK = 2

/** A daily step goal counts as nearly met from this share of its target; a weekly one from more. */
private const val DAILY_CLOSE_PERCENT = 80
private const val WEEKLY_CLOSE_PERCENT = 90

/**
 * A daily screen time limit counts as nearly used up with this many minutes or fewer left; a weekly
 * one with this many. The phone reports use every 15 minutes, so a warning comes with between this
 * and 15 minutes fewer left.
 */
private const val SCREEN_TIME_DAILY_CLOSE_MINUTES = 30L
private const val SCREEN_TIME_WEEKLY_CLOSE_MINUTES = 60L

/** Most items a notification lists before summing up the rest. */
private const val MAX_LISTED = 3

/**
 * How today's goals and habits stand, or null if the user has neither due. Daily goals count once
 * they're met (or, for a limit, while under it); weekly goals while they're on pace. What can still
 * be done today is listed apart from what can't.
 */
suspend fun goalsStatus(userID: UUID, now: Long): Push? {
    val zone = zoneOf(userID)
    val today = Instant.ofEpochMilli(now).atZone(zone).dayOfWeek
    val goals = goalsFor(userID).filter { it.isRequiredOn(today) }
    val habits = habitsFor(userID)
    if (goals.isEmpty() && habits.isEmpty()) return null
    val habitsLeft = habitsLeftToday(userID, habits, now, zone).map { it.first }

    val weekday = today.value - 1
    val connected = connectedIntegrations(userID)
    val behind =
        goals.mapNotNull { goal ->
            shortfall(goal, progressFor(userID, goal, now), weekday, goal.integration in connected)
        }
    val (toGo, offTrack) = behind.partition { it.fixable }

    val body =
        if (behind.isEmpty() && habitsLeft.isEmpty()) {
            "Everything's on track today. Nice work."
        } else {
            buildList {
                    if (goals.isNotEmpty()) {
                        if (behind.isEmpty()) {
                            add("All ${goals.size} goals on track.")
                        } else {
                            add("${goals.size - behind.size} of ${goals.size} goals on track.")
                            if (toGo.isNotEmpty()) add("Still to go: ${listed(toGo.map { it.text })}.")
                            if (offTrack.isNotEmpty()) add("Off track: ${listed(offTrack.map { it.text })}.")
                        }
                    }
                    if (habitsLeft.isNotEmpty()) add("Habits left: ${listed(habitsLeft)}.")
                    else if (habits.isNotEmpty()) add("Every habit's done.")
                }
                .joinToString(" ")
        }
    return Push("Goals check-in", body, path = "/goals", thread = "goals-status")
}

/**
 * A reminder for streaks that end at midnight unless today is finished, or null if none are at
 * risk. The goal streak counts only when what's missing today can still be done (see
 * [fixableToday]); otherwise it's already lost, so it isn't nagged about.
 */
suspend fun streakRisk(userID: UUID, now: Long): Push? {
    val zone = zoneOf(userID)
    val lines = mutableListOf<String>()

    // The goals the streak counts: personal ones and the user's competitions'.
    val streakGoals = streakGoalsFor(userID)
    val today = Instant.ofEpochMilli(now).atZone(zone).dayOfWeek
    val daily =
        streakGoals
            .map { it.goal }
            .filter { it.period == GoalPeriod.DAILY && it.isRequiredOn(today) }
    if (daily.isNotEmpty()) {
        val connected = connectedIntegrations(userID)
        val unmet = daily.filterNot { it.isMet(progressFor(userID, it, now), it.integration in connected) }
        val fixable = unmet.isNotEmpty() && unmet.all(::fixableToday)
        // Today is unfinished, so this is the run ending yesterday.
        val streak = if (fixable) currentStreak(userID, streakGoals, now) else 0
        if (streak >= MIN_STREAK) {
            // A personal goal and a competition's on the same metric are listed once, by the higher target.
            val missing =
                unmet
                    .groupBy { it.integration to it.metric }
                    .values
                    .map { same -> same.maxBy { it.target } }
                    .map { left(it, it.target - progressFor(userID, it, now), today = true) }
            lines += "Your $streak-day goal streak ends at midnight: ${listed(missing)} to go."
        }
    }

    val habits =
        habitsLeftToday(userID, habitsFor(userID), now, zone).filter { it.second >= MIN_STREAK }
    if (habits.isNotEmpty()) {
        val names = listed(habits.map { (name, streak) -> "$name ($streak days)" })
        lines += if (habits.size == 1) "$names isn't done yet today." else "$names aren't done yet today."
    }

    if (lines.isEmpty()) return null
    val path = if (habits.isNotEmpty() && lines.size == 1) "/habits" else "/goals"
    return Push("Keep your streak alive", lines.joinToString(" "), path = path, thread = "streak-risk")
}

/** The app's sheet of last week's rankings in every competition, which the recap opens. */
private const val RECAP_PATH = "/recap"

/**
 * The same sheet for this week so far, which the standings open. Its own route rather than a
 * parameter on the recap's, which app versions without it would ignore and show last week.
 */
private const val STANDINGS_PATH = "/standings"

/**
 * Where [userID] finished last week across their competitions that have goals and someone to
 * compete against, as one push that opens the app's rankings sheet; null if there are none. With a
 * single competition it says how that one went; with more it sums up each. Members are ranked as
 * on the board: by goals hit, then streak.
 */
suspend fun competitionRecap(userID: UUID, now: Long): Push? {
    val recaps =
        competitionsFor(userID).mapNotNull { competition ->
            val goals = goalsForCompetition(competition.id)
            if (goals.isEmpty() || membersOf(competition.id).size < 2) return@mapNotNull null
            val placing =
                placingOf(competition, goals, userID, now, weeksAgo = 1) { goal, vals, firstDay, connected ->
                    goal.metWeek(vals, firstDay, connected)
                }
            Triple(competition, placing.goals, placing)
        }

    recaps.singleOrNull()?.let { (competition, goalCount, placing) ->
        val (me, rank, size, tiedWith, leader) = placing
        val hit = "${me.hits} of $goalCount goals hit"
        val body =
            when {
                rank == 1 && tiedWith.isEmpty() -> "You won last week with $hit."
                rank == 1 -> "You tied for 1st with ${listed(tiedWith)}, $hit."
                else ->
                    "You finished ${ordinal(rank)} of $size with $hit. " +
                        "${leader.username} took 1st with ${leader.hits}."
            }
        return Push(competition.name, body, path = RECAP_PATH, thread = "competition-recap")
    }
    if (recaps.isEmpty()) return null

    val results =
        recaps.map { (competition, _, placing) ->
            val (_, rank, size, tiedWith) = placing
            when {
                rank == 1 && tiedWith.isEmpty() -> "won ${competition.name}"
                rank == 1 -> "tied for 1st in ${competition.name}"
                else -> "finished ${ordinal(rank)} of $size in ${competition.name}"
            }
        }
    return Push(
        "Last week's results",
        "You ${listed(results)}.",
        path = RECAP_PATH,
        thread = "competition-recap",
    )
}

/**
 * Where [userID] stands so far this week across their competitions that have goals and someone to
 * compete against, as one push that opens the app's rankings sheet; null if there are none. With a
 * single competition it says how that one is going; with more it sums up each. Ranked as on the
 * board: by goals on pace, then streak.
 */
suspend fun competitionStandings(userID: UUID, now: Long): Push? {
    val weekday = Instant.ofEpochMilli(now).atZone(zoneOf(userID)).dayOfWeek.value - 1
    val standings =
        competitionsFor(userID).mapNotNull { competition ->
            val goals = goalsForCompetition(competition.id)
            if (goals.isEmpty() || membersOf(competition.id).size < 2) return@mapNotNull null
            val placing =
                placingOf(competition, goals, userID, now, weeksAgo = 0) { goal, vals, firstDay, connected ->
                    goal.onPace(vals, weekday, firstDay, connected)
                }
            Triple(competition, placing.goals, placing)
        }

    standings.singleOrNull()?.let { (competition, goalCount, placing) ->
        val (me, rank, size, tiedWith, leader) = placing
        val pace = "on pace for ${me.hits} of $goalCount goals"
        val body =
            when {
                rank == 1 && tiedWith.isEmpty() -> "You're in 1st of $size, $pace."
                rank == 1 -> "You're tied for 1st with ${listed(tiedWith)}, $pace."
                else ->
                    "You're ${ordinal(rank)} of $size, $pace. " +
                        "${leader.username} leads with ${leader.hits}."
            }
        return Push(
            competition.name,
            body,
            path = STANDINGS_PATH,
            thread = "competition-${competition.id}",
        )
    }
    if (standings.isEmpty()) return null

    val body =
        standings.joinToString(" ") { (competition, goalCount, placing) ->
            val (me, rank, size, tiedWith, leader) = placing
            val pace = "${me.hits} of $goalCount on pace"
            when {
                rank == 1 && tiedWith.isEmpty() -> "${competition.name}: 1st of $size, $pace."
                rank == 1 -> "${competition.name}: tied for 1st, $pace."
                else ->
                    "${competition.name}: ${ordinal(rank)} of $size, $pace " +
                        "(${leader.username} leads with ${leader.hits})."
            }
        }
    return Push("Competition standings", body, path = STANDINGS_PATH, thread = "competition-standings")
}

/**
 * Progress on [userID]'s workout goals after [added], the workouts an import just brought in. Null
 * unless one of them was today (a backfill isn't news) and counts toward a goal that's due.
 */
suspend fun workoutProgress(userID: UUID, added: List<ImportedWorkout>, now: Long): Push? {
    val zone = zoneOf(userID)
    val dayStart = startOfDay(now, zone)
    val todays = added.filter { startOfDay(it.happenedAt, zone) == dayStart }
    if (todays.isEmpty()) return null

    val today = Instant.ofEpochMilli(now).atZone(zone).dayOfWeek
    val lines =
        goalsFor(userID)
            .filter { it.integration == "apple_fitness" && it.isRequiredOn(today) }
            .filter { goal ->
                when (goal.metric) {
                    "workouts" -> todays.any { goal.countsWorkout(it.type, it.durationMin) }
                    "calories" -> todays.any { it.calories > 0 && goal.countsWorkout(it.type, it.durationMin) }
                    else -> false
                }
            }
            .map { goal ->
                val progress = progressFor(userID, goal, now)
                val period = if (goal.period == GoalPeriod.DAILY) "today" else "this week"
                val target = "${amount(goal, goal.target)} ${unit(goal, goal.target)} $period"
                if (goal.isMet(progress)) "You've hit your goal of $target."
                else "${amount(goal, progress)} of $target, ${amount(goal, goal.target - progress)} to go."
            }
    if (lines.isEmpty()) return null
    return Push("Workout logged", lines.joinToString(" "), path = "/goals", thread = "workout-progress")
}

/**
 * A nudge when one of [userID]'s step goals is nearly met, or null if none is, or it's already
 * gone out for that goal's current day or week.
 */
suspend fun stepsClose(userID: UUID, now: Long): Push? {
    val zone = zoneOf(userID)
    val today = Instant.ofEpochMilli(now).atZone(zone).dayOfWeek
    for (goal in goalsFor(userID)) {
        if (goal.integration != "apple_steps" || !goal.isRequiredOn(today)) continue
        val daily = goal.period == GoalPeriod.DAILY
        val progress = progressFor(userID, goal, now)
        val closeFrom = if (daily) DAILY_CLOSE_PERCENT else WEEKLY_CLOSE_PERCENT
        if (progress >= goal.target || progress * 100 < goal.target * closeFrom) continue
        val periodStart = currentWindow(goal.period, now, zone).first
        if (!claimSend(userID, "steps-close:${goal.id}", periodStart)) continue

        val left = goal.target - progress
        val body =
            "${amount(goal, left)} more ${unit(goal, left)} to reach " +
                "${amount(goal, goal.target)} ${if (daily) "today" else "this week"}."
        return Push("Almost at your step goal", body, path = "/goals", thread = "steps-close")
    }
    return null
}

/** A screen time limit of [userID]'s, their own or from [competition], and what it's at now. */
private class ScreenTimeLimit(
    goalID: UUID,
    val goal: GoalDefinition,
    val competition: Competition?,
    /** Minutes used in the limit's current day or week. */
    val used: Long,
    val periodStart: Long,
) {
    val topic = "screen-time-close:$goalID"
    val margin =
        if (goal.period == GoalPeriod.DAILY) SCREEN_TIME_DAILY_CLOSE_MINUTES else SCREEN_TIME_WEEKLY_CLOSE_MINUTES
    val left = goal.target - used
}

/**
 * [userID]'s screen time limits that count today, their own first: a daily one only on its
 * required days.
 */
private suspend fun screenTimeLimits(userID: UUID, now: Long): List<ScreenTimeLimit> {
    val zone = zoneOf(userID)
    val today = Instant.ofEpochMilli(now).atZone(zone).dayOfWeek
    val goals =
        goalsFor(userID).map { Triple(it.id, it, null) } +
            competitionsFor(userID).flatMap { c -> goalsForCompetition(c.id).map { Triple(it.id, it, c) } }
    return goals
        .filter { (_, goal, _) ->
            goal.integration == "screen_time" &&
                goal.direction == GoalDirection.AT_MOST &&
                goal.isRequiredOn(today)
        }
        .map { (id, goal, competition) ->
            ScreenTimeLimit(
                id,
                goal,
                competition,
                progressFor(userID, goal, now),
                currentWindow(goal.period, now, zone).first,
            )
        }
}

/** "1h 5m", "45m". */
private fun minutesLabel(minutes: Long) =
    if (minutes >= 60) "${minutes / 60}h${if (minutes % 60 > 0) " ${minutes % 60}m" else ""}"
    else "${minutes}m"

/**
 * A warning that one of [userID]'s screen time limits is nearly used up, or null if none is, or
 * it's already gone out for that limit's current day or week. Meant for while they're on their
 * phone: it's sent as the phone reports more use.
 */
suspend fun screenTimeClose(userID: UUID, now: Long): Push? {
    for (limit in screenTimeLimits(userID, now)) {
        if (limit.left <= 0 || limit.left > limit.margin) continue
        if (!claimSend(userID, limit.topic, limit.periodStart)) continue

        val daily = limit.goal.period == GoalPeriod.DAILY
        val body =
            "${minutesLabel(limit.left)} left of your ${minutesLabel(limit.goal.target)} " +
                "${if (daily) "daily" else "weekly"} limit" +
                (limit.competition?.let { " in ${it.name}" } ?: "") +
                ". Put the phone down to keep the goal."
        return Push(
            "Screen time almost up",
            body,
            path = limit.competition?.let { "/competition/${it.id}" } ?: "/goals",
            thread = "screen-time-close",
        )
    }
    return null
}

/**
 * How many minutes of screen time today, as the phone counts it, until a limit not yet warned about
 * is nearly used up: from there the phone should report every bit more use straight away, rather
 * than every half hour, so the warning comes in time. Null if there's no such limit, or [userID]
 * has these warnings off.
 */
suspend fun screenTimeUrgentFrom(userID: UUID, now: Long): Long? {
    if (NotificationKind.SCREEN_TIME_CLOSE in optOutsFor(userID)) return null
    val limits =
        screenTimeLimits(userID, now).filter {
            it.left > 0 && !alreadySent(userID, it.topic, it.periodStart)
        }
    if (limits.isEmpty()) return null
    val dayStart = startOfDay(now, zoneOf(userID))
    val today =
        api.suspendTransaction {
            ScreenTimeTable.selectAll()
                .where { (ScreenTimeTable.userID eq userID) and (ScreenTimeTable.date eq dayStart) }
                .firstOrNull()
                ?.get(ScreenTimeTable.minutes)
        } ?: 0L
    // A weekly limit's other days are already spent, so less of today is left before it's close.
    return limits.minOf { (it.goal.target - it.margin - (it.used - today)).coerceAtLeast(0) }
}

private data class Standing(val username: String, val isMe: Boolean, val hits: Int, val streak: Int) {
    fun beats(other: Standing) = hits > other.hits || (hits == other.hits && streak > other.streak)
}

/**
 * Where one member placed: their [rank] among [size], who they're [tiedWith], and the [leader].
 * [goals] is how many goals that week had, leaving out those added after it.
 */
private data class Placing(
    val me: Standing,
    val rank: Int,
    val size: Int,
    val tiedWith: List<String>,
    val leader: Standing,
    val goals: Int,
)

/**
 * Where [userID] places in [competition] for the week [weeksAgo] weeks back, each member's own
 * Monday to Sunday. [hit] decides whether a goal counts, from the member's per-day values and the
 * first day of the week that counts for them ([firstCountedDay]); members are then ranked by goals
 * hit, then streak. Each goal is as it stood that week (see [definitionForWeek]).
 */
private suspend fun placingOf(
    competition: Competition,
    goals: List<CompetitionGoal>,
    userID: UUID,
    now: Long,
    weeksAgo: Int,
    /** Whether a goal counts for a member: its goal, their week, their first day, and whether they connected its integration. */
    hit: (GoalDefinition, List<Long>, Int, Boolean) -> Boolean,
): Placing {
    val revisions = competitionGoalRevisions(competition.id)
    val standings =
        competitionDetailView(competition)
            .members
            .map { member ->
                val id = UUID.fromString(member.userID)
                val zone = zoneOf(id)
                val (weekStart, weekEnd) = weekWindow(now, zone, weeksAgo)
                val connected = connectedIntegrations(id)
                val hits =
                    goals.count { current ->
                        // A goal added after the week isn't in it; one added during it counts from then.
                        val from = countsFrom(competition, member.joinedAt, current)
                        if (from >= weekEnd) return@count false
                        val firstDay = firstCountedDay(weekStart, from, zone)
                        val goal = current.definitionForWeek(revisions, weekEnd)
                        hit(goal, weekValues(id, goal, weekStart, zone), firstDay, goal.integration in connected)
                    }
                Standing(member.username, id == userID, hits, member.streak)
            }
            .sortedWith(compareByDescending<Standing> { it.hits }.thenByDescending { it.streak })

    val me = standings.first { it.isMe }
    return Placing(
        me = me,
        rank = 1 + standings.count { it.beats(me) },
        size = standings.size,
        tiedWith = standings.filter { !it.isMe && !it.beats(me) && !me.beats(it) }.map { it.username },
        leader = standings.first(),
        goals = goals.count { it.createdAt < weekWindow(now, zoneOf(userID), weeksAgo).second },
    )
}

/**
 * Whether a daily [goal] that's unmet can still be met today. A broken limit can't be undone, and
 * sleep counts toward the morning it ended, so by the time anything is sent today's is final.
 */
private fun fixableToday(goal: GoalDefinition): Boolean =
    goal.direction == GoalDirection.AT_LEAST && goal.integration != "apple_sleep"

/** How a goal is falling short: what's [fixable] says what's left, the rest just name the goal. */
private data class Shortfall(val text: String, val fixable: Boolean)

/**
 * How [goal] is falling short at [progress], or null if it's on track. [weekday] is today, 0 =
 * Monday, for a weekly goal's pace: the target spread over the days already over (for a limit, the
 * days through today).
 */
private fun shortfall(goal: GoalDefinition, progress: Long, weekday: Int, connected: Boolean): Shortfall? {
    if (goal.period == GoalPeriod.DAILY) {
        if (goal.isMet(progress, connected)) return null
        return if (fixableToday(goal)) Shortfall(left(goal, goal.target - progress, today = true), true)
        else Shortfall(label(goal), false)
    }
    if (goal.direction == GoalDirection.AT_MOST) {
        return if (connected && progress * 7 <= goal.target * (weekday + 1)) null
        else Shortfall(label(goal), false)
    }
    if (progress * 7 >= goal.target * weekday) return null
    return Shortfall(left(goal, goal.target - progress, today = false), true)
}

/** "3,100 more steps" (today) or "2 workouts this week". */
private fun left(goal: GoalDefinition, remaining: Long, today: Boolean): String {
    val amount = amount(goal, remaining)
    val unit = unit(goal, remaining)
    return if (today) "$amount more $unit" else "$amount $unit this week"
}

/**
 * [value] in the metric's display units: to a tenth for the ones shown in a larger unit than
 * they're stored in (hours for minutes, kilometres or miles for metres), else a count.
 */
private fun amount(goal: GoalDefinition, value: Long): String {
    val scale = displayScale(goal)
    if (scale == 1.0) return String.format(Locale.US, "%,d", value)
    val tenths = (value * 10 / scale).roundToLong()
    return if (tenths % 10 == 0L) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
}

private fun inMinutes(goal: GoalDefinition) =
    goal.metric == "minutes" && (goal.integration == "apple_sleep" || goal.integration == "screen_time")

/** How many stored units make one displayed unit. Mirrors the app's unitScale. */
private fun displayScale(goal: GoalDefinition): Double =
    when {
        inMinutes(goal) -> 60.0
        goal.integration == "apple_distance" && goal.metric == "mi" -> METERS_PER_MILE
        goal.integration == "apple_distance" -> 1000.0
        else -> 1.0
    }

/** Mirrors the app's unitLabel, singular for exactly one. */
private fun unit(goal: GoalDefinition, value: Long): String {
    val one = displayScale(goal) == 1.0 && value == 1L
    return when {
        goal.integration == "github" -> if (one) "commit" else "commits"
        goal.integration == "chess_com" && goal.metric == "wins" -> if (one) "win" else "wins"
        goal.integration == "chess_com" -> if (one) "game" else "games"
        // The metric is the unit the goal was set in: "km" or "mi".
        goal.integration == "apple_distance" -> goal.metric
        goal.integration == "leetcode" && goal.metric == "any" -> if (one) "problem" else "problems"
        goal.integration == "leetcode" -> if (one) "${goal.metric} problem" else "${goal.metric} problems"
        goal.metric == "workouts" -> if (one) "workout" else "workouts"
        goal.metric == "calories" -> "calories"
        goal.integration == "apple_sleep" -> "hours of sleep"
        goal.metric == "steps" -> if (one) "step" else "steps"
        inMinutes(goal) -> "hours"
        else -> goal.metric
    }
}

/** What a goal that's off track is called in a list. */
private fun label(goal: GoalDefinition): String =
    when (goal.integration) {
        "screen_time" -> "screen time"
        "apple_sleep" -> "sleep"
        "apple_distance" -> "distance"
        "chess_com" -> "chess ${unit(goal, 2)}"
        else -> unit(goal, 2)
    }

/** Each habit due today and not checked off yet, with its streak through yesterday. */
private suspend fun habitsLeftToday(
    userID: UUID,
    habits: List<Habit>,
    now: Long,
    zone: ZoneId,
): List<Pair<String, Int>> {
    if (habits.isEmpty()) return emptyList()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val done = checkinsFor(userID, today.minusDays(366), today)
    return habits.mapNotNull { habit ->
        if (!isDueOn(habit.requiredDays, today.dayOfWeek)) return@mapNotNull null
        val days = done[habit.id].orEmpty()
        if (today in days) null else habit.name to habitStreak(days, today, habit.requiredDays)
    }
}

/** "a, b and c", or the first [MAX_LISTED] and "N more". */
private fun listed(items: List<String>): String {
    val shown = if (items.size > MAX_LISTED) items.take(MAX_LISTED - 1) else items
    val rest = items.size - shown.size
    val all = if (rest > 0) shown + "$rest more" else shown
    return if (all.size == 1) all[0] else all.dropLast(1).joinToString(", ") + " and " + all.last()
}

private fun ordinal(n: Int): String {
    val suffix =
        if (n % 100 in 11..13) "th"
        else
            when (n % 10) {
                1 -> "st"
                2 -> "nd"
                3 -> "rd"
                else -> "th"
            }
    return "$n$suffix"
}
