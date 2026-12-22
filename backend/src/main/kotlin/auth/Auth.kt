package auth

import api.Error
import api.MultiError
import at.favre.lib.crypto.bcrypt.BCrypt
import features.competition.ownedCompetitionPictures
import integrations.workoutPhotosOf
import features.feed.feedPhotosOf
import org.slf4j.LoggerFactory
import user.ImageKind
import user.Images
import user.User
import user.createToken
import user.createUser
import user.deleteAllTokensForUser
import user.deleteUser
import user.deleteToken
import user.deleteTokensReplacing
import user.findActiveTokens
import user.findDisplayToken
import user.findUserByDisplayToken
import user.findUserByEmail
import user.findUserByID
import user.findUserByUsername
import user.setDisplayToken
import user.timezoneOrUTC
import user.updateEmail
import user.updatePassword
import api.verify.verify
import java.security.SecureRandom
import java.util.HexFormat
import java.util.UUID
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.transactions.transaction

/**
 * A token response to signing in.
 *
 * @param accessToken The access token.
 * @param accessTokenExpiresAt When [accessToken] expires.
 * @param refreshToken The token to refresh [accessToken]
 * @param refreshTokenExpiresAt When [refreshToken] expires.
 */
@Serializable
data class TokenResponse(
    val accessToken: String,
    val accessTokenExpiresAt: Long,
    val refreshToken: String,
    val refreshTokenExpiresAt: Long,
)

/** @param token The token to put in a billboard link. */
@Serializable data class DisplayTokenResponse(val token: String)

/**
 * Read-only access for a billboard display.
 *
 * @param accessToken An access token the server only accepts on GET requests.
 * @param accessTokenExpiresAt When [accessToken] expires.
 */
@Serializable
data class DisplayAccessResponse(val accessToken: String, val accessTokenExpiresAt: Long)

/** Handle authorization! */
object Auth {
    private val log = LoggerFactory.getLogger(Auth::class.java)
    private val random = SecureRandom()

    /**
     * Register a user.
     *
     * @param username The user provided username.
     * @param email The user provided email.
     * @param plainPassword The user provided password.
     * @param timezone The user's IANA timezone id; ignored and replaced with UTC if unparseable.
     */
    suspend fun register(
        username: String,
        email: String,
        plainPassword: String,
        timezone: String = "UTC",
    ): TokenResponse {
        if (findUserByUsername(username) != null) Error.unauthorized("username already taken")

        val errors = User(UUID.randomUUID(), username, "", email, 0).verify().toMutableList()
        errors += passwordErrors(plainPassword)
        if (errors.isNotEmpty()) MultiError.texts(errors)

        val tz = timezoneOrUTC(timezone)
        val hash = BCrypt.withDefaults().hashToString(12, plainPassword.toCharArray())
        val user = createUser(username, email, hash, tz)

        return issueTokens(user)
    }

    /**
     * Login
     *
     * @param username The user provided username.
     * @param plainPassword The user provided password.
     */
    fun login(username: String, plainPassword: String): TokenResponse {
        val user = findUserByUsername(username) ?: Error.unauthorized("invalid credentials")
        // Made with Apple or Google: there's no password to match.
        if (!user.hasPassword) Error.unauthorized("invalid credentials")
        val ok = BCrypt.verifyer().verify(plainPassword.toCharArray(), user.password).verified
        if (!ok) Error.unauthorized("invalid credentials")
        return issueTokens(user)
    }

    /**
     * Change [userID]'s password after checking [currentPassword], or set one on an account made
     * with Apple or Google after checking [proof] (see [requireOwner]). Every existing session is
     * revoked, and a fresh token pair is returned so the caller stays signed in.
     */
    fun changePassword(
        userID: UUID,
        currentPassword: String?,
        newPassword: String,
        proof: IdentityProof? = null,
    ): TokenResponse {
        val user = requireOwner(userID, currentPassword, proof)
        val errors = passwordErrors(newPassword)
        if (errors.isNotEmpty()) MultiError.texts(errors)

        updatePassword(userID, BCrypt.withDefaults().hashToString(12, newPassword.toCharArray()))
        deleteAllTokensForUser(userID)
        return issueTokens(user)
    }

