package features.moderation

import api.Error
import api.toUUIDOrNull
import auth.userID
import features.feed.notVisible
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import java.util.UUID
import kotlinx.serialization.Serializable

/** Request body for reporting a comment or photo: anything the reporter wants to add. */
@Serializable data class ReportContentRequest(val details: String? = null)

private fun ApplicationCall.uuid(name: String): UUID? =
    parameters[name]?.toUUIDOrNull()

fun Route.reportRoutes() {
    authenticate("jwt") {
        // POST /api/users/{id}/report: { reason: AVATAR | USERNAME, details? }
        post("/users/{id}/report") {
            val userID = call.userID()
            val reportedID =
                call.parameters["id"]?.toUUIDOrNull()
                    ?: Error.notFound("user")

            val req = call.receive<ReportUserRequest>()
            reportUser(userID, reportedID, req.reason, req.details)
            call.respond(HttpStatusCode.NoContent)
        }

        // POST /api/feed/{id}/comments/{commentID}/report: { details? }
        post("/feed/{id}/comments/{commentID}/report") {
            val userID = call.userID()
            val postID = call.uuid("id") ?: notVisible()
            val commentID = call.uuid("commentID") ?: Error.notFound("comment")
            reportComment(userID, postID, commentID, call.receive<ReportContentRequest>().details)
            call.respond(HttpStatusCode.NoContent)
        }

        // POST /api/feed/{id}/report: { details? }, about a written update.
        post("/feed/{id}/report") {
            val userID = call.userID()
            val postID = call.uuid("id") ?: notVisible()
            reportStatus(userID, postID, call.receive<ReportContentRequest>().details)
            call.respond(HttpStatusCode.NoContent)
        }

        // POST /api/feed/{id}/photo/report: { details? }, about a workout card's proof photo.
        post("/feed/{id}/photo/report") {
            val userID = call.userID()
            val postID = call.uuid("id") ?: notVisible()
            reportWorkoutPhoto(userID, postID, call.receive<ReportContentRequest>().details)
            call.respond(HttpStatusCode.NoContent)
        }

        // POST /api/feed/{id}/caption/report: { details? }, about a workout card's caption.
        post("/feed/{id}/caption/report") {
            val userID = call.userID()
            val postID = call.uuid("id") ?: notVisible()
            reportCaption(userID, postID, call.receive<ReportContentRequest>().details)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
