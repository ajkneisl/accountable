package user

import api.Cache
import api.Error
import auth.Auth
import auth.IdentityProof
import auth.SignInMethod
import auth.SocialAuth
import auth.hasPassword
import features.competition.competitionsFor
import features.competition.shareACompetition
import features.habits.HabitColor
import integrations.api.realignDayBuckets
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import java.util.UUID
import kotlinx.serialization.Serializable

/**
 * Response when retrieving yourself.
 *
 * @param userID The ID of the user.
 * @param username The user's username.
 * @param email The user's email.
 * @param createdAt When the user created their account.
 * @param color The color that stands for them in competitions; a default until they pick one.
 * @param feedDetails Whether others see the specifics on their feed cards, or only totals.
 * @param avatarVersion When their profile picture was last set, or null if they have none.
 * @param isAdmin Whether they can moderate on the website.
 * @param bio What they wrote about themselves for their profile, or null if they haven't.
 * @param profileGoals Whether their personal goals show on their profile.
 * @param hasPassword Whether they have a password, or only Apple or Google to sign in with.
 * @param signInMethods The Apple and Google accounts that sign in to theirs.
 */
@Serializable
data class SelfResponse(
    val userID: String,
    val username: String,
    val email: String,
    val createdAt: Long,
    val timezone: String,
    val color: HabitColor,
    val feedDetails: Boolean,
    val avatarVersion: Long? = null,
    val isAdmin: Boolean = false,
    val bio: String? = null,
    val profileGoals: Boolean = true,
    val hasPassword: Boolean = true,
    val signInMethods: List<SignInMethod> = emptyList(),
)

/** Request body for [PUT /user/timezone]. */
@Serializable data class UpdateTimezoneRequest(val timezone: String)

/** Request body for [PUT /user/color]. */
@Serializable data class UpdateColorRequest(val color: HabitColor)

/** Request body for [PUT /user/bio]; null or blank clears it. */
@Serializable data class UpdateBioRequest(val bio: String? = null)

/** Response to [PUT /user/bio]: the bio as it was stored, or null if it was cleared. */
@Serializable data class BioResponse(val bio: String? = null)

/**
 * Someone's profile, as those who share a competition with them (and they themselves) see it.
 *
 * @param userID The ID of the user.
 * @param username The user's username.
 * @param createdAt When they created their account.
 * @param color The color that stands for them in competitions.
 * @param avatarVersion When their profile picture was last set, or null if they have none.
 * @param bio What they wrote about themselves, or null if they haven't.
 * @param showsGoals Whether they show their personal goals on their profile: the activity those
 *   goals earned, in their profile's feed (`GET /api/feed?actor=`).
 */
@Serializable
data class ProfileResponse(
    val userID: String,
    val username: String,
    val createdAt: Long,
    val color: HabitColor,
    val avatarVersion: Long? = null,
    val bio: String? = null,
    val showsGoals: Boolean = true,
)

/** Request body for [PUT /user/feed-details]. */
@Serializable data class UpdateFeedDetailsRequest(val enabled: Boolean)

/** Request body for [PUT /user/profile-goals]. */
@Serializable data class UpdateProfileGoalsRequest(val enabled: Boolean)

/**
 * Request body for [PUT /user/password]. An account made with Apple or Google, which has no current
 * password, sends [proof] instead, to set one.
 */
@Serializable
data class ChangePasswordRequest(
    val currentPassword: String? = null,
    val newPassword: String,
    val proof: IdentityProof? = null,
)

/** Request body for [PUT /user/email]. */
@Serializable
data class ChangeEmailRequest(
    val currentPassword: String? = null,
    val email: String,
    /** In place of [currentPassword]: a fresh identity token from a connected Apple or Google. */
    val proof: IdentityProof? = null,
)

/** Request body for [DELETE /user]. */
@Serializable
data class DeleteAccountRequest(
    val currentPassword: String? = null,
    /** In place of [currentPassword]: a fresh identity token from a connected Apple or Google. */
    val proof: IdentityProof? = null,
)

/**
 * Response when retrieving another user.
 *
 * @param userID The ID of the user.
 * @param username The user's username.
 * @param createdAt When the user created their account.
 */
@Serializable data class UserResponse(val userID: String, val username: String, val createdAt: Long)