    /** Change [userID]'s email after checking [currentPassword] or [proof] (see [requireOwner]). */
    fun changeEmail(userID: UUID, currentPassword: String?, email: String, proof: IdentityProof? = null) {
        val user = requireOwner(userID, currentPassword, proof)
        val trimmed = email.trim()
        if (trimmed.isBlank()) Error.text("email must not be blank")
        if (trimmed.length > 320) Error.text("email must be at most 320 characters")
        if (trimmed == user.email) return
        // Changing only its capitals finds their own account.
        if (findUserByEmail(trimmed).let { it != null && it.id != userID }) Error.text("email is already taken")
        updateEmail(userID, trimmed)
    }

    /**
     * Permanently delete [userID] and all of its data after checking [currentPassword] or [proof]
     * (see [requireOwner]).
     */
    fun deleteAccount(userID: UUID, currentPassword: String?, proof: IdentityProof? = null) {
        requireOwner(userID, currentPassword, proof)
        purgeAccount(userID)
    }

    /** Delete [userID], everything it owns, and its picture, without asking for a password. */
    fun purgeAccount(userID: UUID) {
        // Read first: the workouts go with the account. Photos left behind are only orphaned.
        val photos =
            runCatching { workoutPhotosOf(userID) }
                .onFailure { log.warn("couldn't list the workout photos of {}", userID, it) }
                .getOrDefault(emptyList())
        val postPhotos =
            runCatching { feedPhotosOf(userID) }
                .onFailure { log.warn("couldn't list the feed photos of {}", userID, it) }
                .getOrDefault(emptyList())
        // The competitions they own go with the account too.
        val competitionPictures =
            runCatching { ownedCompetitionPictures(userID) }
                .onFailure { log.warn("couldn't list the competition pictures of {}", userID, it) }
                .getOrDefault(emptyList())
        val appleTokens =
            runCatching { SocialAuth.appleTokensOf(userID) }
                .onFailure { log.warn("couldn't list the Apple tokens of {}", userID, it) }
                .getOrDefault(emptyList())
        deleteUser(userID)
        // Apple asks that a deleted account's Sign in with Apple be revoked, so it's gone there too.
        appleTokens.forEach { token ->
            runCatching { AppleTokens.revoke(token) }
                .onFailure { log.warn("couldn't revoke an Apple token of deleted user {}", userID, it) }
        }
        // The account is gone either way; a picture left behind is only orphaned.
        runCatching { Images.storage.delete(ImageKind.AVATAR, userID) }
            .onFailure { log.warn("couldn't delete the picture of deleted user {}", userID, it) }
        competitionPictures.forEach { competition ->
            runCatching { Images.storage.delete(ImageKind.COMPETITION, competition) }
                .onFailure { log.warn("couldn't delete the picture of competition {}", competition, it) }
        }
        photos.forEach { photo ->
            runCatching { Images.storage.delete(ImageKind.WORKOUT, photo) }
                .onFailure { log.warn("couldn't delete workout photo {} of deleted user {}", photo, userID, it) }
        }
        postPhotos.forEach { photo ->
            runCatching { Images.storage.delete(ImageKind.POST, photo) }
                .onFailure { log.warn("couldn't delete feed photo {} of deleted user {}", photo, userID, it) }
        }
    }

    /**
     * Load [userID] and check [password] against it. A wrong password is a 400 rather than a 401 so
     * clients don't mistake it for an expired session.
     */
    internal fun requirePassword(userID: UUID, password: String): User {
        val user = findUserByID(userID) ?: Error.notFound("user")
        if (!user.hasPassword) Error.text("This account has no password. Confirm with Apple or Google instead.")
        val ok = BCrypt.verifyer().verify(password.toCharArray(), user.password).verified
        if (!ok) Error.text("current password is incorrect")
        return user
    }

