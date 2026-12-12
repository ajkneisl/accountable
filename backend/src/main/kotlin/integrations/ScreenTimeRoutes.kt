package integrations

import api.Cache
import api.Error
import auth.JwtConfig
import features.feed.publishFeed
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.application
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.post
import io.ktor.util.logging.KtorSimpleLogger
import java.util.UUID
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import notifications.NotificationKind
import notifications.screenTimeClose
import notifications.screenTimeUrgentFrom
import notifications.sendNow

private val log = KtorSimpleLogger("ScreenTimeRoutes")

/** Most days accepted by a single import call, matching sleep's limit. */
private const val MAX_IMPORT = 400

/** A day can't hold more screen time than it has minutes. */
private const val MINUTES_PER_DAY = 24L * 60

private const val DAY_MS = MINUTES_PER_DAY * 60_000

/** Request body for importing screen time from the iOS DeviceActivity monitor. */
@Serializable data class ImportScreenTimeRequest(val days: List<ImportedScreenTimeDay>)

/**
 * How many days' totals the import changed, and [urgentFromMinutes]: today's total from which the
 * phone should post each bit more use straight away, so a nearly-used-up limit is warned about in
 * time (see [screenTimeUrgentFrom]); null for no hurry.
 */
@Serializable
data class ImportScreenTimeResponse(val imported: Int, val urgentFromMinutes: Long? = null)

/**
 * POST /api/integrations/screen_time/import — store per-day screen time totals from the phone.
 * Idempotent: a past day keeps the larger of its stored and posted totals; today takes the posted one.
 */
private val SCREEN_TIME_IMPORT_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val req = call.receive<ImportScreenTimeRequest>()
    if (req.days.size > MAX_IMPORT) Error.text("at most $MAX_IMPORT days per import")
    req.days.forEach {
        if (it.minutes !in 0..MINUTES_PER_DAY) Error.text("minutes must be between 0 and 1440")
        if (it.day > System.currentTimeMillis() + DAY_MS) Error.text("day must not be in the future")
    }
    val imported = importScreenTime(userID, req.days)
    val now = System.currentTimeMillis()
    if (imported > 0) {
        Cache.invalidateUser(userID)
        publishFeed(userID)
        // The phone posts as it's used, so this reaches them while they're on it. Off the request,
        // so a slow push doesn't hold up the extension, which iOS gives only seconds.
        call.application.launch {
            sendNow(userID, NotificationKind.SCREEN_TIME_CLOSE) { screenTimeClose(userID, now) }
        }
    }
    // Only a hint for the phone: the import stands without it.
    val urgentFrom =
        runCatching { screenTimeUrgentFrom(userID, now) }
            .onFailure { log.warn("screen time hint failed: user=$userID", it) }
            .getOrNull()
    call.respond(ImportScreenTimeResponse(imported, urgentFrom))
}

/**
 * @param token Accepted only for importing screen time.
 * @param expiresAt Ms epoch the token stops working.
 */
@Serializable data class ScreenTimeTokenResponse(val token: String, val expiresAt: Long)

/**
 * POST /api/integrations/screen_time/token — a long-lived token that can only import screen time,
 * for the phone's Screen Time extension, which posts totals on its own but can't sign in. Needs a
 * normal session; the token itself can't mint another.
 */
private val SCREEN_TIME_TOKEN_ROUTE: suspend RoutingContext.() -> Unit = {
    val principal = call.principal<JWTPrincipal>()!!
    val username = principal.payload.getClaim("username").asString() ?: Error.text("invalid token")
    call.respond(
        ScreenTimeTokenResponse(
            token = JwtConfig.issueScreenTimeToken(call.userID(), username),
            expiresAt = System.currentTimeMillis() + JwtConfig.SCREEN_TIME_TOKEN_TTL_MS,
        )
    )
}

private fun ApplicationCall.userID(): UUID =
    principal<JWTPrincipal>()!!.subject?.let(UUID::fromString) ?: Error.text("invalid token")

/** Mounted under /api/integrations alongside [appleStepsRoutes]. */
fun Route.screenTimeRoutes() {
    post("/screen_time/import", SCREEN_TIME_IMPORT_ROUTE)
    post("/screen_time/token", SCREEN_TIME_TOKEN_ROUTE)
}
