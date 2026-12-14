package features.competition

import api.MappedTable
import api.suspendTransaction
import api.toEntity
import features.goals.GoalDefinition
import features.goals.GoalPeriod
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
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.upsert

/**
 * Goals attached to a [Competition]. Every member is evaluated against this same set, and the
 * primary key prevents duplicate (integration, metric, period) entries per competition.
 */
object CompetitionGoals : Table("competition_goals") {
    val competitionID =
        uuid("competition_id").references(Competitions.id, onDelete = ReferenceOption.CASCADE)

    val integration = varchar("integration", 32)
    val metric = varchar("metric", 32)
    val period = enumerationByName("period", 16, GoalPeriod::class)
    val target = long("target")
    val createdAt = long("created_at").clientDefault { System.currentTimeMillis() }

    /** See [GoalDefinition.minWorkoutMin]. */
    val minWorkoutMin = long("min_workout_min").nullable()

    /** See [GoalDefinition.workoutTypes]: a JSON array of [WorkoutType] names, or null for all. */
    val workoutTypes = text("workout_types").nullable()

    override val primaryKey = PrimaryKey(competitionID, integration, metric, period)
}

/** A single shared goal in a [Competition]. */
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
) : GoalDefinition

/**
 * Insert or replace a competition goal. Idempotent on (competition, integration, metric, period); a
 * replaced goal takes the new [target], [minWorkoutMin] and [workoutTypes] from the week of [now]
 * on: weeks already over keep the goal as it was (see [CompetitionGoalRevisions]).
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
    val normalizedTypes = normalizeWorkoutTypes(workoutTypes)
    findCompetitionGoal(competitionID, integration, metric, period)?.let { current ->
        val next = current.copy(target = target, minWorkoutMin = minWorkoutMin, workoutTypes = normalizedTypes)
        keepCompetitionRevision(current, next, now)
    }
    // An existing goal keeps its createdAt, and so its place in the newest-first order.
    CompetitionGoals.upsert(onUpdateExclude = listOf(CompetitionGoals.createdAt)) {
        it[CompetitionGoals.competitionID] = competitionID
        it[CompetitionGoals.integration] = integration
        it[CompetitionGoals.metric] = metric
        it[CompetitionGoals.period] = period
        it[CompetitionGoals.target] = target
        it[CompetitionGoals.createdAt] = System.currentTimeMillis()
        it[CompetitionGoals.minWorkoutMin] = minWorkoutMin
        it[CompetitionGoals.workoutTypes] = encodeWorkoutTypes(normalizedTypes)
    }
    findCompetitionGoal(competitionID, integration, metric, period)!!
}

/** One competition goal by its key, inside a transaction already open; null if there's none. */
private fun Transaction.findCompetitionGoal(
    competitionID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
): CompetitionGoal? =
    CompetitionGoals.selectAll()
        .where {
            (CompetitionGoals.competitionID eq competitionID) and
                (CompetitionGoals.integration eq integration) and
                (CompetitionGoals.metric eq metric) and
                (CompetitionGoals.period eq period)
        }
        .limit(1)
        .firstOrNull()
        ?.toEntity<CompetitionGoal>()

/** All goals in [competitionID], newest first. */
suspend fun goalsForCompetition(competitionID: UUID): List<CompetitionGoal> = suspendTransaction {
    CompetitionGoals.selectAll()
        .where { CompetitionGoals.competitionID eq competitionID }
        .orderBy(CompetitionGoals.createdAt, SortOrder.DESC)
        .map { it.toEntity<CompetitionGoal>() }
}

/** Delete a single competition goal, and its [CompetitionGoalRevisions]. Returns true if a row was removed. */
suspend fun deleteCompetitionGoal(
    competitionID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
): Boolean = suspendTransaction {
    dropCompetitionRevisions(competitionID, integration, metric, period)
    CompetitionGoals.deleteWhere {
        it.run {
            (CompetitionGoals.competitionID eq competitionID) and
                (CompetitionGoals.integration eq integration) and
                (CompetitionGoals.metric eq metric) and
                (CompetitionGoals.period eq period)
        }
    } > 0
}
