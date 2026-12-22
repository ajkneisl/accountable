package features.feedback

import auth.userID
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post

fun Route.feedbackRoutes() {
    authenticate("jwt") {
        // POST /api/feedback: { kind: BUG | IDEA | OTHER, message, appVersion?, platform? }
        post("/feedback") {
            val userID = call.userID()
            sendFeedback(userID, call.receive<SendFeedbackRequest>())
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
