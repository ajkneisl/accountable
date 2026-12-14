package features.goals

import api.Cache
import api.Error
import features.competition.CompetitionGoal
import features.competition.competitionGoal
import features.competition.competitionGoalByID
import features.competition.competitionGoalRevisions
import features.competition.definitionForWeek
import features.competition.competitionsFor
import features.competition.goalsForCompetition
import features.competition.isMember
import features.habits.HabitColor
import integrations.WorkoutType
import integrations.api.Integrations
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import user.zoneOf

/**
 * Request body for creating or replacing a goal.
 *
 * @param integration Provider name; must match an enabled [integrations.api.Integration].
 * @param metric Metric key registered in [GoalMetrics] for [integration].
 * @param period One of [GoalPeriod] names: `"DAILY"` or `"WEEKLY"`.
 * @param target Positive target count for the [period] window.
 * @param minWorkoutMin For an `apple_fitness` workouts goal, the shortest workout (in minutes) that
 *   counts toward it. Omit to count every workout.
 * @param requiredDays For a daily goal, the weekdays it's due (0 = Monday … 6 = Sunday). Omit for
 *   every day.
 * @param workoutTypes For an `apple_fitness` workouts or calories goal, the only workout types that
 *   count toward it. Omit to count every type.
 * @param name What to call the goal, up to [GOAL_NAME_MAX] characters. Omit, or leave blank, to show
 *   it by its target and metric. A replaced goal keeps its name.
 * @param replace Whether to replace the goal already on this integration, metric and period, as
 *   creating a goal did before there could be several on a metric. Older apps rely on that, so it's
 *   the default; send false to always add a goal.
 */
@Serializable
data class CreateGoalRequest(
    val integration: String,
    val metric: String,
    val period: GoalPeriod,
    val target: Long,
    val minWorkoutMin: Long? = null,
    val requiredDays: List<Int>? = null,
    val workoutTypes: List<WorkoutType>? = null,
    val replace: Boolean = true,
    val name: String? = null,
)

/**
 * Request body for editing a goal. Omitted fields are left unchanged. A goal's integration, metric
 * and period can't be edited — delete it and make another instead.
 *
 * @param target New positive target count for the goal's period window.
 * @param color New card accent.
 * @param minWorkoutMin New shortest workout (minutes) that counts toward a workouts goal; 0 removes
 *   the minimum.
 * @param requiredDays New weekdays a daily goal is due (0 = Monday … 6 = Sunday).
 * @param workoutTypes New workout types that count toward a workout goal; empty counts every type.
 * @param name New name, up to [GOAL_NAME_MAX] characters; blank goes back to showing the goal by its
 *   target and metric.
 * @param icon For a workout goal, the [WorkoutType] (by name) its card shows; blank goes back to one
 *   picked from its workout types.
 */
@Serializable
data class UpdateGoalRequest(
    val target: Long? = null,
    val color: HabitColor? = null,
    val minWorkoutMin: Long? = null,
    val requiredDays: List<Int>? = null,
    val workoutTypes: List<WorkoutType>? = null,
    val name: String? = null,
    val icon: String? = null,
)

/** Request body for putting goals in order: every one of them, by ID, first to last. */
@Serializable
data class ReorderGoalsRequest(val ids: List<String>)

/** [ids] as goal IDs, or a 400 if one isn't. */
fun goalIDs(ids: List<String>): List<UUID> =
    ids.map { runCatching { UUID.fromString(it) }.getOrNull() ?: Error.text("invalid goal id") }

/**
 * Goal payload with current-period progress and the last 7 days of raw values.
 *
 * @param id The goal's own identity, whether a personal goal or a [competition]'s. Several goals can
 *   share an integration, metric and period.
 * @param name What the goal is called; null shows it by its target and metric.
 * @param integration Provider name.
 * @param metric Metric key.
 * @param period [GoalPeriod] name.
 * @param target Goal target.
 * @param progress Sum of [metric] for the current [period] window.
 * @param vals Per-day [metric] values for the last 7 UTC days, oldest first; today is `vals[6]`.
 * @param createdAt Ms epoch when the goal was created.
 * @param weekStart Monday 00:00 (ms epoch) of the current week, in the user's timezone.
 * @param weekVals The current Monday-anchored week's per-day metric values, Monday first. Lets the
 *   goal card render its week chart without a follow-up `/week` request.
 * @param weekTotal Sum of [weekVals].
 * @param color Card accent, or null to use the integration's default.
 * @param competition The competition this goal belongs to, or null for a personal goal.
 * @param minWorkoutMin Shortest workout that counts, for a workouts goal; null counts every one.
 * @param requiredDays Weekdays the goal is due, 0 = Monday. All seven unless a daily goal narrows it.
 * @param workoutTypes Workout types that count, for a workout goal; null counts every type.
 * @param icon The workout a workout goal's card shows; null picks one from [workoutTypes].
 * @param connected Whether the user has connected [integration]. Without it a limit goal's values
 *   are stand-in zeros, and it counts as missed (see [isMet]).
 */
