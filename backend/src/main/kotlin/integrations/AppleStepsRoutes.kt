package integrations

import api.Cache
import auth.userID
import features.feed.publishFeed
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.post
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import notifications.NotificationKind
import notifications.sendNow
import notifications.stepsClose

/** A sanity cap on one day's steps — well past any real day, short of junk data. */
private const val MAX_STEPS_PER_DAY = 250_000L

/** Request body for importing steps from Apple Health. */
@Serializable data class ImportStepsRequest(val days: List<ImportedStepsDay>)

/** How many days' totals the import changed. */
@Serializable data class ImportStepsResponse(val imported: Int)

/**
 * POST /api/integrations/apple_steps/import — store per-day step totals from Apple Health.
 * Idempotent: each posted day replaces that day's stored total.
 */
private val STEPS_IMPORT_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val req = call.receive<ImportStepsRequest>()
    validateDailyTotals(req.days, "steps", MAX_STEPS_PER_DAY, { it.steps }, { it.day })
    val imported = importSteps(userID, req.days)
    if (imported > 0) {
        Cache.invalidateUser(userID)
        publishFeed(userID)
        // Off the request, so a slow push doesn't hold up a sync running in the background.
        call.application.launch {
            sendNow(userID, NotificationKind.STEPS_CLOSE) { stepsClose(userID, System.currentTimeMillis()) }
        }
    }
    call.respond(ImportStepsResponse(imported))
}

/** Mounted under /api/integrations alongside [appleSleepRoutes]. */
fun Route.appleStepsRoutes() {
    post("/apple_steps/import", STEPS_IMPORT_ROUTE)
}
