package features.moderation

import api.Error
import auth.JwtConfig
import auth.Mfa
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import features.feedback.archiveFeedback
import features.feedback.listFeedback
import java.util.UUID
import user.findUserByID

/**
 * The signed-in admin's ID. Checked against the database on every request, so taking admin away
 * works at once. The session must have entered a two-factor code recently (see [Mfa]), so a
 * password alone can't moderate. A scoped token (a billboard link, the Screen Time extension) acts
 * for its user but never as a moderator, even when that user is an admin.
 */
private fun ApplicationCall.requireAdmin(): UUID {
    val principal = principal<JWTPrincipal>()!!
    if (principal.payload.getClaim(JwtConfig.SCOPE_CLAIM).asString() != null) {
        Error.forbidden("admins only")
    }
    val id = principal.subject?.let(UUID::fromString) ?: Error.text("invalid token")
    val user = findUserByID(id)
    if (user?.isAdmin != true) Error.forbidden("admins only")
    if (user.totpEnabledAt == null) Error.forbidden("set up two-factor authentication first")
    if (Mfa.verifiedAt(user, principal.payload) == null) Error.forbidden("enter a two-factor code")
    return id
}

/** The UUID in path parameter [name], or a not-found for [item]. */
private fun ApplicationCall.uuidParam(name: String, item: String): UUID =
    parameters[name]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        ?: Error.notFound(item)

fun Route.adminRoutes() {
    authenticate("jwt") {
        route("/admin") {
            // GET /api/admin/stats
            get("/stats") {
                call.requireAdmin()
                call.respond(adminStats())
            }

            // GET /api/admin/reports?resolved=true|false (default false)
            get("/reports") {
                call.requireAdmin()
                val resolved = call.request.queryParameters["resolved"] == "true"
                call.respond(listReports(resolved))
            }

            // GET /api/admin/reports/{id}/picture?index={n}: the copy kept when the picture was
            // reported; for an update, its nth photo (from 0, the default).
            get("/reports/{id}/picture") {
                call.requireAdmin()
                val index = call.request.queryParameters["index"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                val jpeg = reportedPicture(call.uuidParam("id", "report"), index)
                if (jpeg == null) {
                    call.respond(HttpStatusCode.NotFound)
                    return@get
                }
                call.response.header(HttpHeaders.CacheControl, "private, no-store")
                call.respondBytes(jpeg, ContentType.Image.JPEG)
            }

            // POST /api/admin/reports/{id}/resolve: { action: DISMISS | REMOVE_PICTURE | RESET_USERNAME }
            post("/reports/{id}/resolve") {
                val admin = call.requireAdmin()
                val req = call.receive<ResolveReportRequest>()
                resolveReport(call.uuidParam("id", "report"), admin, req.action)
                call.respond(HttpStatusCode.NoContent)
            }

            // GET /api/admin/feedback?archived=true|false (default false)
            get("/feedback") {
                call.requireAdmin()
                call.respond(listFeedback(call.request.queryParameters["archived"] == "true"))
            }

            // PUT /api/admin/feedback/{id}/archive: file it away. DELETE brings it back.
            put("/feedback/{id}/archive") {
                val admin = call.requireAdmin()
                archiveFeedback(call.uuidParam("id", "feedback"), admin, archived = true)
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/feedback/{id}/archive") {
                val admin = call.requireAdmin()
                archiveFeedback(call.uuidParam("id", "feedback"), admin, archived = false)
                call.respond(HttpStatusCode.NoContent)
            }

            // DELETE /api/admin/users/{id}: delete the account and all its data.
            delete("/users/{id}") {
                val admin = call.requireAdmin()
                deleteUserAsAdmin(call.uuidParam("id", "user"), admin)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}
