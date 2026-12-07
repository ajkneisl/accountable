package auth

import api.Error
import api.MultiError
import api.verify.verify
import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import java.net.URI
import java.security.interfaces.RSAPublicKey
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.slf4j.LoggerFactory
import user.User
import user.Users
import user.createUser
import user.findUserByEmail
import user.findUserByID

/** A way to sign in other than a password. */
@Serializable
enum class SignInProvider(val label: String) {
    APPLE("Apple"),
    GOOGLE("Google"),
}

/** One Apple or Google account that signs in to a Beacc account. An account has at most one of each. */
object UserIdentities : Table("user_identities") {
    val id = uuid("id").clientDefault { UUID.randomUUID() }
    val userID = uuid("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val provider = enumerationByName("provider", 16, SignInProvider::class)

    /** The provider's lasting ID for the person: its identity token's `sub`. */
    val subject = varchar("subject", 255)

    /** The address the provider gave when it was connected, to show in Settings. */
    val email = varchar("email", 320).nullable()

    /** Apple's refresh token, kept only to revoke when the account or the connection goes. */
    val appleRefreshToken = varchar("apple_refresh_token", 1024).nullable()

    val createdAt = long("created_at").clientDefault { System.currentTimeMillis() }

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(provider, subject)
        uniqueIndex(userID, provider)
    }
}

/** What an account made with Apple or Google stores as its password: none, so none can match. */
const val NO_PASSWORD = ""

/** Whether the account has a password, rather than only Apple or Google to sign in with. */
val User.hasPassword: Boolean
    get() = password != NO_PASSWORD

/** What a provider's identity token says, once checked. [email] is null unless it's verified. */
data class VerifiedIdentity(val subject: String, val email: String?)

/** Checks identity tokens. [SocialAuth.verifier] is swapped for a fake in tests. */
fun interface IdentityVerifier {
    /** Check that [provider] issued [idToken] to this app, recently; throws [Error] if not. */
    fun verify(provider: SignInProvider, idToken: String): VerifiedIdentity
}

/**
 * Checks an identity token's signature against its provider's published keys, and its issuer, its
 * expiry and that it was issued to this app. The app's client IDs come from `APPLE_CLIENT_IDS`
 * (the bundle ID by default) and `GOOGLE_CLIENT_IDS` (none by default, which turns Google off),
 * each comma-separated.
 */
object ProviderTokenVerifier : IdentityVerifier {
    private val log = LoggerFactory.getLogger(ProviderTokenVerifier::class.java)

    private class Issuer(val names: Array<String>, val keys: JwkProvider, val audiences: Array<String>)

    private fun clientIDs(name: String): List<String> =
        System.getenv(name)?.split(",")?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()

    /** Fetched when first needed, then cached; a key Apple or Google rotates in is fetched then. */
    private fun keys(url: String): JwkProvider =
        JwkProviderBuilder(URI(url).toURL())
            .cached(10, 24, TimeUnit.HOURS)
            .rateLimited(10, 1, TimeUnit.MINUTES)
            .build()

    private val issuers by lazy {
        mapOf(
            SignInProvider.APPLE to
                Issuer(
                    arrayOf("https://appleid.apple.com"),
                    keys("https://appleid.apple.com/auth/keys"),
                    clientIDs("APPLE_CLIENT_IDS").ifEmpty { listOf(APPLE_BUNDLE_ID) }.toTypedArray(),
                ),
            SignInProvider.GOOGLE to
                Issuer(
                    arrayOf("https://accounts.google.com", "accounts.google.com"),
                    keys("https://www.googleapis.com/oauth2/v3/certs"),
                    clientIDs("GOOGLE_CLIENT_IDS").toTypedArray(),
                ),
        )
    }

