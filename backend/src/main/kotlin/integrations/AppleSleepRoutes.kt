package integrations

import api.Cache
import auth.userID
import features.feed.publishFeed
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

/** Request body for importing sleep from Apple Health. */
@Serializable data class ImportSleepRequest(val days: List<ImportedSleepDay>)

/** How many days' totals the import changed. */
@Serializable data class ImportSleepResponse(val imported: Int)

/**
 * POST /api/integrations/apple_sleep/import — store per-day sleep totals from Apple Health.
 * Idempotent: each posted day replaces that day's stored total.
 */
private val SLEEP_IMPORT_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val req = call.receive<ImportSleepRequest>()
    validateDailyTotals(req.days, "minutes", MINUTES_PER_DAY, { it.minutes }, { it.endedAt }, timeField = "endedAt")
    val imported = importSleep(userID, req.days)
    if (imported > 0) {
        Cache.invalidateUser(userID)
        publishFeed(userID)
    }
    call.respond(ImportSleepResponse(imported))
}

/** Mounted under /api/integrations alongside [appleFitnessRoutes]. */
fun Route.appleSleepRoutes() {
    post("/apple_sleep/import", SLEEP_IMPORT_ROUTE)
}
