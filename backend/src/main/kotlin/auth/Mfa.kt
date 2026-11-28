package auth

import api.Error
import com.auth0.jwt.interfaces.Payload
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import user.User
import user.enableTotp
import user.findUserByID
import user.setTotpSecret
import user.useTotpStep

/**
 * Where the signed-in user stands with two-factor authentication.
 *
 * @param required Whether they need it: admins do, to moderate.
 * @param enabled Whether they've set it up.
 * @param verified Whether this session entered a code recently enough to moderate.
 * @param verifiedUntil When this session's code stops counting, if [verified].
 */
@Serializable
data class MfaStatusResponse(
    val required: Boolean,
    val enabled: Boolean,
    val verified: Boolean,
    val verifiedUntil: Long? = null,
)

/** Request body for [POST /auth/mfa/setup]. */
@Serializable data class MfaSetupRequest(val currentPassword: String)

/**
 * A new secret to add to an authenticator app; it does nothing until a code from it is entered.
 *
 * @param secret The secret, Base32, for typing in by hand.
 * @param uri The `otpauth://` link, for a QR code.
 */
@Serializable data class MfaSetupResponse(val secret: String, val uri: String)

/** Request body for [POST /auth/mfa/enable] and [POST /auth/mfa/verify]. */
@Serializable data class MfaCodeRequest(val code: String)

/**
 * An access token for the same session, marked as verified with a code.
 *
 * @param accessToken Replaces the session's access token; its refresh token stays the same.
 * @param accessTokenExpiresAt When [accessToken] expires, after which a refresh gives an unverified
 *   one again.
 */
@Serializable data class MfaAccessResponse(val accessToken: String, val accessTokenExpiresAt: Long)

/**
 * Two-factor authentication with an authenticator app. It guards moderation only: signing in still
 * takes just a password, and a session becomes able to moderate for [JwtConfig.MFA_TOKEN_TTL_MS]
 * once its owner enters a code.
 */
object Mfa {
    private val log = LoggerFactory.getLogger(Mfa::class.java)

    /** Wrong codes allowed in [LOCKOUT_MS] before codes are refused for the rest of it. */
    private const val MAX_FAILURES = 5
    private const val LOCKOUT_MS = 15L * 60 * 1000

    private data class Failures(val count: Int, val since: Long)

    /** Recent wrong codes per user. In memory, so it covers this one server. */
    private val failures = ConcurrentHashMap<UUID, Failures>()

    /**
     * When the token with [payload] was verified with a code, if it was, and that still counts for
     * [user]: within [JwtConfig.MFA_TOKEN_TTL_MS], and after they last set two-factor up.
     */
    fun verifiedAt(user: User, payload: Payload, now: Long = System.currentTimeMillis()): Long? {
        val enabledAt = user.totpEnabledAt ?: return null
        val at = payload.getClaim(JwtConfig.MFA_CLAIM).asLong() ?: return null
        return at.takeIf { it >= enabledAt && now - it < JwtConfig.MFA_TOKEN_TTL_MS }
    }

    fun status(user: User, payload: Payload): MfaStatusResponse {
        val at = verifiedAt(user, payload)
        return MfaStatusResponse(
            required = user.isAdmin,
            enabled = user.totpEnabledAt != null,
            verified = at != null,
            verifiedUntil = at?.let { it + JwtConfig.MFA_TOKEN_TTL_MS },
        )
    }

    /**
     * Start setting up two-factor for [userID] after checking [password], which keeps someone with
     * only a stolen session from adding their own app. Starting again replaces an unconfirmed
     * secret; once confirmed, it can only be reset in the database.
     */
    fun setup(userID: UUID, password: String): MfaSetupResponse {
        val user = Auth.requirePassword(userID, password)
        if (!user.isAdmin) Error.forbidden("two-factor authentication is only for admins")
        if (user.totpEnabledAt != null) Error.text("two-factor authentication is already set up")

        val secret = Totp.newSecret()
        setTotpSecret(userID, secret)
        return MfaSetupResponse(secret, Totp.uri(secret, user.username))
    }

    /** Confirm setup with a [code] from the new app. This session counts as verified right away. */
    fun enable(userID: UUID, code: String): MfaAccessResponse {
        val user = findUserByID(userID) ?: Error.notFound("user")
        if (user.totpEnabledAt != null) Error.text("two-factor authentication is already set up")
        val secret = user.totpSecret ?: Error.text("start setting up two-factor authentication first")

        val step = check(user, secret, code)
        val now = System.currentTimeMillis()
        if (!enableTotp(userID, now, step)) Error.text("two-factor authentication is already set up")
        log.info("User {} turned on two-factor authentication", userID)
        return access(user, now)
    }

    /** Verify this session with a [code]. Each code works once. */
    fun verify(userID: UUID, code: String): MfaAccessResponse {
        val user = findUserByID(userID) ?: Error.notFound("user")
        val secret =
            user.totpSecret?.takeIf { user.totpEnabledAt != null }
                ?: Error.text("two-factor authentication isn't set up")

        val step = check(user, secret, code)
        if (!useTotpStep(userID, step)) Error.text("that code was already used; wait for the next one")
        return access(user, System.currentTimeMillis())
    }

    /** The time step [code] is right for, counting it against [user] if it's wrong. */
    private fun check(user: User, secret: String, code: String): Long {
        val now = System.currentTimeMillis()
        failures[user.id]?.let {
            if (it.count >= MAX_FAILURES && now - it.since < LOCKOUT_MS) {
                throw Error("too many wrong codes; try again in 15 minutes", 429)
            }
        }
        val step = Totp.matchingStep(secret, code, now)
        if (step == null) {
            failures.compute(user.id) { _, f ->
                if (f == null || now - f.since >= LOCKOUT_MS) Failures(1, now)
                else f.copy(count = f.count + 1)
            }
            Error.text("that code isn't right")
        }
        failures.remove(user.id)
        return step
    }

    private fun access(user: User, verifiedAt: Long) =
        MfaAccessResponse(
            accessToken = JwtConfig.issueMfaAccessToken(user.id, user.username, verifiedAt),
            accessTokenExpiresAt = verifiedAt + JwtConfig.MFA_TOKEN_TTL_MS,
        )

    /** Forget recorded wrong codes; for tests. */
    internal fun resetFailures() = failures.clear()
}
