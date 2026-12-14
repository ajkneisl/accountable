package features.competition

import api.MappedTable
import api.suspendTransaction
import api.toEntity
import features.goals.GoalDefinition
import features.goals.GOAL_NAME_MAX
import features.goals.GoalPeriod
import features.goals.goalName
import features.goals.ambiguousGoal
import features.goals.encodeWorkoutTypes
import features.goals.normalizeWorkoutTypes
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

/**
 * Goals attached to a [Competition]. Every member is evaluated against this same set. Each goal has
 * its own [id], so a competition can have several on the same metric, e.g. one for weightlifting
 * workouts and one for runs.
 */
object CompetitionGoals : Table("competition_goals") {
    val id = uuid("id").clientDefault { UUID.randomUUID() }

    val competitionID =
        uuid("competition_id").references(Competitions.id, onDelete = ReferenceOption.CASCADE).index()

    val integration = varchar("integration", 32)
    val metric = varchar("metric", 32)
    val period = enumerationByName("period", 16, GoalPeriod::class)
    val target = long("target")
    val createdAt = long("created_at").clientDefault { System.currentTimeMillis() }

    /** See [GoalDefinition.minWorkoutMin]. */
    val minWorkoutMin = long("min_workout_min").nullable()

    /** See [GoalDefinition.workoutTypes]: a JSON array of [WorkoutType] names, or null for all. */
    val workoutTypes = text("workout_types").nullable()

    /** What the owner calls it; null shows it by its target and metric. */
    val name = varchar("name", GOAL_NAME_MAX).nullable()

    /**
     * The workout its card shows, for a workout goal; null picks one from [workoutTypes] when they
     * name a single type, and the integration's own icon otherwise.
     */
    val icon = enumerationByName("icon", 32, WorkoutType::class).nullable()

    /**
     * Where it's listed among the competition's goals, the same for every member, lowest first;
     * ties go newest first. A new goal goes above the rest, and [reorderCompetitionGoals] sets them
     * all.
     */
    val position = integer("position").default(0)

    override val primaryKey = PrimaryKey(id)
}

/**
 * A single shared goal in a [Competition]. [name] is what the owner calls it, or null to show it by
 * its target and metric; [icon] is the workout its card shows, or null to pick one from
 * [workoutTypes]; [id] is its own identity.
 */
@MappedTable(CompetitionGoals::class)
data class CompetitionGoal(
    val competitionID: UUID,
    override val integration: String,
    override val metric: String,
    override val period: GoalPeriod,
    override val target: Long,
    val createdAt: Long,
    override val minWorkoutMin: Long? = null,
    override val workoutTypes: Set<WorkoutType>? = null,
    val name: String? = null,
    val icon: WorkoutType? = null,
    val id: UUID = UUID.randomUUID(),
) : GoalDefinition

/**
 * Add a goal to [competitionID]. Other goals on the same metric are left alone. [name] is as
 * [goalName] gives it.
 */
suspend fun createCompetitionGoal(
    competitionID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
    target: Long,
    minWorkoutMin: Long? = null,
    workoutTypes: Set<WorkoutType>? = null,
    name: String? = null,
): CompetitionGoal = suspendTransaction {
    insertCompetitionGoal(competitionID, integration, metric, period, target, minWorkoutMin, workoutTypes, name)
}

private fun Transaction.insertCompetitionGoal(
    competitionID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
    target: Long,
    minWorkoutMin: Long?,
    workoutTypes: Set<WorkoutType>?,
    name: String? = null,
): CompetitionGoal {
    val id = UUID.randomUUID()
    CompetitionGoals.insert {
        it[CompetitionGoals.id] = id
        it[CompetitionGoals.competitionID] = competitionID
        it[CompetitionGoals.integration] = integration
        it[CompetitionGoals.metric] = metric
        it[CompetitionGoals.period] = period
        it[CompetitionGoals.target] = target
        it[CompetitionGoals.createdAt] = System.currentTimeMillis()
        it[CompetitionGoals.position] =
            CompetitionGoals.select(CompetitionGoals.position)
                .where { CompetitionGoals.competitionID eq competitionID }
                .minOfOrNull { row -> row[CompetitionGoals.position] - 1 } ?: 0
        it[CompetitionGoals.minWorkoutMin] = minWorkoutMin
        it[CompetitionGoals.workoutTypes] = encodeWorkoutTypes(normalizeWorkoutTypes(workoutTypes))
        it[CompetitionGoals.name] = goalName(name)
    }
    return findCompetitionGoal(competitionID, id)!!
}