    override fun verify(provider: SignInProvider, idToken: String): VerifiedIdentity {
        val issuer = issuers.getValue(provider)
        if (issuer.audiences.isEmpty()) Error.text("Signing in with ${provider.label} isn't set up yet.")
        val token =
            try {
                val keyID = JWT.decode(idToken).keyId ?: throw JWTVerificationException("no key ID")
                val key = issuer.keys.get(keyID).publicKey as RSAPublicKey
                JWT.require(Algorithm.RSA256(key, null))
                    .withIssuer(*issuer.names)
                    .withAnyOfAudience(*issuer.audiences)
                    .acceptLeeway(60)
                    .build()
                    .verify(idToken)
            } catch (e: Exception) {
                log.info("rejected a {} identity token: {}", provider, e.message)
                Error.unauthorized("Couldn't sign in with ${provider.label}. Try again.")
            }
        val subject = token.subject ?: Error.unauthorized("Couldn't sign in with ${provider.label}. Try again.")
        // Google can name an address it hasn't verified. Apple's are always verified, or relays to one.
        val verified =
            token.getClaim("email_verified").let { it.asBoolean() ?: it.asString()?.toBooleanStrictOrNull() }
                ?: (provider == SignInProvider.APPLE)
        val email = token.getClaim("email").asString()?.trim()?.takeIf { verified && it.isNotEmpty() }
        return VerifiedIdentity(subject, email)
    }
}

/** The app's bundle ID: Sign in with Apple's client ID in the app. */
internal const val APPLE_BUNDLE_ID = "app.umn.acc"

/**
 * The answer to signing in with Apple or Google: [tokens] if it signed in, or [needsUsername] if no
 * account has that Apple or Google account yet, so one can be made with a username of their choice
 * and the provider's [email].
 */
@Serializable
data class SocialSignInResponse(
    val tokens: TokenResponse? = null,
    val needsUsername: Boolean = false,
    val email: String? = null,
)

/** An Apple or Google account that signs in to the user's account, for Settings. */
@Serializable data class SignInMethod(val provider: SignInProvider, val email: String? = null)

/** A fresh identity token from a connected provider, in place of a password, to confirm it's them. */
@Serializable data class IdentityProof(val provider: SignInProvider, val idToken: String)

/** Signing in with Apple or Google, and connecting them to an account from Settings. */
object SocialAuth {
    private val log = LoggerFactory.getLogger(SocialAuth::class.java)

    /** Swapped for a fake in tests. */
    var verifier: IdentityVerifier = ProviderTokenVerifier

    /**
     * Sign in with [provider]'s [idToken]. An account that has it signs in. Otherwise, without a
     * [username] the answer asks for one; with one, an account is made with it and the provider's
     * email. An account already using that email isn't joined to it, since Beacc never checked that
     * its owner has that inbox: they sign in with their password and connect the provider instead.
     * [authorizationCode] is Apple's, for a token to revoke later.
     */
    suspend fun signIn(
        provider: SignInProvider,
        idToken: String,
        authorizationCode: String?,
        username: String?,
        timezone: String,
    ): SocialSignInResponse {
        val identity = verifier.verify(provider, idToken)
        ownerOf(provider, identity.subject)?.let { owner ->
            val user = findUserByID(owner) ?: Error.unauthorized("invalid credentials")
            return SocialSignInResponse(tokens = Auth.issueTokens(user))
        }

        val email =
            identity.email
                ?: Error.text("${provider.label} didn't share a verified email address, which Beacc needs.")
        if (findUserByEmail(email) != null)
            Error.text(
                "An account already uses $email. Sign in with your username and password, then " +
                    "connect ${provider.label} in Settings."
            )
        if (username == null) return SocialSignInResponse(needsUsername = true, email = email)

        val errors = User(UUID.randomUUID(), username.trim(), NO_PASSWORD, email, 0).verify()
        if (errors.isNotEmpty()) MultiError.texts(errors)
        val tz = timezone.takeIf { runCatching { ZoneId.of(it) }.isSuccess } ?: "UTC"
        val appleToken = appleRefreshToken(provider, authorizationCode)
        val user = transaction {
            createUser(username.trim(), email, NO_PASSWORD, tz).also {
                addIdentity(it.id, provider, identity, appleToken)
            }
        }
        return SocialSignInResponse(tokens = Auth.issueTokens(user))
    }

