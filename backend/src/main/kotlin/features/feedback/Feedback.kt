package features.feedback

import api.Error
import api.suspendTransaction
import email.Email
import email.Mail
import features.moderation.AdminUser
import java.util.UUID
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import org.slf4j.LoggerFactory
import user.User
import user.Users
import user.findAdminEmails
import user.findUserByID

/** What someone's feedback is about. */
enum class FeedbackKind {
    /** Something's broken. */
    BUG,

    /** Something they'd like. */
    IDEA,

    /** Anything else. */
    OTHER,
}

/** Longest feedback message, in characters. */
const val MAX_FEEDBACK = 2000

/** Most feedback one person can send in an hour, so it can't be used to flood the admins. */
private const val PER_HOUR = 5

private const val HOUR_MS = 60L * 60 * 1000

/** Most archived feedback [listFeedback] returns; open feedback is always all listed. */
private const val ARCHIVED_LIMIT = 100

/**
 * Feedback someone sent from the app, with the app version and platform it came from. It goes when
 * their account does.
 */
object Feedback : Table("feedback") {
    val id = uuid("id").clientDefault { UUID.randomUUID() }
    val userID = uuid("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val kind = enumerationByName("kind", 16, FeedbackKind::class)
    val message = varchar("message", MAX_FEEDBACK)

    /** The app's version and build, e.g. `1.5.0 (55)`; null from a client that doesn't say. */
    val appVersion = varchar("app_version", 32).nullable()

    /** `ios`, `android` or `web`; null from a client that doesn't say. */
    val platform = varchar("platform", 16).nullable()
    val createdAt = long("created_at")

    /** When an admin filed it away as dealt with, or null while it's open. */
    val archivedAt = long("archived_at").nullable()

    /** The admin who archived it; null if open, or if they've since deleted their account. */
    val archivedBy = uuid("archived_by").references(Users.id, onDelete = ReferenceOption.SET_NULL).nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        index("feedback_user", false, userID, createdAt)
    }
}

/** Request body for [POST /feedback]. */
@Serializable
data class SendFeedbackRequest(
    val kind: FeedbackKind,
    val message: String,
    val appVersion: String? = null,
    val platform: String? = null,
)

/** Feedback as admins see it. [from] is who sent it, as they are now. */
@Serializable
data class AdminFeedback(
    val id: String,
    val kind: FeedbackKind,
    val message: String,
    val appVersion: String? = null,
    val platform: String? = null,
    val createdAt: Long,
    val from: AdminUser,
    val archivedAt: Long? = null,
    /** The archiving admin's username, if they still have an account. */
    val archivedBy: String? = null,
)

private val log = LoggerFactory.getLogger("features.feedback.Feedback")

/**
 * Record [userID]'s feedback and tell the admins. A 400 if the message is empty or too long, and a
 * 429 past [PER_HOUR] in the last hour.
 */
suspend fun sendFeedback(userID: UUID, req: SendFeedbackRequest) {
    val message = req.message.replace("\r\n", "\n").trim()
    if (message.isEmpty()) Error.text("write something first")
    if (message.length > MAX_FEEDBACK) Error.text("feedback must be at most $MAX_FEEDBACK characters")
    val appVersion = req.appVersion?.trim()?.take(32)?.takeIf { it.isNotEmpty() }
    val platform = req.platform?.trim()?.lowercase()?.take(16)?.takeIf { it.isNotEmpty() }
    val user = findUserByID(userID) ?: Error.notFound("user")

    val now = System.currentTimeMillis()
    val id =
        suspendTransaction {
            val recent =
                Feedback.selectAll()
                    .where { (Feedback.userID eq userID) and (Feedback.createdAt greater now - HOUR_MS) }
                    .count()
            if (recent >= PER_HOUR) return@suspendTransaction null
            Feedback.insert {
                it[Feedback.userID] = userID
                it[Feedback.kind] = req.kind
                it[Feedback.message] = message
                it[Feedback.appVersion] = appVersion
                it[Feedback.platform] = platform
                it[Feedback.createdAt] = now
            }[Feedback.id]
        } ?: throw Error("You've sent a lot of feedback in the last hour. Try again later.", 429)

    notifyAdmins(id, user, req.kind, message, appVersion, platform)
}