    /**
     * Confirm it's [userID]'s owner before a change to the account: by [proof], a fresh identity
     * token from an Apple or Google account connected to it, or else by [currentPassword].
     */
    internal fun requireOwner(userID: UUID, currentPassword: String?, proof: IdentityProof?): User =
        if (proof != null) SocialAuth.confirm(userID, proof) else requirePassword(userID, currentPassword ?: "")

    /** Strength rules shared by registration, password changes and resets. */
    internal fun passwordErrors(password: String): List<String> = buildList {
        if (password.length < 8) add("password must be at least 8 characters")
        if (password.length > 128) add("password must be at most 128 characters")
        if (password.none(Char::isLetter)) add("password must contain a letter")
        if (password.none(Char::isDigit)) add("password must contain a digit")
    }

    /**
     * Trade a [refreshToken] for a new pair of tokens.
     *
     * The reply can be lost on its way to a phone (no signal, or the app suspended mid-request),
     * which would leave the client holding only a spent token, signed out for nothing. So the traded
     * token isn't deleted here but once the client uses its replacement, which shows the
     * replacement arrived. Until then it can be traded again, for a pair that takes the lost one's
     * place.
     */
    fun refresh(refreshToken: String): TokenResponse = transaction {
        val active = findActiveTokens(refreshToken) ?: Error.unauthorized("invalid refresh token")
        val user = findUserByID(active.userID) ?: Error.unauthorized("invalid refresh token")

        // The client has this token, so it no longer needs the one it replaced.
        active.replaces?.let(::deleteToken)
        // And a replacement already issued for this one never reached the client.
        deleteTokensReplacing(refreshToken)
        issueTokens(user, replaces = refreshToken)
    }

    /**
     * Log out a [refreshToken], along with the token it replaced and any issued to replace it, which
     * [refresh] may have left usable.
     */
    fun logout(refreshToken: String): Unit = transaction {
        findActiveTokens(refreshToken)?.replaces?.let(::deleteToken)
        deleteTokensReplacing(refreshToken)
        deleteToken(refreshToken)
    }

    /**
     * The token for [userID]'s billboard link, created on first use. It's the same every time, so
     * copying the link again doesn't sign out a display already using it; it lasts until the
     * password changes.
     */
    fun displayToken(userID: UUID): String = transaction {
        findDisplayToken(userID) ?: generateOpaqueToken().also { setDisplayToken(userID, it) }
    }

    /**
     * Trade a billboard link's [displayToken] for read-only access. Unlike a refresh token it isn't
     * used up, so a display can reload its link for as long as the link stands.
     */
    fun displayAccess(displayToken: String): DisplayAccessResponse {
        val user = findUserByDisplayToken(displayToken) ?: Error.unauthorized("invalid display token")
        return DisplayAccessResponse(
            accessToken = JwtConfig.issueDisplayToken(user.id, user.username),
            accessTokenExpiresAt = System.currentTimeMillis() + JwtConfig.DISPLAY_TOKEN_TTL_MS,
        )
    }

    /** Issue tokens for a [user], in exchange for the refresh token [replaces] if there was one. */
    internal fun issueTokens(user: User, replaces: String? = null): TokenResponse {
        val access = JwtConfig.issueAccessToken(user.id, user.username)
        val refreshValue = generateOpaqueToken()
        val refresh = createToken(refreshValue, user.id, replaces = replaces)

        return TokenResponse(
            accessToken = access,
            refreshToken = refresh.token,
            accessTokenExpiresAt = System.currentTimeMillis() + JwtConfig.ACCESS_TOKEN_TTL_MS,
            refreshTokenExpiresAt = refresh.expiresAt,
        )
    }

    /** Generate a token. */
    private fun generateOpaqueToken(): String {
        val bytes = ByteArray(48)
        random.nextBytes(bytes)
        return HexFormat.of().formatHex(bytes)
    }
}