@Serializable
data class GoalResponse(
    val id: String,
    val name: String? = null,
    val integration: String,
    val metric: String,
    val period: GoalPeriod,
    val target: Long,
    val progress: Long,
    val vals: List<Long>,
    val createdAt: Long,
    val weekStart: Long,
    val weekVals: List<Long>,
    val weekTotal: Long,
    val color: HabitColor? = null,
    val competition: GoalCompetition? = null,
    val minWorkoutMin: Long? = null,
    val requiredDays: List<Int> = daysIn(EVERY_DAY),
    val workoutTypes: List<WorkoutType>? = null,
    val icon: WorkoutType? = null,
    val connected: Boolean = true,
)

/**
 * The competition a [GoalResponse] comes from. [pictureVersion] is for its picture's URL, shown in
 * place of [icon], its emoji; with neither, it's shown by its first letter.
 */
@Serializable
data class GoalCompetition(
    val id: String,
    val name: String,
    val icon: String? = null,
    val pictureVersion: Long? = null,
)

/**
 * One Monday-anchored week of a goal's metric, returned by [GOAL_WEEK_ROUTE]. The goal is as it
 * stood that week: an edit made since only applies from the week it was made in.
 *
 * @param weekStart Monday 00:00 (ms epoch) of the week, in the user's timezone.
 * @param weekEnd The following Monday 00:00 (ms epoch), exclusive.
 * @param vals Per-day metric values for the seven days of the week, Monday first.
 * @param total Sum of [vals] — the goal's progress for that week.
 * @param target The goal's target that week (interpreted per [period]).
 * @param period The goal's reset cadence.
 * @param minWorkoutMin Shortest workout that counted that week; null counted every one.
 * @param requiredDays Weekdays the goal was due that week, 0 = Monday.
 * @param workoutTypes Workout types that counted that week; null counted every type.
 */
@Serializable
data class GoalWeekResponse(
    val weekStart: Long,
    val weekEnd: Long,
    val vals: List<Long>,
    val total: Long,
    val target: Long,
    val period: GoalPeriod,
    val minWorkoutMin: Long? = null,
    val requiredDays: List<Int> = daysIn(EVERY_DAY),
    val workoutTypes: List<WorkoutType>? = null,
)

/** Longest minimum workout length a goal accepts: a day. */
private const val MAX_WORKOUT_MIN = 24L * 60

/** 400 unless [minWorkoutMin] is absent, or a sane length on a workouts goal. Shared with competitions. */
fun validateMinWorkout(integration: String, metric: String, minWorkoutMin: Long?) {
    if (minWorkoutMin == null) return
    if (integration != "apple_fitness" || metric != "workouts") {
        Error.text("a minimum workout length only applies to workout goals")
    }
    if (minWorkoutMin !in 1..MAX_WORKOUT_MIN) {
        Error.text("minimum workout length must be between 1 and $MAX_WORKOUT_MIN minutes")
    }
}

/**
 * 400 unless [types] is absent, or a non-empty list on a workouts or calories goal. Shared with
 * competitions. Pass [allowEmpty] where an empty list means "every type again".
 */
fun validateWorkoutTypes(
    integration: String,
    metric: String,
    types: List<WorkoutType>?,
    allowEmpty: Boolean = false,
) {
    if (types == null) return
    if (!takesWorkoutTypes(integration, metric)) {
        Error.text("workout types only apply to workout and calorie goals")
    }
    if (types.isEmpty() && !allowEmpty) Error.text("pick at least one workout type")
}

