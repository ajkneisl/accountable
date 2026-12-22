package auth

import api.Error
import api.toUUIDOrNull
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import java.util.UUID

/** The signed-in user's ID, from the request's token. Only for routes under `authenticate("jwt")`. */
fun ApplicationCall.userID(): UUID =
    principal<JWTPrincipal>()!!.subject?.toUUIDOrNull() ?: Error.text("invalid token")
