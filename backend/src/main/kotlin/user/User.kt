package user

import api.Error
import api.MappedTable
import api.toEntity
import api.verify.VerificationScope
import api.verify.Verifiable
import api.verify.Verifier
import features.feed.tidyText
import features.habits.HabitColor
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNotNull
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.SqlExpressionBuilder.less
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.lowerCase
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update

/** Table that contains [User]. */
object Users : Table("users") {
    /** [User.id] */
    val id = uuid("id").clientDefault { UUID.randomUUID() }

    /** [User.username] */
    val username = varchar("username", 64).uniqueIndex()

    /** [User.password] */
    val password = varchar("password", 255)

    /** [User.email] */
    val email = varchar("email", 320)

    /** [User.createdAt] */
    val createdAt = long("created_at").clientDefault { System.currentTimeMillis() }

    /** [User.timezone] */
    val timezone = varchar("timezone", 64).default("UTC")

    /** [User.color] */
    val color = enumerationByName("color", 16, HabitColor::class).nullable()

    /** [User.feedDetails] */
    val feedDetails = bool("feed_details").default(true)

    /**
     * The token in the user's billboard link, or null until they copy one. It only ever trades for
     * read-only access, see [auth.Auth.displayAccess].
     */
    val displayToken = varchar("display_token", 128).nullable().uniqueIndex()

    /** [User.avatarVersion] */
    val avatarVersion = long("avatar_version").nullable()

    /** [User.isAdmin] */
    val isAdmin = bool("is_admin").default(false)

    /** [User.totpSecret] */
    val totpSecret = varchar("totp_secret", 64).nullable()

    /** [User.totpEnabledAt] */
    val totpEnabledAt = long("totp_enabled_at").nullable()

    /** [User.totpLastStep] */
    val totpLastStep = long("totp_last_step").nullable()

    /** [User.lastActiveAt] */
    val lastActiveAt = long("last_active_at").nullable()

    /** [User.bio] */
    val bio = varchar("bio", MAX_BIO).nullable()

    /** [User.profileGoals] */
    val profileGoals = bool("profile_goals").default(true)

    override val primaryKey = PrimaryKey(id)
}

/** Longest bio a user may set, in characters. */
const val MAX_BIO = 160

/**
 * A user.
 *
 * @param id The unique ID of the user.
 * @param username The unique username of the user.
 * @param password The user's password
 * @param email The user's unique email.
 * @param createdAt The ms epoch when the account was created.
 * @param timezone The user's IANA timezone id, used to bucket their data by local day.
 * @param color The color they picked to stand for them in competitions, or null for [defaultColor].
 * @param feedDetails Whether others see the specifics on their feed cards, or only totals.
 * @param avatarVersion When their profile picture was last set, or null if they have none. Part of
 *   the picture's URL, so a new one is never served from an old cache.
 * @param isAdmin Whether they can moderate on the website. Only granted by hand in the database.
 * @param totpSecret Their authenticator app's secret (Base32), set up or still being set up.
 * @param totpEnabledAt When they confirmed [totpSecret] with a code; null until then. Sessions
 *   verified before it don't count.
 * @param totpLastStep The time step of the last code they used, so no code works twice.
 * @param lastActiveAt When they last used the app or website, to within [Activity]'s interval;
 *   null if not since this was first tracked.
 * @param bio What they wrote about themselves for their profile, or null if they haven't.
 * @param profileGoals Whether their personal goals show on their profile, to the people they share
 *   a competition with.
 */
@MappedTable(Users::class)
@Verifiable(UserVerifier::class)
data class User(
    val id: UUID,
    val username: String,
    val password: String,
    val email: String,
    val createdAt: Long,
    val timezone: String = "UTC",
    val color: HabitColor? = null,
    val feedDetails: Boolean = true,
    val avatarVersion: Long? = null,
    val isAdmin: Boolean = false,
    val totpSecret: String? = null,
    val totpEnabledAt: Long? = null,
    val totpLastStep: Long? = null,
    val lastActiveAt: Long? = null,
    val bio: String? = null,
    val profileGoals: Boolean = true,
)

/** Colors a user is given before picking one. Ink is left out: it reads as no color at all. */
private val DEFAULT_COLORS = HabitColor.entries.filter { it != HabitColor.INK }