/**
 * [raw] as a goal's icon: a [WorkoutType] by name, or null when blank, which goes back to one picked
 * from its workout types. A 400 if it isn't one, or the goal isn't a workout goal. Shared with
 * competitions.
 */
fun goalIcon(integration: String, metric: String, raw: String): WorkoutType? {
    if (raw.isBlank()) return null
    if (!takesWorkoutTypes(integration, metric)) Error.text("only workout goals take an icon")
    return WorkoutType.entries.firstOrNull { it.name == raw } ?: Error.text("unknown workout icon '$raw'")
}

/** 400 unless [days] is absent, or a non-empty set of weekdays on a daily goal. */
private fun validateRequiredDays(period: GoalPeriod, days: List<Int>?) {
    if (days == null) return
    if (period != GoalPeriod.DAILY) Error.text("only daily goals can require specific days")
    if (days.isEmpty()) Error.text("pick at least one day")
    if (days.any { it !in 0..6 }) Error.text("days must be between 0 (Monday) and 6 (Sunday)")
}

/**
 * POST /api/goals — add a goal for the authenticated user, or with [CreateGoalRequest.replace],
 * replace the one on its metric.
 */
private val GOAL_CREATE_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val req = call.receive<CreateGoalRequest>()

    validateMetric(req.integration, req.metric)
    if (req.target <= 0) Error.text("target must be positive")
    validateMinWorkout(req.integration, req.metric, req.minWorkoutMin)
    validateRequiredDays(req.period, req.requiredDays)
    validateWorkoutTypes(req.integration, req.metric, req.workoutTypes)
    val name = goalName(req.name)

    val requiredDays = req.requiredDays?.let(::dayMask) ?: EVERY_DAY
    val types = req.workoutTypes?.toSet()
    val goal =
        if (req.replace) {
            upsertGoal(userID, req.integration, req.metric, req.period, req.target, req.minWorkoutMin, requiredDays, types)
        } else {
            createGoal(userID, req.integration, req.metric, req.period, req.target, req.minWorkoutMin, requiredDays, types, name)
        }
    Cache.invalidateUser(userID)
    call.respond(buildGoalResponse(userID, goal, System.currentTimeMillis(), zoneOf(userID)))
}

/**
 * PUT /api/goals/order — list the authenticated user's goals in the order given, which must name
 * each of them once. Their competitions' goals keep the order their owners give them.
 */
private val GOAL_ORDER_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val ids = goalIDs(call.receive<ReorderGoalsRequest>().ids)
    if (!reorderGoals(userID, ids)) Error.text("list each of your goals once")
    Cache.invalidateUser(userID)
    call.respond(HttpStatusCode.NoContent)
}

/** GET /api/goals — list the authenticated user's goals with current progress. */
private val GOAL_LIST_ROUTE: suspend RoutingContext.() -> Unit = {
    call.respond(goalsView(call.userID()))
}

/** The authenticated user's goals with current progress + week, cached. Reused by the dashboard. */
suspend fun goalsView(userID: UUID): List<GoalResponse> =
    Cache.cachedForUser(userID, "goals", ListSerializer(GoalResponse.serializer())) {
        val now = System.currentTimeMillis()
        val zone = zoneOf(userID)
        goalsFor(userID).map { buildGoalResponse(userID, it, now, zone) }
    }

/**
 * The goals of every competition [userID] is in, with [userID]'s own progress against each. Not
 * cached: an owner editing a competition's goals only bumps that competition's cache version, which
 * a per-user entry wouldn't see.
 */
suspend fun competitionGoalsView(userID: UUID): List<GoalResponse> {
    val now = System.currentTimeMillis()
    val zone = zoneOf(userID)
    return competitionsFor(userID).flatMap { competition ->
        val source =
            GoalCompetition(
                competition.id.toString(),
                competition.name,
                competition.icon,
                competition.pictureVersion,
            )
        goalsForCompetition(competition.id).map {
            buildGoalResponse(userID, it, it.id, it.name, it.createdAt, null, now, zone, source, it.icon)
        }
    }
}

private suspend fun buildGoalResponse(
    userID: UUID,
    goal: Goal,
    now: Long,
    zone: java.time.ZoneId,
): GoalResponse =
    buildGoalResponse(userID, goal, goal.id, goal.name, goal.createdAt, goal.color, now, zone, null, goal.icon)

