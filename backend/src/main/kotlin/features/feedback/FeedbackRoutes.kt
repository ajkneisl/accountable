package features.feedback

import api.Error
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import java.util.UUID

fun Route.feedbackRoutes() {
    authenticate("jwt") {
        // POST /api/feedback: { kind: BUG | IDEA | OTHER, message, appVersion?, platform? }
        post("/feedback") {
            val userID =
                call.principal<JWTPrincipal>()!!.subject?.let(UUID::fromString) ?: Error.text("invalid token")
            sendFeedback(userID, call.receive<SendFeedbackRequest>())
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