fun Route.userRoutes() {
    authenticate("jwt") {
        route("/user") {
            get {
                val principal = call.principal<JWTPrincipal>()!!
                val userID =
                    principal.subject?.let(UUID::fromString) ?: Error.text("invalid token")

                val user = findUserByID(userID) ?: Error.notFound("user")

                call.respond(
                    SelfResponse(
                        userID = user.id.toString(),
                        username = user.username,
                        email = user.email,
                        createdAt = user.createdAt,
                        timezone = user.timezone,
                        color = user.displayColor,
                        feedDetails = user.feedDetails,
                        avatarVersion = user.avatarVersion,
                        isAdmin = user.isAdmin,
                        bio = user.bio,
                        profileGoals = user.profileGoals,
                        hasPassword = user.hasPassword,
                        signInMethods = SocialAuth.methodsOf(user.id),
                    )
                )
            }

            put("/bio") {
                val principal = call.principal<JWTPrincipal>()!!
                val userID =
                    principal.subject?.let(UUID::fromString) ?: Error.text("invalid token")

                val bio = normalizeBio(call.receive<UpdateBioRequest>().bio)
                if (!updateBio(userID, bio)) Error.notFound("user")
                call.respond(BioResponse(bio))
            }

            delete {
                val principal = call.principal<JWTPrincipal>()!!
                val userID =
                    principal.subject?.let(UUID::fromString) ?: Error.text("invalid token")

                val req = call.receive<DeleteAccountRequest>()
                Auth.deleteAccount(userID, req.currentPassword, req.proof)
                call.respond(HttpStatusCode.NoContent)
            }

            put("/password") {
                val principal = call.principal<JWTPrincipal>()!!
                val userID =
                    principal.subject?.let(UUID::fromString) ?: Error.text("invalid token")

                val req = call.receive<ChangePasswordRequest>()
                call.respond(Auth.changePassword(userID, req.currentPassword, req.newPassword, req.proof))
            }

            put("/email") {
                val principal = call.principal<JWTPrincipal>()!!
                val userID =
                    principal.subject?.let(UUID::fromString) ?: Error.text("invalid token")

                val req = call.receive<ChangeEmailRequest>()
                Auth.changeEmail(userID, req.currentPassword, req.email, req.proof)
                call.respond(HttpStatusCode.NoContent)
            }

            put("/timezone") {
                val principal = call.principal<JWTPrincipal>()!!
                val userID =
                    principal.subject?.let(UUID::fromString) ?: Error.text("invalid token")

                val req = call.receive<UpdateTimezoneRequest>()
                if (!updateTimezone(userID, req.timezone)) {
                    Error.text("invalid timezone '${req.timezone}'")
                }
                // The zone defines day boundaries, so re-bucket existing per-day data to it.
                realignDayBuckets(userID)
                call.respond(HttpStatusCode.NoContent)
            }

            put("/feed-details") {
                val principal = call.principal<JWTPrincipal>()!!
                val userID =
                    principal.subject?.let(UUID::fromString) ?: Error.text("invalid token")

                val req = call.receive<UpdateFeedDetailsRequest>()
                if (!updateFeedDetails(userID, req.enabled)) Error.notFound("user")
                call.respond(HttpStatusCode.NoContent)
            }

            put("/profile-goals") {
                val principal = call.principal<JWTPrincipal>()!!
                val userID =
                    principal.subject?.let(UUID::fromString) ?: Error.text("invalid token")

                val req = call.receive<UpdateProfileGoalsRequest>()
                if (!updateProfileGoals(userID, req.enabled)) Error.notFound("user")
                call.respond(HttpStatusCode.NoContent)
            }

            put("/color") {
                val principal = call.principal<JWTPrincipal>()!!
                val userID =
                    principal.subject?.let(UUID::fromString) ?: Error.text("invalid token")

                val req = call.receive<UpdateColorRequest>()
                if (!updateColor(userID, req.color)) Error.notFound("user")
                // Every competition they're in shows it, and so does their dashboard.
                competitionsFor(userID).forEach { Cache.invalidateCompetition(it.id) }
                Cache.invalidateUser(userID)
                call.respond(HttpStatusCode.NoContent)
            }

            get("/{name}") {
                val name = call.parameters["name"] ?: Error.text("missing username")
                val user = findUserByUsername(name) ?: Error.unauthorized("user not found")
                call.respond(
                    UserResponse(
                        userID = user.id.toString(),
                        username = user.username,
                        createdAt = user.createdAt,
                    )
                )
            }
        }

        // GET /api/users/{id}/profile: yours, or that of someone you share a competition with. To
        // anyone else they don't exist, the same as for reports. Their activity is the feed's.
        get("/users/{id}/profile") {
            val viewerID = call.principal<JWTPrincipal>()!!.subject?.let(UUID::fromString)
                ?: Error.text("invalid token")
            val userID =
                call.parameters["id"]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                    ?: Error.notFound("user")

            val user = findUserByID(userID) ?: Error.notFound("user")
            if (viewerID != userID && !shareACompetition(viewerID, userID)) Error.notFound("user")

            call.respond(
                ProfileResponse(
                    userID = user.id.toString(),
                    username = user.username,
                    createdAt = user.createdAt,
                    color = user.displayColor,
                    avatarVersion = user.avatarVersion,
                    bio = user.bio,
                    showsGoals = user.profileGoals,
                )
            )
        }
    }
}
