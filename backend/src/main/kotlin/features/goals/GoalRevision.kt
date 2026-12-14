package features.goals

import api.MappedTable
import api.suspendTransaction
import api.toEntity
import integrations.WorkoutType
import java.util.UUID
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.Transaction
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.selectAll
import user.Users

/**
 * Earlier versions of a [Goal]. An edit only changes the goal from the week it's made in, so before
 * the first edit in a week the goal as it stood is kept here, holding for every week before that
 * one. Weeks already over keep the target, days and workout filters they were judged by.
 */
object GoalRevisions : Table("goal_revisions") {
    val userID = uuid("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val integration = varchar("integration", 32)
    val metric = varchar("metric", 32)
    val period = enumerationByName("period", 16, GoalPeriod::class)

    /**
     * Monday 00:00 (ms epoch, in the user's timezone) of the week the goal was edited in: the
     * revision applies before it, back to the previous revision's [validUntil] or the goal's start.
     */
    val validUntil = long("valid_until")

    val target = long("target")
    val minWorkoutMin = long("min_workout_min").nullable()
    val requiredDays = integer("required_days").default(EVERY_DAY)

    /** A JSON array of [WorkoutType] names, or null for all. */
    val workoutTypes = text("workout_types").nullable()

    override val primaryKey = PrimaryKey(userID, integration, metric, period, validUntil)
}

/**
 * A [Goal] as it stood for the weeks before [validUntil]; see [GoalRevisions].
 *
 * @param validUntil Monday 00:00 (ms epoch) of the week this revision stopped applying, exclusive.
 */
@MappedTable(GoalRevisions::class)
data class GoalRevision(
    val userID: UUID,
    override val integration: String,
    override val metric: String,
    override val period: GoalPeriod,
    val validUntil: Long,
    override val target: Long,
    override val minWorkoutMin: Long? = null,
    override val requiredDays: Int = EVERY_DAY,
    override val workoutTypes: Set<WorkoutType>? = null,
) : GoalDefinition

/** Whether [this] revision is of [goal]: same owner, integration, metric and period. */
fun GoalRevision.isOf(goal: Goal): Boolean =
    userID == goal.userID &&
        integration == goal.integration &&
        metric == goal.metric &&
        period == goal.period

/** Whether [a] and [b] judge progress the same way: everything but color and creation time. */
private fun sameRules(a: GoalDefinition, b: GoalDefinition): Boolean =
    a.target == b.target &&
        a.minWorkoutMin == b.minWorkoutMin &&
        a.requiredDays == b.requiredDays &&
        a.workoutTypes == b.workoutTypes

/**
 * Before [current] is changed to [next], keep it as it stood for the weeks before [weekStart] (the
 * Monday the change is made in). Only the first change in a week is kept: later ones in the same
 * week just replace the week's own version. Nothing is kept when [next] judges progress the same
 * way, or when [current] was made this week and so has no earlier weeks. Must run inside a
 * transaction.
 */
internal fun Transaction.keepRevision(current: Goal, next: GoalDefinition, weekStart: Long) {
    if (current.createdAt >= weekStart || sameRules(current, next)) return
    GoalRevisions.insertIgnore {
        it[GoalRevisions.userID] = current.userID
        it[GoalRevisions.integration] = current.integration
        it[GoalRevisions.metric] = current.metric
        it[GoalRevisions.period] = current.period
        it[GoalRevisions.validUntil] = weekStart
        it[GoalRevisions.target] = current.target
        it[GoalRevisions.minWorkoutMin] = current.minWorkoutMin
        it[GoalRevisions.requiredDays] = current.requiredDays
        it[GoalRevisions.workoutTypes] = encodeWorkoutTypes(current.workoutTypes)
    }
}

/** Every revision of [userID]'s goals, oldest first. */
suspend fun goalRevisionsFor(userID: UUID): List<GoalRevision> = suspendTransaction {
    GoalRevisions.selectAll()
        .where { GoalRevisions.userID eq userID }
        .orderBy(GoalRevisions.validUntil, SortOrder.ASC)
        .map { it.toEntity<GoalRevision>() }
}

/** Drop every revision of one goal. Must run inside a transaction. */
internal fun Transaction.dropRevisions(
    userID: UUID,
    integration: String,
    metric: String,
    period: GoalPeriod,
) {
    GoalRevisions.deleteWhere {
        it.run {
            (GoalRevisions.userID eq userID) and
                (GoalRevisions.integration eq integration) and
                (GoalRevisions.metric eq metric) and
                (GoalRevisions.period eq period)
        }
    }
}

/**
 * [this] goal as it stood at [at] (ms epoch): the earliest of [revisions] still in force then, or
 * the goal itself if it hasn't been edited since. [revisions] may hold other goals' too.
 */
fun Goal.definitionAt(revisions: List<GoalRevision>, at: Long): GoalDefinition =
    revisions.filter { it.isOf(this) && at < it.validUntil }.minByOrNull { it.validUntil } ?: this

/**
 * One stretch of a goal's life over which it was judged by a single [definition]: from [from] to
 * [until] (ms epoch, exclusive), or with no end for the goal as it stands now.
 */
data class GoalSpan(val definition: GoalDefinition, val from: Long, val until: Long?)

/**
 * [this] goal's life split at each edit, oldest first, starting at [since]: one [GoalSpan] per
 * revision in [revisions] (which may hold other goals' too), then the goal as it stands now.
 * Revisions that ended by [since] are left out.
 */
fun Goal.spans(revisions: List<GoalRevision>, since: Long): List<GoalSpan> =
    spansOf(this, revisions.filter { it.isOf(this) }.map { it to it.validUntil }, since)

/**
 * [current]'s life split into [GoalSpan]s from [since]: one per earlier version in [earlier], each
 * paired with when it stopped applying and listed oldest first, then [current] from the last of
 * those on. Of versions that stopped at the same time, the first (the one in force before any of
 * them) is kept; versions that stopped by [since] are left out.
 */
fun spansOf(
    current: GoalDefinition,
    earlier: List<Pair<GoalDefinition, Long>>,
    since: Long,
): List<GoalSpan> {
    var from = since
    val spans = mutableListOf<GoalSpan>()
    for ((definition, until) in earlier.distinctBy { it.second }.sortedBy { it.second }) {
        if (until <= from) continue
        spans += GoalSpan(definition, from, until)
        from = until
    }
    spans += GoalSpan(current, from, null)
    return spans
}