/**
 * Email every admin, and `FEEDBACK_EMAIL` if it's set, about new feedback, with the sender's email
 * so they can be written back to. With neither, it's only logged.
 */
private fun notifyAdmins(
    id: UUID,
    user: User,
    kind: FeedbackKind,
    message: String,
    appVersion: String?,
    platform: String?,
) {
    val what =
        when (kind) {
            FeedbackKind.BUG -> "Bug report"
            FeedbackKind.IDEA -> "Idea"
            FeedbackKind.OTHER -> "Feedback"
        }
    val webUrl = (System.getenv("WEB_URL") ?: "https://beacc.app").trimEnd('/')
    val from = listOfNotNull(platform, appVersion).joinToString(" ")
    val text =
        buildList {
                add("$what from ${user.username} (${user.email})${if (from.isEmpty()) "" else ", on $from"}:")
                add("")
                add(message)
                add("")
                add("See all feedback: $webUrl/admin")
                add("Feedback: $id")
            }
            .joinToString("\n")

    val recipients =
        (findAdminEmails() + listOfNotNull(System.getenv("FEEDBACK_EMAIL")?.takeIf { it.isNotBlank() }))
            .map { it.trim() }
            .distinctBy { it.lowercase() }
    if (recipients.isEmpty()) {
        log.warn("There are no admins and FEEDBACK_EMAIL isn't set, so this feedback is only logged:\n{}", text)
        return
    }
    recipients.forEach { Mail.sendLater(Email(it, "$what from ${user.username}", text)) }
}

/** Open feedback newest first, or with [archived] the most recently archived [ARCHIVED_LIMIT]. */
suspend fun listFeedback(archived: Boolean): List<AdminFeedback> = suspendTransaction {
    val rows =
        Feedback.selectAll()
            .where { if (archived) Feedback.archivedAt.isNotNull() else Feedback.archivedAt.isNull() }
            .let {
                if (archived) it.orderBy(Feedback.archivedAt, SortOrder.DESC).limit(ARCHIVED_LIMIT)
                else it.orderBy(Feedback.createdAt, SortOrder.DESC)
            }
            .toList()

    val ids = rows.flatMap { listOfNotNull(it[Feedback.userID], it[Feedback.archivedBy]) }.toSet()
    val people =
        if (ids.isEmpty()) emptyMap()
        else
            Users.select(Users.id, Users.username, Users.avatarVersion)
                .where { Users.id inList ids }
                .associate {
                    it[Users.id] to AdminUser(it[Users.id].toString(), it[Users.username], it[Users.avatarVersion])
                }

    // Feedback cascades away with its sender, so they're always found.
    rows.map {
        AdminFeedback(
            id = it[Feedback.id].toString(),
            kind = it[Feedback.kind],
            message = it[Feedback.message],
            appVersion = it[Feedback.appVersion],
            platform = it[Feedback.platform],
            createdAt = it[Feedback.createdAt],
            from = people.getValue(it[Feedback.userID]),
            archivedAt = it[Feedback.archivedAt],
            archivedBy = it[Feedback.archivedBy]?.let { by -> people[by]?.username },
        )
    }
}

/** File [id] away as dealt with by [admin], or with [archived] false bring it back. A 404 if it's gone. */
suspend fun archiveFeedback(id: UUID, admin: UUID, archived: Boolean) {
    val updated = suspendTransaction {
        Feedback.update({ Feedback.id eq id }) {
            it[archivedAt] = if (archived) System.currentTimeMillis() else null
            it[archivedBy] = if (archived) admin else null
        }
    }
    if (updated == 0) Error.notFound("feedback")
}
