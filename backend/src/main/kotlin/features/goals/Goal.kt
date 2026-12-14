package features.goals

import api.MappedTable
import api.suspendTransaction
import api.toEntity
import features.habits.HabitColor
import integrations.WorkoutType
import java.util.UUID
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.Transaction
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.upsert
import kotlinx.serialization.Serializable
import user.Users
import user.zoneOf

/** How often a [Goal] resets. */
@Serializable
enum class GoalPeriod {
    DAILY,
    WEEKLY,
}

/**
 * Table that contains [Goal]. One row per (user, integration, metric, period), enforced via the
 * composite primary key.
 */
object Goals : Table("goals") {
    val userID = uuid("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)

    /** Provider name, matches [integrations.api.Integration.name] (e.g. `"github"`). */
    val integration = varchar("integration", 32)

    /** Metric key on the integration's table (e.g. `"commits"`, `"easy"`). */
    val metric = varchar("metric", 32)

    val period = enumerationByName("period", 16, GoalPeriod::class)

    /** Target count the user wants to hit within each [period] window. */
    val target = long("target")

    val createdAt = long("created_at").clientDefault { System.currentTimeMillis() }

    /** Accent the goal's card paints with; null falls back to the integration's own color. */
    val color = enumerationByName("color", 16, HabitColor::class).nullable()

    /** See [GoalDefinition.minWorkoutMin]. */
    val minWorkoutMin = long("min_workout_min").nullable()

    /** See [GoalDefinition.requiredDays]. */
    val requiredDays = integer("required_days").default(EVERY_DAY)

    /** See [GoalDefinition.workoutTypes]: a JSON array of [WorkoutType] names, or null for all. */
    val workoutTypes = text("workout_types").nullable()

    override val primaryKey = PrimaryKey(userID, integration, metric, period)
}

/**
 * A goal a user has set for an integration metric.
 *
 * @param userID Owner of the goal.
 * @param integration Provider name; matches [integrations.api.Integration.name].
 * @param metric Metric key on the integration; must be registered in [GoalMetrics].
 * @param period How often the goal resets.
 * @param target Target count to hit each [period] window. Must be positive.
 * @param createdAt Ms epoch when the goal was created.
 * @param color Card accent, or null to use the integration's default.
 * @param minWorkoutMin Shortest workout that counts, for a workouts goal; null counts every one.
 * @param requiredDays Weekdays a daily goal is due; see [GoalDefinition.requiredDays].
 * @param workoutTypes Workout types that count, for a workout goal; null counts every type.
 */
@MappedTable(Goals::class)
data class Goal(
    val userID: UUID,
    override val integration: String,
    override val metric: String,
    override val period: GoalPeriod,
    override val target: Long,
    val createdAt: Long,
    val color: HabitColor? = null,
    override val minWorkoutMin: Long? = null,
    override val requiredDays: Int = EVERY_DAY,
    override val workoutTypes: Set<WorkoutType>? = null,
) : GoalDefinition

/**
 * Insert or replace a goal. Idempotent on (userID, integration, metric, period). A replaced goal
 * keeps its color and creation time but takes the new [minWorkoutMin], [requiredDays] and
 * [workoutTypes] from this week on: weeks before it keep the goal as it was (see [GoalRevisions]).
 */
suspend fun upsertGoal(
    userID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
    target: Long,
    minWorkoutMin: Long? = null,
    requiredDays: Int = EVERY_DAY,
    workoutTypes: Set<WorkoutType>? = null,
): Goal {
    val weekStart = weekWindow(System.currentTimeMillis(), zoneOf(userID), 0).first
    return suspendTransaction {
        val next =
            Goal(
                userID,
                integration,
                metric,
                period,
                target,
                createdAt = 0,
                minWorkoutMin = minWorkoutMin,
                requiredDays = requiredDays,
                workoutTypes = normalizeWorkoutTypes(workoutTypes),
            )
        findGoal(userID, integration, metric, period)?.let { keepRevision(it, next, weekStart) }
        // An existing goal keeps its createdAt: the Goals tab shows nothing from before it.
        Goals.upsert(onUpdateExclude = listOf(Goals.createdAt)) {
            it[Goals.userID] = userID
            it[Goals.integration] = integration
            it[Goals.metric] = metric
            it[Goals.period] = period
            it[Goals.target] = target
            it[Goals.createdAt] = System.currentTimeMillis()
            it[Goals.minWorkoutMin] = minWorkoutMin
            it[Goals.requiredDays] = requiredDays
            it[Goals.workoutTypes] = encodeWorkoutTypes(next.workoutTypes)
        }
        findGoal(userID, integration, metric, period)!!
    }
}

/** All goals owned by [userID], newest first. */
suspend fun goalsFor(userID: UUID): List<Goal> = suspendTransaction {
    Goals.selectAll()
        .where { Goals.userID eq userID }
        .orderBy(Goals.createdAt, SortOrder.DESC)
        .map { it.toEntity<Goal>() }
}

/** A single goal by its composite key, or null if [userID] has no such goal. */
suspend fun goalFor(
    userID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
): Goal? = suspendTransaction { findGoal(userID, integration, metric, period) }

/** [goalFor], inside a transaction already open. */
private fun Transaction.findGoal(
    userID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
): Goal? =
    Goals.selectAll()
        .where {
            (Goals.userID eq userID) and
                (Goals.integration eq integration) and
                (Goals.metric eq metric) and
                (Goals.period eq period)
        }
        .limit(1)
        .firstOrNull()
        ?.toEntity<Goal>()

/**
 * Change a goal's target, color, minimum workout length, required days and/or workout types; null
 * fields are left as they are, a [minWorkoutMin] of 0 removes the minimum, and an empty
 * [workoutTypes] counts every type again. Returns true if [userID] has the goal.
 *
 * The change holds from the current week (in [userID]'s timezone) on. Weeks before it keep the
 * goal as it was: see [GoalRevisions].
 */
suspend fun updateGoal(
    userID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
    target: Long?,
    color: HabitColor?,
    minWorkoutMin: Long? = null,
    requiredDays: Int? = null,
    workoutTypes: Set<WorkoutType>? = null,
): Boolean {
    val weekStart = weekWindow(System.currentTimeMillis(), zoneOf(userID), 0).first
    return suspendTransaction {
        val current = findGoal(userID, integration, metric, period) ?: return@suspendTransaction false
        val nextTypes =
            if (workoutTypes != null) normalizeWorkoutTypes(workoutTypes.ifEmpty { null })
            else current.workoutTypes
        val next =
            current.copy(
                target = target ?: current.target,
                minWorkoutMin =
                    if (minWorkoutMin != null) minWorkoutMin.takeIf { it > 0 } else current.minWorkoutMin,
                requiredDays = requiredDays ?: current.requiredDays,
                workoutTypes = nextTypes,
            )
        keepRevision(current, next, weekStart)
        Goals.update({
            (Goals.userID eq userID) and
                (Goals.integration eq integration) and
                (Goals.metric eq metric) and
                (Goals.period eq period)
        }) {
            if (target != null) it[Goals.target] = target
            if (color != null) it[Goals.color] = color
            if (minWorkoutMin != null) it[Goals.minWorkoutMin] = minWorkoutMin.takeIf { min -> min > 0 }
            if (requiredDays != null) it[Goals.requiredDays] = requiredDays
            if (workoutTypes != null) it[Goals.workoutTypes] = encodeWorkoutTypes(nextTypes)
        } > 0
    }
}

/** Delete a single goal, and its [GoalRevisions]. Returns true if a row was removed. */
suspend fun deleteGoal(
    userID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
): Boolean = suspendTransaction {
    dropRevisions(userID, integration, metric, period)
    Goals.deleteWhere {
        it.run {
            (Goals.userID eq userID) and
                (Goals.integration eq integration) and
                (Goals.metric eq metric) and
                (Goals.period eq period)
        }
    } > 0
}
