package auth

import api.Error
import com.auth0.jwt.interfaces.Payload
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import java.util.UUID
import user.findUserByID

/** The user and token of a signed-in session; a scoped token (a billboard link) has no say here. */
private fun ApplicationCall.session(): Pair<UUID, Payload> {
    val principal = principal<JWTPrincipal>()!!
    if (principal.payload.getClaim(JwtConfig.SCOPE_CLAIM).asString() != null) {
        Error.forbidden("not available with this token")
    }
    val id = principal.subject?.let(UUID::fromString) ?: Error.text("invalid token")
    return id to principal.payload
}

fun Route.mfaRoutes() {
    authenticate("jwt") {
        route("/auth/mfa") {
            // GET /api/auth/mfa
            get {
                val (id, payload) = call.session()
                val user = findUserByID(id) ?: Error.notFound("user")
                call.respond(Mfa.status(user, payload))
            }

            // POST /api/auth/mfa/setup: { currentPassword }
            post("/setup") {
                val (id, _) = call.session()
                val req = call.receive<MfaSetupRequest>()
                call.respond(Mfa.setup(id, req.currentPassword))
            }

            // POST /api/auth/mfa/enable: { code }, from the app just set up.
            post("/enable") {
                val (id, _) = call.session()
                val req = call.receive<MfaCodeRequest>()
                call.respond(Mfa.enable(id, req.code))
            }

            // POST /api/auth/mfa/verify: { code }
            post("/verify") {
                val (id, _) = call.session()
                val req = call.receive<MfaCodeRequest>()
                call.respond(Mfa.verify(id, req.code))
            }
        }
    }
}