/** The color [id] gets until they pick one: fixed per user, so it's the same in every competition. */
fun defaultColor(id: UUID): HabitColor = DEFAULT_COLORS[Math.floorMod(id.hashCode(), DEFAULT_COLORS.size)]

/** The color that stands for this user in competitions. */
val User.displayColor: HabitColor
    get() = color ?: defaultColor(id)

private val USERNAME_PATTERN = Regex("^[A-Za-z0-9_-]+$")

/** Verifies fields of [User] used during registration. */
class UserVerifier : Verifier<User>() {
    override suspend fun VerificationScope<User>.rules() {
        User::username {
            notBlank("username must not be blank")
            lengthIn(3..32, "username must be 3 to 32 characters")
            matches(
                USERNAME_PATTERN,
                "username may only contain letters, numbers, underscores, and hyphens",
            )
            errorIf("username is already taken") { findUserByUsername(it) != null }
        }
        User::email {
            notBlank("email must not be blank")
            errorIf("email is already taken") { findUserByEmail(it) != null }
        }
    }
}

/** Find a user by their [id]. */
fun findUserByID(id: UUID): User? = transaction {
    Users.selectAll().where { Users.id eq id }.limit(1).firstOrNull()?.toEntity<User>()
}

/** [timezone] if it's a zone id we can use, or else "UTC". */
fun timezoneOrUTC(timezone: String): String =
    timezone.takeIf { runCatching { ZoneId.of(it) }.isSuccess } ?: "UTC"

/** Per-process cache of resolved timezones, evicted by [updateTimezone] when a user's zone changes. */
private val zoneCache = ConcurrentHashMap<UUID, ZoneId>()

/**
 * Set [id]'s IANA [timezone] and evict its [zoneCache] entry so subsequent day-bucketing uses the
 * new zone. Returns false if [timezone] is not a valid zone id or the user does not exist.
 */
fun updateTimezone(id: UUID, timezone: String): Boolean {
    if (runCatching { ZoneId.of(timezone) }.isFailure) return false
    val updated = transaction { Users.update({ Users.id eq id }) { it[Users.timezone] = timezone } }
    if (updated > 0) zoneCache.remove(id)
    return updated > 0
}

/**
 * The [id]'s configured [ZoneId], falling back to UTC when unset or unparseable. Result is cached:
 * [zoneOf] is called repeatedly per request (once per metric window) and the underlying value is
 * immutable after registration.
 */
fun zoneOf(id: UUID): ZoneId =
    zoneCache.getOrPut(id) {
        findUserByID(id)?.timezone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC
    }

/** Set [id]'s [color]. Returns false if the user does not exist. */
fun updateColor(id: UUID, color: HabitColor): Boolean = transaction {
    Users.update({ Users.id eq id }) { it[Users.color] = color } > 0
}

/**
 * Record a new profile picture for [id] at [version], or with null, that it was removed. Returns
 * false if the user does not exist.
 */
fun setAvatarVersion(id: UUID, version: Long?): Boolean = transaction {
    Users.update({ Users.id eq id }) { it[avatarVersion] = version } > 0
}

/**
 * [bio] as it's stored: trimmed, with runs of blank lines kept to one, and null if nothing's left.
 * A 400 if it's longer than [MAX_BIO].
 */
fun normalizeBio(bio: String?): String? {
    val text = bio?.let(::tidyText)?.takeIf { it.isNotEmpty() } ?: return null
    if (text.length > MAX_BIO) Error.text("bio must be at most $MAX_BIO characters")
    return text
}

/** Set [id]'s [bio], or with null clear it. Returns false if the user does not exist. */
fun updateBio(id: UUID, bio: String?): Boolean = transaction {
    Users.update({ Users.id eq id }) { it[Users.bio] = bio } > 0
}

/** Set whether [id]'s personal goals show on their profile. False if the user does not exist. */
fun updateProfileGoals(id: UUID, enabled: Boolean): Boolean = transaction {
    Users.update({ Users.id eq id }) { it[Users.profileGoals] = enabled } > 0
}

/** Set whether others see [id]'s feed details. Returns false if the user does not exist. */
fun updateFeedDetails(id: UUID, enabled: Boolean): Boolean = transaction {
    Users.update({ Users.id eq id }) { it[Users.feedDetails] = enabled } > 0
}

