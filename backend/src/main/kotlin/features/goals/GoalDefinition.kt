package features.goals

import api.Error
import integrations.WorkoutType
import java.time.DayOfWeek
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.json.Json

/** A [GoalDefinition.requiredDays] mask with all seven days set. */
const val EVERY_DAY = 0b1111111

/**
 * The minimum shape needed to evaluate a goal: which metric to track and how often / how much.
 * Implemented by personal [Goal]s and competition goals so both flow through the same streak and
 * progress calculations.
 */
interface GoalDefinition {
    val integration: String
    val metric: String
    val period: GoalPeriod
    val target: Long

    /**
     * For a workouts goal, the fewest minutes a workout must last to count toward it; null counts
     * every workout.
     */
    val minWorkoutMin: Long?
        get() = null

    /**
     * For a workouts or workout-calories goal, the only workout types that count toward it; null
     * counts every type.
     */
    val workoutTypes: Set<WorkoutType>?
        get() = null

    /**
     * The weekdays a daily goal has to be met on, one bit per day with Monday lowest. On other days
     * nothing is due: they neither break a streak nor add to one.
     */
    val requiredDays: Int
        get() = EVERY_DAY
}

/** Whether this goal is due on [day]. A weekly goal isn't tied to particular days, so always. */
fun GoalDefinition.isRequiredOn(day: DayOfWeek): Boolean =
    period != GoalPeriod.DAILY || requiredDays and (1 shl (day.value - 1)) != 0

/** Whether goals on this metric can be narrowed to some [WorkoutType]s. */
fun takesWorkoutTypes(integration: String, metric: String): Boolean =
    integration == "apple_fitness" && (metric == "workouts" || metric == "calories")

/**
 * Whether this goal counts only some of the workouts its metric would: a workouts goal with a
 * minimum length, or a workout goal limited to some types. The day rollup counts every workout, so
 * such a goal's progress is counted from the workouts themselves.
 */
val GoalDefinition.filtersWorkouts: Boolean
    get() =
        integration == "apple_fitness" &&
            ((metric == "workouts" && minWorkoutMin != null) ||
                (takesWorkoutTypes(integration, metric) && workoutTypes != null))

/** Whether a workout of [type] lasting [durationMin] counts toward this workout goal. */
fun GoalDefinition.countsWorkout(type: WorkoutType, durationMin: Long): Boolean =
    workoutTypes?.contains(type) != false &&
        (metric != "workouts" || durationMin >= (minWorkoutMin ?: 0L))

/**
 * [types] as a goal stores them: null when absent or naming every type, which is the same as no
 * limit, and keeps counting types added later.
 */
fun normalizeWorkoutTypes(types: Collection<WorkoutType>?): Set<WorkoutType>? =
    types?.toSet()?.takeIf { it.size < WorkoutType.entries.size }

/** [types] as the JSON a `workout_types` column holds, or null for none. */
fun encodeWorkoutTypes(types: Set<WorkoutType>?): String? =
    types?.let { Json.encodeToString(SetSerializer(WorkoutType.serializer()), it.sorted().toSet()) }

/** 400 unless [days] is a non-empty set of weekdays, 0 = Monday … 6 = Sunday. */
fun validateDays(days: List<Int>) {
    if (days.isEmpty()) Error.text("pick at least one day")
    if (days.any { it !in 0..6 }) Error.text("days must be between 0 (Monday) and 6 (Sunday)")
}

/** [days] (0 = Monday … 6 = Sunday) as a [GoalDefinition.requiredDays] mask. */
fun dayMask(days: List<Int>): Int = days.fold(0) { mask, day -> mask or (1 shl day) }

/** The days set in [mask], as [dayMask] takes them. */
fun daysIn(mask: Int): List<Int> = (0..6).filter { mask and (1 shl it) != 0 }
