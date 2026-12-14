package features.goals

import api.Error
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
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import kotlinx.serialization.Serializable
import user.Users
import user.zoneOf

/** Longest name a goal can be given. */
const val GOAL_NAME_MAX = 40

/**
 * [raw] as a goal's name: trimmed, and null when blank, which shows the goal by its target and
 * metric instead. A 400 if it's longer than [GOAL_NAME_MAX].
 */
fun goalName(raw: String?): String? {
    val name = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (name.length > GOAL_NAME_MAX) Error.text("name must be at most $GOAL_NAME_MAX characters")
    return name
}

/** How often a [Goal] resets. */
@Serializable
enum class GoalPeriod {
    DAILY,
    WEEKLY,
}

/**
 * Table that contains [Goal]. Each goal has its own [id], so a user can have several on the same
 * metric, e.g. one for weightlifting workouts and one for runs.
 */
object Goals : Table("goals") {
    val id = uuid("id").clientDefault { UUID.randomUUID() }

    val userID = uuid("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE).index()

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

    /** What the user calls it; null shows it by its target and metric. */
    val name = varchar("name", GOAL_NAME_MAX).nullable()

    /**
     * The workout its card shows, for a workout goal; null picks one from [workoutTypes] when they
     * name a single type, and the integration's own icon otherwise.
     */
    val icon = enumerationByName("icon", 32, WorkoutType::class).nullable()

    /**
     * Where it's listed among its owner's goals, lowest first; ties go newest first. A new goal goes
     * above the rest, and [reorderGoals] sets them all.
     */
    val position = integer("position").default(0)

    override val primaryKey = PrimaryKey(id)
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
 * @param name What the user calls it; null shows it by its target and metric.
 * @param icon The workout its card shows, for a workout goal; null picks one from [workoutTypes].
 * @param id The goal's own identity: several goals can share a metric and period.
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
    val name: String? = null,
    val icon: WorkoutType? = null,
    val id: UUID = UUID.randomUUID(),
) : GoalDefinition

/**
 * 409 for an older app that names a goal by its integration, metric and period, when there are
 * several goals it could mean.
 */
fun ambiguousGoal(): Nothing =
    throw Error("There's more than one goal on that metric. Update the app to change it.", 409)

/**
 * Add a new goal for [userID]. Other goals on the same metric are left alone. [name] is as
 * [goalName] gives it.
 */
suspend fun createGoal(
    userID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
    target: Long,
    minWorkoutMin: Long? = null,
    requiredDays: Int = EVERY_DAY,
    workoutTypes: Set<WorkoutType>? = null,
    name: String? = null,
): Goal = suspendTransaction {
    insertGoal(userID, integration, metric, period, target, minWorkoutMin, requiredDays, workoutTypes, name)
}

private fun Transaction.insertGoal(
    userID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
    target: Long,
    minWorkoutMin: Long?,
    requiredDays: Int,
    workoutTypes: Set<WorkoutType>?,
    name: String? = null,
): Goal {
    val id = UUID.randomUUID()
    Goals.insert {
        it[Goals.id] = id
        it[Goals.userID] = userID
        it[Goals.integration] = integration
        it[Goals.metric] = metric
        it[Goals.period] = period
        it[Goals.target] = target
        it[Goals.createdAt] = System.currentTimeMillis()
        it[Goals.position] = topPosition(userID)
        it[Goals.minWorkoutMin] = minWorkoutMin
        it[Goals.requiredDays] = requiredDays
        it[Goals.workoutTypes] = encodeWorkoutTypes(normalizeWorkoutTypes(workoutTypes))
        it[Goals.name] = goalName(name)
    }
    return findGoal(userID, id)!!
}

/**
 * Add a goal, or replace the one goal [userID] has on this integration, metric and period: how
 * creating a goal worked before a user could have several on a metric, which older apps still rely
 * on. A replaced goal keeps its color and creation time but takes the new [minWorkoutMin],
 * [requiredDays] and [workoutTypes] from this week on: weeks before it keep the goal as it was (see
 * [GoalRevisions]). With several goals on the metric, it's [ambiguousGoal].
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
        val matches = findGoals(userID, integration, metric, period)
        if (matches.size > 1) ambiguousGoal()
        val current =
            matches.singleOrNull()
                ?: return@suspendTransaction insertGoal(
                    userID, integration, metric, period, target, minWorkoutMin, requiredDays, workoutTypes,
                )
        val next =
            current.copy(
                target = target,
                minWorkoutMin = minWorkoutMin,
                requiredDays = requiredDays,
                workoutTypes = normalizeWorkoutTypes(workoutTypes),
            )
        keepRevision(current, next, weekStart)
        Goals.update({ Goals.id eq current.id }) {
            it[Goals.target] = next.target
            it[Goals.minWorkoutMin] = next.minWorkoutMin
            it[Goals.requiredDays] = next.requiredDays
            it[Goals.workoutTypes] = encodeWorkoutTypes(next.workoutTypes)
        }
        findGoal(userID, current.id)!!
    }
}

/** The position that lists a new goal above all of [userID]'s others. */
private fun Transaction.topPosition(userID: UUID): Int =
    Goals.select(Goals.position).where { Goals.userID eq userID }.minOfOrNull { it[Goals.position] - 1 } ?: 0

/** All goals owned by [userID], in the order they've put them in; newest first until then. */
suspend fun goalsFor(userID: UUID): List<Goal> = suspendTransaction {
    Goals.selectAll()
        .where { Goals.userID eq userID }
        .orderBy(Goals.position to SortOrder.ASC, Goals.createdAt to SortOrder.DESC)
        .map { it.toEntity<Goal>() }
}

/**
 * List [userID]'s goals in the order of [ids], which must name each of their goals once. False,
 * changing nothing, if it doesn't.
 */
suspend fun reorderGoals(userID: UUID, ids: List<UUID>): Boolean = suspendTransaction {
    val own = Goals.select(Goals.id).where { Goals.userID eq userID }.map { it[Goals.id] }.toSet()
    if (ids.size != own.size || ids.toSet() != own) return@suspendTransaction false
    ids.forEachIndexed { index, id -> Goals.update({ Goals.id eq id }) { it[position] = index } }
    true
}

/** [userID]'s goal [id], or null if they have no such goal. */
suspend fun goalFor(userID: UUID, id: UUID): Goal? = suspendTransaction { findGoal(userID, id) }

/**
 * [userID]'s goal on this integration, metric and period, as older apps name a goal; null if they
 * have none, [ambiguousGoal] if they have several.
 */
suspend fun goalFor(
    userID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
): Goal? = suspendTransaction {
    val matches = findGoals(userID, integration, metric, period)
    if (matches.size > 1) ambiguousGoal()
    matches.singleOrNull()
}

private fun Transaction.findGoal(userID: UUID, id: UUID): Goal? =
    Goals.selectAll()
        .where { (Goals.id eq id) and (Goals.userID eq userID) }
        .firstOrNull()
        ?.toEntity<Goal>()

private fun Transaction.findGoals(
    userID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
): List<Goal> =
    Goals.selectAll()
        .where {
            (Goals.userID eq userID) and
                (Goals.integration eq integration) and
                (Goals.metric eq metric) and
                (Goals.period eq period)
        }
        .map { it.toEntity<Goal>() }

/**
 * Change [userID]'s goal [id]: its target, color, minimum workout length, required days, workout
 * types and/or name; null fields are left as they are, a [minWorkoutMin] of 0 removes the minimum,
 * an empty [workoutTypes] counts every type again, and a blank [name] goes back to showing it by
 * its target and metric. With [setIcon], [icon] replaces its icon, null going back to one picked
 * from its workout types. Returns true if [userID] has the goal.
 *
 * The change holds from the current week (in [userID]'s timezone) on. Weeks before it keep the
 * goal as it was: see [GoalRevisions].
 */
suspend fun updateGoal(
    userID: UUID,
    id: UUID,
    target: Long?,
    color: HabitColor?,
    minWorkoutMin: Long? = null,
    requiredDays: Int? = null,
    workoutTypes: Set<WorkoutType>? = null,
    name: String? = null,
    setIcon: Boolean = false,
    icon: WorkoutType? = null,
): Boolean {
    val weekStart = weekWindow(System.currentTimeMillis(), zoneOf(userID), 0).first
    return suspendTransaction {
        val current = findGoal(userID, id) ?: return@suspendTransaction false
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
        Goals.update({ Goals.id eq id }) {
            if (target != null) it[Goals.target] = target
            if (color != null) it[Goals.color] = color
            if (minWorkoutMin != null) it[Goals.minWorkoutMin] = next.minWorkoutMin
            if (requiredDays != null) it[Goals.requiredDays] = requiredDays
            if (workoutTypes != null) it[Goals.workoutTypes] = encodeWorkoutTypes(nextTypes)
            if (name != null) it[Goals.name] = goalName(name)
            if (setIcon) it[Goals.icon] = icon
        } > 0
    }
}

/** [updateGoal] for the goal older apps name by its integration, metric and period; see [goalFor]. */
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
    val goal = goalFor(userID, integration, metric, period) ?: return false
    return updateGoal(userID, goal.id, target, color, minWorkoutMin, requiredDays, workoutTypes)
}

/** Delete [userID]'s goal [id], and its [GoalRevisions]. Returns true if a row was removed. */
suspend fun deleteGoal(userID: UUID, id: UUID): Boolean = suspendTransaction {
    if (findGoal(userID, id) == null) return@suspendTransaction false
    dropRevisions(id)
    Goals.deleteWhere { it.run { Goals.id eq id } } > 0
}

/** [deleteGoal] for the goal older apps name by its integration, metric and period; see [goalFor]. */
suspend fun deleteGoal(
    userID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
): Boolean {
    val goal = goalFor(userID, integration, metric, period) ?: return false
    return deleteGoal(userID, goal.id)
}
