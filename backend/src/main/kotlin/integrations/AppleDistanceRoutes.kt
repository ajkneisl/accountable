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

/** A sanity cap on one day's distance on foot — well past any real day, short of junk data. */
private const val MAX_METERS_PER_DAY = 300_000L

/** Request body for importing distance from Apple Health. */
@Serializable data class ImportDistanceRequest(val days: List<ImportedDistanceDay>)

/** How many days' totals the import changed. */
@Serializable data class ImportDistanceResponse(val imported: Int)

/**
 * POST /api/integrations/apple_distance/import — store per-day walking and running distance from
 * Apple Health, in metres. Idempotent: each posted day replaces that day's stored total.
 */
private val DISTANCE_IMPORT_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val req = call.receive<ImportDistanceRequest>()
    validateDailyTotals(req.days, "meters", MAX_METERS_PER_DAY, { it.meters }, { it.day })
    val imported = importDistance(userID, req.days)
    if (imported > 0) {
        Cache.invalidateUser(userID)
        publishFeed(userID)
    }
    call.respond(ImportDistanceResponse(imported))
}

/** Mounted under /api/integrations alongside [appleStepsRoutes]. */
fun Route.appleDistanceRoutes() {
    post("/apple_distance/import", DISTANCE_IMPORT_ROUTE)
}
