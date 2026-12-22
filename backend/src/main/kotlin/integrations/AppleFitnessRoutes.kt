package integrations

import api.Cache
import api.Error
import features.feed.deleteWorkoutPost
import features.feed.normalizeCaption
import features.feed.publishFeed
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.contentType
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import notifications.NotificationKind
import notifications.sendNow
import notifications.workoutProgress
import user.ImageKind
import user.Images
import user.photoJpeg
import user.receiveUpload

/** What a manually logged workout says, sent as the `workout` field beside its proof photo. */
@Serializable
data class LogWorkoutRequest(
    val type: WorkoutType,
    val durationMin: Long,
    val calories: Long,
    /** Ms epoch when the workout happened. Defaults to now if omitted. */
    val happenedAt: Long? = null,
    /** Something to say about it, shown on its card; blank or omitted for none. */
    val caption: String? = null,
)

/** Most workouts accepted by a single import call; the app pages larger backfills. */
private const val MAX_IMPORT = 500

/** Request body for importing workouts from Apple Health. */
@Serializable data class ImportWorkoutsRequest(val workouts: List<ImportedWorkout>)

/** How many of the posted workouts were new. */
@Serializable data class ImportWorkoutsResponse(val imported: Int)

/** Request body for reporting workouts deleted from Apple Health, by HealthKit UUID. */
@Serializable data class DeletedWorkoutsRequest(val externalIDs: List<String>)

/** How many of the reported workouts were removed. */
@Serializable data class DeletedWorkoutsResponse(val removed: Int)

/** GET /api/integrations/apple_fitness/workouts?date={ms} — workouts for the day containing date. */
private val WORKOUT_LIST_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val dateMs =
        call.request.queryParameters["date"]?.toLongOrNull() ?: System.currentTimeMillis()
    call.respond(workoutsForDay(userID, dateMs))
}

private val requestJson = Json { ignoreUnknownKeys = true }

/**
 * POST /api/integrations/apple_fitness/workouts — log a workout. Multipart: a `workout` field with
 * a [LogWorkoutRequest] as JSON, and a photo as proof, which is required. An app from before
 * photos sends plain JSON, and is told to update.
 */
private val WORKOUT_CREATE_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    if (call.request.contentType().match(ContentType.Application.Json)) {
        Error.text("Update Beacc to log a workout: it now needs a photo as proof.")
    }
    val upload = call.receiveUpload()
    val req =
        upload.fields["workout"]
            ?.let { runCatching { requestJson.decodeFromString<LogWorkoutRequest>(it) }.getOrNull() }
            ?: Error.text("missing workout")
    if (req.durationMin < 0) Error.text("durationMin must be non-negative")
    if (req.calories < 0) Error.text("calories must be non-negative")
    val caption = normalizeCaption(req.caption)
    val photo = upload.file ?: Error.text("add a photo as proof of your workout")
    val jpeg = withContext(Dispatchers.IO) { photoJpeg(photo) }

    val photoID = UUID.randomUUID()
    withContext(Dispatchers.IO) { Images.storage.put(ImageKind.WORKOUT, photoID, jpeg) }
    val workout =
        addWorkout(
            userID = userID,
            type = req.type,
            durationMin = req.durationMin,
            calories = req.calories,
            happenedAt = req.happenedAt ?: System.currentTimeMillis(),
            photoID = photoID,
            caption = caption,
        )
    Cache.invalidateUser(userID)
    publishFeed(userID)
    call.respond(HttpStatusCode.Created, workout)
}

/**
 * POST /api/integrations/apple_fitness/workouts/import — import Apple Health workouts. Idempotent:
 * workouts already imported (by HealthKit UUID) are skipped.
 */
private val WORKOUT_IMPORT_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val req = call.receive<ImportWorkoutsRequest>()
    if (req.workouts.size > MAX_IMPORT) Error.text("at most $MAX_IMPORT workouts per import")
    req.workouts.forEach {
        if (it.externalID.isBlank() || it.externalID.length > 64) Error.text("invalid externalID")
        if (it.durationMin < 0) Error.text("durationMin must be non-negative")
        if (it.calories < 0) Error.text("calories must be non-negative")
    }
    val imported = importWorkoutsDetailed(userID, req.workouts)
    if (imported.changed > 0) {
        Cache.invalidateUser(userID)
        publishFeed(userID)
    }
    if (imported.added.isNotEmpty()) {
        // Off the request, so a slow push doesn't hold up a sync running in the background.
        call.application.launch {
            sendNow(userID, NotificationKind.WORKOUT_PROGRESS) {
                workoutProgress(userID, imported.added, System.currentTimeMillis())
            }
        }
    }
    call.respond(ImportWorkoutsResponse(imported.changed))
}

/**
 * POST /api/integrations/apple_fitness/workouts/deleted — remove imported workouts that were deleted
 * from Apple Health. Idempotent: UUIDs never imported, or already removed, are skipped.
 */
private val WORKOUT_DELETED_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val req = call.receive<DeletedWorkoutsRequest>()
    if (req.externalIDs.size > MAX_IMPORT) Error.text("at most $MAX_IMPORT workouts per call")
    req.externalIDs.forEach {
        if (it.isBlank() || it.length > 64) Error.text("invalid externalID")
    }
    val removed = removeDeletedImports(userID, req.externalIDs)
    if (removed.isNotEmpty()) {
        Cache.invalidateUser(userID)
        removed.forEach { deleteWorkoutPost(userID, it) }
        publishFeed(userID)
    }
    call.respond(DeletedWorkoutsResponse(removed.size))
}

/** DELETE /api/integrations/apple_fitness/workouts/{id} — remove a workout. */
private val WORKOUT_DELETE_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val rawId = call.parameters["id"] ?: Error.text("missing workout id")
    val workoutID =
        runCatching { UUID.fromString(rawId) }.getOrNull()
            ?: Error.text("invalid workout id")
    val removed = removeWorkout(userID, workoutID)
    if (!removed) Error.notFound("workout")
    Cache.invalidateUser(userID)
    deleteWorkoutPost(userID, workoutID)
    // The day's totals on the other workout cards just changed too.
    publishFeed(userID)
    call.respond(HttpStatusCode.NoContent)
}

private fun ApplicationCall.userID(): UUID =
    principal<JWTPrincipal>()!!.subject?.let(UUID::fromString) ?: Error.text("invalid token")

/**
 * Mounted under /api/integrations so auth + path-prefix from [integrations.api.integrationRoutes]
 * apply. Specific paths win over the generic /{name} routes in Ktor.
 */
fun Route.appleFitnessRoutes() {
    route("/apple_fitness/workouts") {
        get("", WORKOUT_LIST_ROUTE)
        post("", WORKOUT_CREATE_ROUTE)
        post("/import", WORKOUT_IMPORT_ROUTE)
        post("/deleted", WORKOUT_DELETED_ROUTE)
        delete("/{id}", WORKOUT_DELETE_ROUTE)
    }
}