/**
 * Add a goal to [competitionID], or replace its one goal on this integration, metric and period:
 * how adding a goal worked before a competition could have several on a metric, which older apps
 * still rely on to edit one. A replaced goal takes the new [target], [minWorkoutMin] and
 * [workoutTypes] from the week of [now] on: weeks already over keep the goal as it was (see
 * [CompetitionGoalRevisions]). With several goals on the metric, it's [ambiguousGoal].
 */
suspend fun upsertCompetitionGoal(
    competitionID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
    target: Long,
    minWorkoutMin: Long? = null,
    workoutTypes: Set<WorkoutType>? = null,
    now: Long = System.currentTimeMillis(),
): CompetitionGoal = suspendTransaction {
    val matches = findCompetitionGoals(competitionID, integration, metric, period)
    if (matches.size > 1) ambiguousGoal()
    val current =
        matches.singleOrNull()
            ?: return@suspendTransaction insertCompetitionGoal(
                competitionID, integration, metric, period, target, minWorkoutMin, workoutTypes,
            )
    val next =
        current.copy(
            target = target,
            minWorkoutMin = minWorkoutMin,
            workoutTypes = normalizeWorkoutTypes(workoutTypes),
        )
    keepCompetitionRevision(current, next, now)
    CompetitionGoals.update({ CompetitionGoals.id eq current.id }) {
        it[CompetitionGoals.target] = next.target
        it[CompetitionGoals.minWorkoutMin] = next.minWorkoutMin
        it[CompetitionGoals.workoutTypes] = encodeWorkoutTypes(next.workoutTypes)
    }
    findCompetitionGoal(competitionID, current.id)!!
}

/**
 * Change [competitionID]'s goal [id]: its target, minimum workout length, workout types and/or
 * name; null fields are left as they are, a [minWorkoutMin] of 0 removes the minimum, an empty
 * [workoutTypes] counts every type again, and a blank [name] goes back to showing it by its target
 * and metric. With [setIcon], [icon] replaces its icon, null going back to one picked from its
 * workout types. The change holds from the week of [now] on: weeks already
 * over keep the goal as it was (see [CompetitionGoalRevisions]). Null if there's no such goal.
 */
suspend fun updateCompetitionGoal(
    competitionID: UUID,
    id: UUID,
    target: Long?,
    minWorkoutMin: Long? = null,
    workoutTypes: Set<WorkoutType>? = null,
    now: Long = System.currentTimeMillis(),
    name: String? = null,
    setIcon: Boolean = false,
    icon: WorkoutType? = null,
): CompetitionGoal? = suspendTransaction {
    val current = findCompetitionGoal(competitionID, id) ?: return@suspendTransaction null
    val next =
        current.copy(
            target = target ?: current.target,
            minWorkoutMin =
                if (minWorkoutMin != null) minWorkoutMin.takeIf { it > 0 } else current.minWorkoutMin,
            workoutTypes =
                if (workoutTypes != null) normalizeWorkoutTypes(workoutTypes.ifEmpty { null })
                else current.workoutTypes,
            name = if (name != null) goalName(name) else current.name,
            icon = if (setIcon) icon else current.icon,
        )
    keepCompetitionRevision(current, next, now)
    CompetitionGoals.update({ CompetitionGoals.id eq id }) {
        it[CompetitionGoals.target] = next.target
        it[CompetitionGoals.minWorkoutMin] = next.minWorkoutMin
        it[CompetitionGoals.workoutTypes] = encodeWorkoutTypes(next.workoutTypes)
        it[CompetitionGoals.name] = next.name
        it[CompetitionGoals.icon] = next.icon
    }
    next
}