    /** Connect [provider]'s account, as [idToken] names it, to [userID], to sign in with from now on. */
    suspend fun connect(userID: UUID, provider: SignInProvider, idToken: String, authorizationCode: String?) {
        val identity = verifier.verify(provider, idToken)
        when (ownerOf(provider, identity.subject)) {
            userID -> return
            null -> Unit
            else -> Error.text("That ${provider.label} account already signs in to another Beacc account.")
        }
        if (methodsOf(userID).any { it.provider == provider })
            Error.text("Disconnect your current ${provider.label} account first.")
        val appleToken = appleRefreshToken(provider, authorizationCode)
        transaction { addIdentity(userID, provider, identity, appleToken) }
    }

    /** Stop [provider] signing in to [userID], unless it's their only way in. */
    fun disconnect(userID: UUID, provider: SignInProvider) {
        val user = findUserByID(userID) ?: Error.notFound("user")
        val methods = methodsOf(userID)
        if (methods.none { it.provider == provider }) return
        if (!user.hasPassword && methods.size == 1)
            Error.text("Set a password first, so you can still sign in without ${provider.label}.")
        val appleToken = transaction {
            val token =
                UserIdentities.selectAll()
                    .where { (UserIdentities.userID eq userID) and (UserIdentities.provider eq provider) }
                    .firstOrNull()
                    ?.get(UserIdentities.appleRefreshToken)
            UserIdentities.deleteWhere {
                it.run { (UserIdentities.userID eq userID) and (UserIdentities.provider eq provider) }
            }
            token
        }
        appleToken?.let(AppleTokens::revoke)
    }

    /** The Apple and Google accounts that sign in to [userID]. */
    fun methodsOf(userID: UUID): List<SignInMethod> = transaction {
        UserIdentities.selectAll()
            .where { UserIdentities.userID eq userID }
            .orderBy(UserIdentities.createdAt)
            .map { SignInMethod(it[UserIdentities.provider], it[UserIdentities.email]) }
    }

    /** Apple's refresh tokens for [userID], to revoke once the account is deleted. */
    fun appleTokensOf(userID: UUID): List<String> = transaction {
        UserIdentities.selectAll()
            .where { UserIdentities.userID eq userID }
            .mapNotNull { it[UserIdentities.appleRefreshToken] }
    }

    /** Check that [proof] is from an Apple or Google account connected to [userID]. */
    fun confirm(userID: UUID, proof: IdentityProof): User {
        val identity = verifier.verify(proof.provider, proof.idToken)
        if (ownerOf(proof.provider, identity.subject) != userID)
            Error.text("That ${proof.provider.label} account isn't connected to this one.")
        return findUserByID(userID) ?: Error.notFound("user")
    }

    private fun ownerOf(provider: SignInProvider, subject: String): UUID? = transaction {
        UserIdentities.selectAll()
            .where { (UserIdentities.provider eq provider) and (UserIdentities.subject eq subject) }
            .firstOrNull()
            ?.get(UserIdentities.userID)
    }

    private fun addIdentity(
        userID: UUID,
        provider: SignInProvider,
        identity: VerifiedIdentity,
        appleToken: String?,
    ) {
        UserIdentities.insert {
            it[UserIdentities.userID] = userID
            it[UserIdentities.provider] = provider
            it[UserIdentities.subject] = identity.subject
            it[UserIdentities.email] = identity.email
            it[UserIdentities.appleRefreshToken] = appleToken
        }
    }

    /** Trade Apple's authorization code for a refresh token; null for Google, or if it can't. */
    private suspend fun appleRefreshToken(provider: SignInProvider, code: String?): String? {
        if (provider != SignInProvider.APPLE || code.isNullOrBlank()) return null
        return withContext(Dispatchers.IO) {
            runCatching { AppleTokens.refreshTokenFor(code) }
                .onFailure { log.warn("couldn't trade an Apple authorization code", it) }
                .getOrNull()
        }
    }
}