/** Set [id]'s [username]. Returns false if the user does not exist. */
fun updateUsername(id: UUID, username: String): Boolean = transaction {
    Users.update({ Users.id eq id }) { it[Users.username] = username } > 0
}

/** Start setting up two-factor for [id] with a new [secret]; it's off until [enableTotp]. */
fun setTotpSecret(id: UUID, secret: String): Boolean = transaction {
    Users.update({ Users.id eq id }) {
        it[totpSecret] = secret
        it[totpEnabledAt] = null
        it[totpLastStep] = null
    } > 0
}

/** Turn on two-factor for [id] at [at], having used the code at [step]. False if it's already on. */
fun enableTotp(id: UUID, at: Long, step: Long): Boolean = transaction {
    Users.update({ (Users.id eq id) and Users.totpEnabledAt.isNull() and Users.totpSecret.isNotNull() }) {
        it[totpEnabledAt] = at
        it[totpLastStep] = step
    } > 0
}

/**
 * Record that [id] used the code at [step]. False if that code, or a later one, was already used,
 * so a code can't be replayed. One statement, so two requests can't both use the same code.
 */
fun useTotpStep(id: UUID, step: Long): Boolean = transaction {
    Users.update({
        (Users.id eq id) and (Users.totpLastStep.isNull() or (Users.totpLastStep less step))
    }) {
        it[totpLastStep] = step
    } > 0
}

/** The email of every admin, to tell about new reports. */
fun findAdminEmails(): List<String> = transaction {
    Users.select(Users.email).where { Users.isAdmin eq true }.map { it[Users.email] }
}

/** Set [id]'s [email]. Returns false if the user does not exist. */
fun updateEmail(id: UUID, email: String): Boolean = transaction {
    Users.update({ Users.id eq id }) { it[Users.email] = email } > 0
}

/** Set [id]'s bcrypt [passwordHash]. Returns false if the user does not exist. */
fun updatePassword(id: UUID, passwordHash: String): Boolean = transaction {
    Users.update({ Users.id eq id }) { it[Users.password] = passwordHash } > 0
}

/**
 * Delete [id] and everything it owns. Refresh tokens are removed explicitly since their foreign key
 * has no cascade; every other user-owned table cascades from [Users].
 */
fun deleteUser(id: UUID): Boolean = transaction {
    deleteAllTokensForUser(id)
    val deleted = Users.deleteWhere { sql -> sql.run { Users.id eq id } } > 0
    if (deleted) zoneCache.remove(id)
    deleted
}

/** The token in [id]'s billboard link, or null if they've never copied one. */
fun findDisplayToken(id: UUID): String? = transaction {
    Users.select(Users.displayToken).where { Users.id eq id }.firstOrNull()?.get(Users.displayToken)
}

/** Set (or with null, revoke) the token in [id]'s billboard link. */
fun setDisplayToken(id: UUID, token: String?): Boolean = transaction {
    Users.update({ Users.id eq id }) { it[Users.displayToken] = token } > 0
}

/** The user whose billboard link carries [token]. */
fun findUserByDisplayToken(token: String): User? = transaction {
    Users.selectAll().where { Users.displayToken eq token }.limit(1).firstOrNull()?.toEntity<User>()
}

/** Find a user by [username]. */
fun findUserByUsername(username: String): User? = transaction {
    Users.selectAll().where { Users.username eq username }.limit(1).firstOrNull()?.toEntity<User>()
}

/** Find a user by [email], whatever its capitals. */
fun findUserByEmail(email: String): User? = transaction {
    Users.selectAll().where { Users.email.lowerCase() eq email.lowercase() }.limit(1).firstOrNull()?.toEntity<User>()
}

/**
 * Create a [User]
 *
 * @param username The user's unique username.
 * @param email The user's email.
 * @param passwordHash The user's hashed password.
 * @param timezone The user's IANA timezone id (defaults to UTC).
 */
fun createUser(
    username: String,
    email: String,
    passwordHash: String,
    timezone: String = "UTC",
): User = transaction {
    val id = UUID.randomUUID()
    val createdAt = System.currentTimeMillis()
    Users.insert {
        it[Users.id] = id
        it[Users.username] = username
        it[Users.email] = email
        it[Users.password] = passwordHash
        it[Users.createdAt] = createdAt
        it[Users.timezone] = timezone
    }
    User(id, username, passwordHash, email, createdAt, timezone)
}