/** [competitionID]'s goal [id], or null if it has no such goal. */
suspend fun competitionGoal(competitionID: UUID, id: UUID): CompetitionGoal? =
    suspendTransaction { findCompetitionGoal(competitionID, id) }

/** The competition goal [id], whichever competition it's in; null if there's none. */
suspend fun competitionGoalByID(id: UUID): CompetitionGoal? = suspendTransaction {
    CompetitionGoals.selectAll()
        .where { CompetitionGoals.id eq id }
        .firstOrNull()
        ?.toEntity<CompetitionGoal>()
}

/**
 * [competitionID]'s goal on this integration, metric and period, as older apps name one; null if
 * it has none, [ambiguousGoal] if it has several.
 */
suspend fun competitionGoal(
    competitionID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
): CompetitionGoal? = suspendTransaction {
    val matches = findCompetitionGoals(competitionID, integration, metric, period)
    if (matches.size > 1) ambiguousGoal()
    matches.singleOrNull()
}

private fun Transaction.findCompetitionGoal(competitionID: UUID, id: UUID): CompetitionGoal? =
    CompetitionGoals.selectAll()
        .where { (CompetitionGoals.id eq id) and (CompetitionGoals.competitionID eq competitionID) }
        .firstOrNull()
        ?.toEntity<CompetitionGoal>()

private fun Transaction.findCompetitionGoals(
    competitionID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
): List<CompetitionGoal> =
    CompetitionGoals.selectAll()
        .where {
            (CompetitionGoals.competitionID eq competitionID) and
                (CompetitionGoals.integration eq integration) and
                (CompetitionGoals.metric eq metric) and
                (CompetitionGoals.period eq period)
        }
        .map { it.toEntity<CompetitionGoal>() }

/** All goals in [competitionID], in the order its owner put them in; newest first until then. */
suspend fun goalsForCompetition(competitionID: UUID): List<CompetitionGoal> = suspendTransaction {
    CompetitionGoals.selectAll()
        .where { CompetitionGoals.competitionID eq competitionID }
        .orderBy(CompetitionGoals.position to SortOrder.ASC, CompetitionGoals.createdAt to SortOrder.DESC)
        .map { it.toEntity<CompetitionGoal>() }
}

/**
 * List [competitionID]'s goals in the order of [ids], for every member, which must name each of its
 * goals once. False, changing nothing, if it doesn't.
 */
suspend fun reorderCompetitionGoals(competitionID: UUID, ids: List<UUID>): Boolean = suspendTransaction {
    val own =
        CompetitionGoals.select(CompetitionGoals.id)
            .where { CompetitionGoals.competitionID eq competitionID }
            .map { it[CompetitionGoals.id] }
            .toSet()
    if (ids.size != own.size || ids.toSet() != own) return@suspendTransaction false
    ids.forEachIndexed { index, id ->
        CompetitionGoals.update({ CompetitionGoals.id eq id }) { it[position] = index }
    }
    true
}

/**
 * Delete [competitionID]'s goal [id], and its [CompetitionGoalRevisions]. Returns true if a row was
 * removed.
 */
suspend fun deleteCompetitionGoal(competitionID: UUID, id: UUID): Boolean = suspendTransaction {
    if (findCompetitionGoal(competitionID, id) == null) return@suspendTransaction false
    dropCompetitionRevisions(id)
    CompetitionGoals.deleteWhere { it.run { CompetitionGoals.id eq id } } > 0
}

/** [deleteCompetitionGoal] for the goal older apps name by integration, metric and period. */
suspend fun deleteCompetitionGoal(
    competitionID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
): Boolean {
    val goal = competitionGoal(competitionID, integration, metric, period) ?: return false
    return deleteCompetitionGoal(competitionID, goal.id)
}
