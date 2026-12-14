package features.competition

import api.MappedTable
import api.suspendTransaction
import api.toEntity
import features.goals.GoalDefinition
import features.goals.GoalPeriod
import features.goals.GoalSpan
import features.goals.encodeWorkoutTypes
import features.goals.spansOf
import features.goals.weekWindow
import integrations.WorkoutType
import java.time.ZoneId
import java.util.UUID
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.Transaction
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.selectAll

/**
 * Earlier versions of a [CompetitionGoal]. An edit only changes the goal from the week it's made
 * in, so each edit keeps the goal as it stood here. Members span timezones, so a revision records
 * the moment of the edit ([editedAt]) rather than a week: a member's week that was over by then is
 * judged by the revision, and the week the edit falls in, by what came after it.
 */
object CompetitionGoalRevisions : Table("competition_goal_revisions") {
    val competitionID =
        uuid("competition_id").references(Competitions.id, onDelete = ReferenceOption.CASCADE)

    val integration = varchar("integration", 32)
    val metric = varchar("metric", 32)
    val period = enumerationByName("period", 16, GoalPeriod::class)

    /** Ms epoch of the edit that replaced this version. */
    val editedAt = long("edited_at")

    val target = long("target")
    val minWorkoutMin = long("min_workout_min").nullable()

    /** A JSON array of [WorkoutType] names, or null for all. */
    val workoutTypes = text("workout_types").nullable()

    override val primaryKey = PrimaryKey(competitionID, integration, metric, period, editedAt)
}

/** A [CompetitionGoal] as it stood until it was edited at [editedAt]; see [CompetitionGoalRevisions]. */
@MappedTable(CompetitionGoalRevisions::class)
data class CompetitionGoalRevision(
    val competitionID: UUID,
    override val integration: String,
    override val metric: String,
    override val period: GoalPeriod,
    val editedAt: Long,
    override val target: Long,
    override val minWorkoutMin: Long? = null,
    override val workoutTypes: Set<WorkoutType>? = null,
) : GoalDefinition

/** Whether [this] revision is of [goal]: same competition, integration, metric and period. */
fun CompetitionGoalRevision.isOf(goal: CompetitionGoal): Boolean =
    competitionID == goal.competitionID &&
        integration == goal.integration &&
        metric == goal.metric &&
        period == goal.period

/**
 * Before [current] is changed to [next] at [now], keep it as it stood. Nothing is kept when [next]
 * judges progress the same way. Must run inside a transaction.
 */
internal fun Transaction.keepCompetitionRevision(current: CompetitionGoal, next: GoalDefinition, now: Long) {
    if (
        current.target == next.target &&
            current.minWorkoutMin == next.minWorkoutMin &&
            current.workoutTypes == next.workoutTypes
    ) {
        return
    }
    CompetitionGoalRevisions.insertIgnore {
        it[CompetitionGoalRevisions.competitionID] = current.competitionID
        it[CompetitionGoalRevisions.integration] = current.integration
        it[CompetitionGoalRevisions.metric] = current.metric
        it[CompetitionGoalRevisions.period] = current.period
        it[CompetitionGoalRevisions.editedAt] = now
        it[CompetitionGoalRevisions.target] = current.target
        it[CompetitionGoalRevisions.minWorkoutMin] = current.minWorkoutMin
        it[CompetitionGoalRevisions.workoutTypes] = encodeWorkoutTypes(current.workoutTypes)
    }
}

/** Every revision of [competitionID]'s goals, oldest first. */
suspend fun competitionGoalRevisions(competitionID: UUID): List<CompetitionGoalRevision> =
    suspendTransaction {
        CompetitionGoalRevisions.selectAll()
            .where { CompetitionGoalRevisions.competitionID eq competitionID }
            .orderBy(CompetitionGoalRevisions.editedAt, SortOrder.ASC)
            .map { it.toEntity<CompetitionGoalRevision>() }
    }

/** Drop every revision of one competition goal. Must run inside a transaction. */
internal fun Transaction.dropCompetitionRevisions(
    competitionID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
) {
    CompetitionGoalRevisions.deleteWhere {
        it.run {
            (CompetitionGoalRevisions.competitionID eq competitionID) and
                (CompetitionGoalRevisions.integration eq integration) and
                (CompetitionGoalRevisions.metric eq metric) and
                (CompetitionGoalRevisions.period eq period)
        }
    }
}

/**
 * [this] goal as it stood for a week ending at [weekEnd] (ms epoch, exclusive): the first of
 * [revisions] (which may hold other goals' too) edited away once that week was over, or the goal
 * itself if it hasn't been edited since.
 */
fun CompetitionGoal.definitionForWeek(
    revisions: List<CompetitionGoalRevision>,
    weekEnd: Long,
): GoalDefinition =
    revisions.filter { it.isOf(this) && it.editedAt >= weekEnd }.minByOrNull { it.editedAt } ?: this

/**
 * [this] goal's life from [since] split at each edit, for a member in [zone]: each revision applies
 * up to the start of their week the edit fell in. See [spansOf].
 */
fun CompetitionGoal.spans(
    revisions: List<CompetitionGoalRevision>,
    since: Long,
    zone: ZoneId,
): List<GoalSpan> =
    spansOf(
        this,
        revisions
            .filter { it.isOf(this) }
            .sortedBy { it.editedAt }
            .map { it to weekWindow(it.editedAt, zone, 0).first },
        since,
    )