/** Compose one goal's full response: current-period progress, last-7-days, and this week. */
private suspend fun buildGoalResponse(
    userID: UUID,
    goal: GoalDefinition,
    id: UUID,
    name: String?,
    createdAt: Long,
    color: HabitColor?,
    now: Long,
    zone: java.time.ZoneId,
    competition: GoalCompetition?,
    icon: WorkoutType? = null,
): GoalResponse {
    val (weekStart, _) = weekWindow(now, zone, 0)
    val weekVals = weekValues(userID, goal, weekStart, zone)
    return GoalResponse(
        id = id.toString(),
        name = name,
        integration = goal.integration,
        metric = goal.metric,
        period = goal.period,
        target = goal.target,
        progress = progressFor(userID, goal, now),
        vals = perDayValues(userID, goal, days = 7, now = now),
        createdAt = createdAt,
        weekStart = weekStart,
        weekVals = weekVals,
        weekTotal = weekVals.sum(),
        color = color,
        competition = competition,
        minWorkoutMin = goal.minWorkoutMin,
        requiredDays = daysIn(goal.requiredDays),
        workoutTypes = goal.workoutTypes?.sorted(),
        icon = icon,
        connected = goal.integration in connectedIntegrations(userID),
    )
}

/**
 * GET /api/goals/{id}/week?offset=N
 *
 * Returns the Monday-anchored week of the goal's metric `offset` weeks before the current week
 * (offset 0 = this week, 1 = last week, …). Lets the UI page back through past weeks per goal.
 * Weeks are fixed Monday→Monday windows in the user's timezone. The goal is the caller's own, or
 * one of a competition they're in.
 *
 * Older apps name the goal as `/{integration}/{metric}/{period}/week`, with `competition=ID` for a
 * competition's; that's 409 where several goals match.
 */
private val GOAL_WEEK_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()

    val offset = call.request.queryParameters["offset"]?.toIntOrNull() ?: 0
    if (offset < 0) Error.text("offset must not be negative")

    val zone = zoneOf(userID)
    val (weekStart, weekEnd) = weekWindow(System.currentTimeMillis(), zone, offset)

    // The goal as it stood that week: edits since then only apply from their own week.
    val goal: GoalDefinition =
        when (val found = call.weekGoal(userID)) {
            is Goal -> found.definitionAt(goalRevisionsFor(userID), weekStart)
            is CompetitionGoal ->
                found.definitionForWeek(competitionGoalRevisions(found.competitionID), weekEnd)
            else -> Error.notFound("goal")
        }

    val vals = weekValues(userID, goal, weekStart, zone)

    call.respond(
        GoalWeekResponse(
            weekStart = weekStart,
            weekEnd = weekEnd,
            vals = vals,
            total = vals.sum(),
            target = goal.target,
            period = goal.period,
            minWorkoutMin = goal.minWorkoutMin,
            requiredDays = daysIn(goal.requiredDays),
            workoutTypes = goal.workoutTypes?.sorted(),
        )
    )
}

/**
 * PATCH /api/goals/{id} — change a goal's target, color, minimum workout length, required days,
 * workout types, name and/or icon; responds with the updated goal. The change applies from the current week
 * on; earlier weeks keep the goal as it was (see [GoalRevisions]). Older apps name the goal as
 * `/{integration}/{metric}/{period}`.
 */
private val GOAL_UPDATE_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val current = call.ownGoal(userID)
    val (integration, metric, period) = Triple(current.integration, current.metric, current.period)
    val req = call.receive<UpdateGoalRequest>()
    if (
        req.target == null &&
            req.color == null &&
            req.minWorkoutMin == null &&
            req.requiredDays == null &&
            req.workoutTypes == null &&
            req.name == null &&
            req.icon == null
    ) {
        Error.text("nothing to update")
    }
    if (req.target != null && req.target <= 0) Error.text("target must be positive")
    goalName(req.name)
    if (req.minWorkoutMin != 0L) validateMinWorkout(integration, metric, req.minWorkoutMin)
    validateRequiredDays(period, req.requiredDays)
    validateWorkoutTypes(integration, metric, req.workoutTypes, allowEmpty = true)
    val icon = req.icon?.let { goalIcon(integration, metric, it) }

    val updated =
        updateGoal(
            userID,
            current.id,
            req.target,
            req.color,
            req.minWorkoutMin,
            req.requiredDays?.let(::dayMask),
            req.workoutTypes?.toSet(),
            req.name,
            setIcon = req.icon != null,
            icon = icon,
        )
    if (!updated) Error.notFound("goal")
    Cache.invalidateUser(userID)
    val goal = goalFor(userID, current.id) ?: Error.notFound("goal")
    call.respond(buildGoalResponse(userID, goal, System.currentTimeMillis(), zoneOf(userID)))
}

/**
 * DELETE /api/goals/{id} — remove one goal. Older apps name it as `/{integration}/{metric}/{period}`.
 */
private val GOAL_DELETE_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val removed = deleteGoal(userID, call.ownGoal(userID).id)
    if (!removed) Error.notFound("goal")
    Cache.invalidateUser(userID)
    call.respond(HttpStatusCode.NoContent)
}

/**
 * [userID]'s goal this call names: by `{id}`, or as older apps do, by
 * `/{integration}/{metric}/{period}` (409 if several match). Not found if they have none.
 */
private suspend fun ApplicationCall.ownGoal(userID: UUID): Goal {
    parameters["id"]?.let { return goalFor(userID, parseGoalID(it)) ?: Error.notFound("goal") }
    val (integration, metric, period) = goalPath()
    return goalFor(userID, integration, metric, period) ?: Error.notFound("goal")
}

/**
 * The goal whose week this call asks for, or null if [userID] can't see one: their own, or one of a
 * competition they're in. By `{id}`, or as older apps do, by `/{integration}/{metric}/{period}`
 * with `competition=ID` for a competition's (409 if several match).
 */
private suspend fun ApplicationCall.weekGoal(userID: UUID): GoalDefinition? {
    parameters["id"]?.let { raw ->
        val id = parseGoalID(raw)
        return goalFor(userID, id)
            ?: competitionGoalByID(id)?.takeIf { isMember(userID, it.competitionID) }
    }
    val (integration, metric, period) = goalPath()
    val competitionID =
        request.queryParameters["competition"] ?: return goalFor(userID, integration, metric, period)
    val competition =
        runCatching { UUID.fromString(competitionID) }.getOrNull()
            ?: Error.text("invalid competition")
    if (!isMember(userID, competition)) return null
    return competitionGoal(competition, integration, metric, period)
}

private fun parseGoalID(raw: String): UUID =
    runCatching { UUID.fromString(raw) }.getOrNull() ?: Error.notFound("goal")

/** A goal's identity, as older apps address it by `/{integration}/{metric}/{period}`. */
private data class GoalPath(val integration: String, val metric: String, val period: GoalPeriod)

private fun ApplicationCall.goalPath(): GoalPath {
    val integration = parameters["integration"] ?: Error.text("missing integration")
    val metric = parameters["metric"] ?: Error.text("missing metric")
    val periodRaw = parameters["period"] ?: Error.text("missing period")
    val period =
        runCatching { GoalPeriod.valueOf(periodRaw.uppercase()) }.getOrNull()
            ?: Error.text("period must be DAILY or WEEKLY")
    return GoalPath(integration, metric, period)
}

private fun ApplicationCall.userID(): UUID =
    principal<JWTPrincipal>()!!.subject?.let(UUID::fromString) ?: Error.text("invalid token")

private fun validateMetric(integration: String, metric: String) {
    if (integration !in Integrations.byName) Error.notFound("integration")
    if (GoalMetrics.byKey[integration to metric] == null) {
        Error.text("metric '$metric' is not supported for integration '$integration'")
    }
}

fun Route.goalRoutes() {
    authenticate("jwt") {
        route("/goals") {
            post("", GOAL_CREATE_ROUTE)
            get("", GOAL_LIST_ROUTE)
            put("/order", GOAL_ORDER_ROUTE)
            get("/{id}/week", GOAL_WEEK_ROUTE)
            patch("/{id}", GOAL_UPDATE_ROUTE)
            delete("/{id}", GOAL_DELETE_ROUTE)
            // How older apps name a goal; 409 where several share the metric.
            get("/{integration}/{metric}/{period}/week", GOAL_WEEK_ROUTE)
            patch("/{integration}/{metric}/{period}", GOAL_UPDATE_ROUTE)
            delete("/{integration}/{metric}/{period}", GOAL_DELETE_ROUTE)
        }
    }
}
