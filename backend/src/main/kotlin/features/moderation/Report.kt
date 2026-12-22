package features.moderation

import api.Error
import api.suspendTransaction
import email.Email
import email.Mail
import features.competition.shareACompetition
import features.feed.MAX_COMMENT
import features.feed.MAX_STATUS
import features.feed.StatusDetail
import features.feed.WorkoutDetail
import features.feed.requireVisible
import features.feed.requireVisibleComment
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.slf4j.LoggerFactory
import user.ImageKind
import user.Images
import user.User
import user.Users
import user.findAdminEmails
import user.findUserByID

/** What about a person is being reported. */
enum class ReportReason {
    /** Their profile picture. */
    AVATAR,

    /** Their username. */
    USERNAME,

    /** Their profile's bio. */
    BIO,

    /** A comment they wrote on an update. */
    COMMENT,

    /** The proof photo on one of their manual workouts. */
    WORKOUT_PHOTO,

    /** An update they wrote: its text and photos. */
    POST,

    /** The caption on one of their workouts. */
    CAPTION,
}

/** What a moderator did about a report. */
enum class ReportResolution {
    /** Nothing was wrong. */
    DISMISSED,

    /** The reported profile picture was taken down. */
    PICTURE_REMOVED,

    /** The reported username was replaced with a generated one. */
    USERNAME_RESET,

    /** The reported bio was cleared. */
    BIO_CLEARED,

    /** The reported comment was deleted. */
    COMMENT_DELETED,

    /** The reported workout photo was taken down. */
    PHOTO_REMOVED,

    /** The reported update was deleted. */
    POST_DELETED,

    /** The reported caption was cleared. */
    CAPTION_REMOVED,
}

/**
 * One person's report about another. It keeps what was reported as it was then — the username, for
 * a picture its version (with a copy of the picture under [ImageKind.REPORT]), for a bio or comment
 * its text, for a workout photo its ID (and a copy, as for a picture), and for an update or comment
 * its ID, text and a copy of each photo (see [reportCopyID]) — since any of them may well have changed or
 * gone by the time it's looked at.
 */
object UserReports : Table("user_reports") {
    val id = uuid("id").clientDefault { UUID.randomUUID() }
    val reporterID = uuid("reporter_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val reportedID = uuid("reported_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val reason = enumerationByName("reason", 16, ReportReason::class)

    /** The reported person's username when the report was made. */
    val username = varchar("username", 64)

    /** The reported picture's version, for an [ReportReason.AVATAR] report. */
    val avatarVersion = long("avatar_version").nullable()

    /** The reported bio's text, for a [ReportReason.BIO] report. */
    val bio = varchar("bio", user.MAX_BIO).nullable()

    /** The reported comment, for a [ReportReason.COMMENT] report; it may since have been deleted. */
    val commentID = uuid("comment_id").nullable()

    /** The reported comment's text, empty if it was only photos. */
    val comment = varchar("comment", MAX_COMMENT).nullable()

    /** The reported photo, for a [ReportReason.WORKOUT_PHOTO] report. */
    val photoID = uuid("photo_id").nullable()

    /**
     * The reported update, for a [ReportReason.POST] report, or the workout's card, for a
     * [ReportReason.CAPTION] one; it may since have been deleted.
     */
    val postID = uuid("post_id").nullable()

    /** The reported update's text, empty if it was only photos; or the reported caption. */
    val postText = varchar("post_text", MAX_STATUS).nullable()

    /** How many photos the reported update or comment had, each kept as a copy under [reportCopyID]. */
    val postPhotos = integer("post_photos").nullable()

    /** Anything the reporter added. */
    val details = varchar("details", MAX_DETAILS).nullable()
    val createdAt = long("created_at")

    /** What a moderator did about it, or null while it's open. */
    val resolution = enumerationByName("resolution", 16, ReportResolution::class).nullable()
    val resolvedAt = long("resolved_at").nullable()

    /** The moderator who resolved it; null if open, or if they've since deleted their account. */
    val resolvedBy =
        uuid("resolved_by").references(Users.id, onDelete = ReferenceOption.SET_NULL).nullable()

    override val primaryKey = PrimaryKey(id)
}

/** Longest note a reporter may add. */
const val MAX_DETAILS = 500

/** Request body for [POST /users/{id}/report]. */
@Serializable data class ReportUserRequest(val reason: ReportReason, val details: String? = null)

private val log = LoggerFactory.getLogger("features.moderation.Report")

/**
 * Report [reportedID]'s [reason] on behalf of [reporterID]. Only someone they share a competition
 * with can see them, so only they can report them; to anyone else they don't exist. Reporting the
 * same thing twice (the same picture, or the same name) is a no-op, so a report can't be used to
 * flood the moderators.
 */
suspend fun reportUser(
    reporterID: UUID,
    reportedID: UUID,
    reason: ReportReason,
    details: String?,
) {
    if (reporterID == reportedID) Error.text("you can't report yourself")
    val reported = findUserByID(reportedID) ?: Error.notFound("user")
    if (!shareACompetition(reporterID, reportedID)) Error.notFound("user")

    val note = tidyDetails(details)
    val snapshot =
        when (reason) {
            ReportReason.AVATAR ->
                Snapshot(avatarVersion = reported.avatarVersion ?: Error.text("they have no profile picture"))
            ReportReason.USERNAME -> Snapshot()
            ReportReason.BIO -> Snapshot(bio = reported.bio ?: Error.text("they have no bio"))
            ReportReason.COMMENT,
            ReportReason.WORKOUT_PHOTO,
            ReportReason.CAPTION,
            ReportReason.POST -> Error.text("report that from the update it's on")
        }
    fileReport(reporterID, reported, reason, snapshot, note)
}

/** What a report keeps of what was reported, beyond the username. */
private data class Snapshot(
    val avatarVersion: Long? = null,
    val bio: String? = null,
    val commentID: UUID? = null,
    val comment: String? = null,
    val photoID: UUID? = null,
    val postID: UUID? = null,
    val postText: String? = null,
    val photoIDs: List<UUID> = emptyList(),
)

/**
 * Where the copy of the [index]th picture kept with [reportID] is, under [ImageKind.REPORT]: the
 * first at the report's own ID, so a report with one picture keeps it where it always has.
 */
fun reportCopyID(reportID: UUID, index: Int): UUID =
    if (index == 0) reportID else UUID.nameUUIDFromBytes("$reportID/$index".toByteArray())

private fun tidyDetails(details: String?): String? {
    val note = details?.trim()?.takeIf { it.isNotEmpty() }
    if (note != null && note.length > MAX_DETAILS) {
        Error.text("details must be at most $MAX_DETAILS characters")
    }
    return note
}

/**
 * Report [commentID] on [postID] on behalf of [reporterID], who must be able to see it. Reporting
 * the same comment twice is a no-op.
 */
suspend fun reportComment(reporterID: UUID, postID: UUID, commentID: UUID, details: String?) {
    val comment = requireVisibleComment(reporterID, postID, commentID)
    if (comment.authorID == reporterID) Error.text("you can't report yourself")
    val author = findUserByID(comment.authorID) ?: Error.notFound("comment")
    fileReport(
        reporterID,
        author,
        ReportReason.COMMENT,
        Snapshot(commentID = commentID, comment = comment.text, photoIDs = comment.photoIDs),
        tidyDetails(details),
    )
}

/**
 * Report the proof photo on the workout card [postID] on behalf of [reporterID], who must be able
 * to see it. Reporting the same photo twice is a no-op.
 */
suspend fun reportWorkoutPhoto(reporterID: UUID, postID: UUID, details: String?) {
    val (actorID, detail) = requireVisible(reporterID, postID)
    if (actorID == reporterID) Error.text("you can't report yourself")
    val photoID =
        (detail as? WorkoutDetail)?.photoID?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: Error.text("that update has no photo")
    val actor = findUserByID(actorID) ?: Error.notFound("user")
    fileReport(reporterID, actor, ReportReason.WORKOUT_PHOTO, Snapshot(photoID = photoID), tidyDetails(details))
}

/**
 * Report the caption on the workout card [postID] on behalf of [reporterID], who must be able to
 * see it. Reporting the same caption twice is a no-op.
 */
suspend fun reportCaption(reporterID: UUID, postID: UUID, details: String?) {
    val (actorID, detail) = requireVisible(reporterID, postID)
    if (actorID == reporterID) Error.text("you can't report yourself")
    val caption = (detail as? WorkoutDetail)?.caption ?: Error.text("that update has no caption")
    val actor = findUserByID(actorID) ?: Error.notFound("user")
    fileReport(
        reporterID,
        actor,
        ReportReason.CAPTION,
        Snapshot(postID = postID, postText = caption),
        tidyDetails(details),
    )
}

/**
 * Report the written update [postID] on behalf of [reporterID], who must be able to see it.
 * Reporting the same update twice is a no-op.
 */
suspend fun reportStatus(reporterID: UUID, postID: UUID, details: String?) {
    val (actorID, detail) = requireVisible(reporterID, postID)
    if (actorID == reporterID) Error.text("you can't report yourself")
    val status = detail as? StatusDetail ?: Error.text("only a written update can be reported this way")
    val actor = findUserByID(actorID) ?: Error.notFound("user")
    fileReport(
        reporterID,
        actor,
        ReportReason.POST,
        Snapshot(
            postID = postID,
            postText = status.text,
            photoIDs = status.photoIDs.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() },
        ),
        tidyDetails(details),
    )
}

/** Record a report, unless [reporterID] already reported the same thing, and tell the moderators. */
private suspend fun fileReport(
    reporterID: UUID,
    reported: User,
    reason: ReportReason,
    snapshot: Snapshot,
    note: String?,
) {
    val reportID =
        suspendTransaction {
            val already =
                UserReports.selectAll()
                    .where {
                        (UserReports.reporterID eq reporterID) and
                            (UserReports.reportedID eq reported.id) and
                            (UserReports.reason eq reason) and
                            when (reason) {
                                ReportReason.AVATAR -> UserReports.avatarVersion eq snapshot.avatarVersion
                                ReportReason.USERNAME -> UserReports.username eq reported.username
                                ReportReason.BIO -> UserReports.bio eq snapshot.bio
                                ReportReason.COMMENT -> UserReports.commentID eq snapshot.commentID
                                ReportReason.WORKOUT_PHOTO -> UserReports.photoID eq snapshot.photoID
                                ReportReason.POST -> UserReports.postID eq snapshot.postID
                                ReportReason.CAPTION ->
                                    (UserReports.postID eq snapshot.postID) and
                                        (UserReports.postText eq snapshot.postText)
                            }
                    }
                    .limit(1)
                    .any()
            if (already) return@suspendTransaction null

            val id = UUID.randomUUID()
            UserReports.insert {
                it[UserReports.id] = id
                it[UserReports.reporterID] = reporterID
                it[UserReports.reportedID] = reported.id
                it[UserReports.reason] = reason
                it[UserReports.username] = reported.username
                it[UserReports.avatarVersion] = snapshot.avatarVersion
                it[UserReports.bio] = snapshot.bio
                it[UserReports.commentID] = snapshot.commentID
                it[UserReports.comment] = snapshot.comment
                it[UserReports.photoID] = snapshot.photoID
                it[UserReports.postID] = snapshot.postID
                it[UserReports.postText] = snapshot.postText
                it[UserReports.postPhotos] = (snapshot.postID ?: snapshot.commentID)?.let { snapshot.photoIDs.size }
                it[UserReports.details] = note
                it[createdAt] = System.currentTimeMillis()
            }
            id
        } ?: return

    when (reason) {
        ReportReason.AVATAR -> keepReportedPicture(reportID, ImageKind.AVATAR, reported.id)
        ReportReason.WORKOUT_PHOTO -> keepReportedPicture(reportID, ImageKind.WORKOUT, snapshot.photoID!!)
        ReportReason.COMMENT,
        ReportReason.POST ->
            snapshot.photoIDs.forEachIndexed { index, photoID ->
                keepReportedPicture(reportID, ImageKind.POST, photoID, index)
            }
        else -> {}
    }
    notifyModerators(reportID, reporterID, reported, reason, snapshot, note)
}

/**
 * A copy of the picture of [kind] at [id] as it is now, kept with [reportID] as its [index]th: it
 * may be replaced or deleted before anyone looks. Best-effort; the report stands without it.
 */
private suspend fun keepReportedPicture(reportID: UUID, kind: ImageKind, id: UUID, index: Int = 0) {
    withContext(Dispatchers.IO) {
        runCatching {
                Images.storage.get(kind, id)?.let {
                    Images.storage.put(ImageKind.REPORT, reportCopyID(reportID, index), it)
                }
            }
            .onFailure { log.error("Couldn't keep the picture reported in {}", reportID, it) }
    }
}

/** Email every admin, and `REPORTS_EMAIL` if it's set, about a new report. With neither, it's only logged. */
private fun notifyModerators(
    reportID: UUID,
    reporterID: UUID,
    reported: User,
    reason: ReportReason,
    snapshot: Snapshot,
    details: String?,
) {
    val what =
        when (reason) {
            ReportReason.AVATAR -> "profile picture"
            ReportReason.USERNAME -> "username"
            ReportReason.BIO -> "bio"
            ReportReason.COMMENT -> "comment"
            ReportReason.WORKOUT_PHOTO -> "workout photo"
            ReportReason.POST -> "update"
            ReportReason.CAPTION -> "workout caption"
        }
    val webUrl = (System.getenv("WEB_URL") ?: "https://beacc.app").trimEnd('/')
    val lines = buildList {
        add("${reported.username} (${reported.id}) was reported for their $what.")
        add("")
        add("Review it: $webUrl/admin")
        add("")
        add("Report: $reportID")
        add("Reported by: $reporterID")
        if (reason == ReportReason.AVATAR) {
            add("Picture: $webUrl/api/avatars/${reported.id}?v=${reported.avatarVersion}")
            add("A copy is kept at ${ImageKind.REPORT.folder}/$reportID.jpg.")
        }
        if (reason == ReportReason.BIO) {
            add("")
            add("Bio: ${snapshot.bio}")
        }
        if (reason == ReportReason.COMMENT) {
            add("")
            if (!snapshot.comment.isNullOrEmpty()) add("Comment: ${snapshot.comment}")
        }
        if (reason == ReportReason.CAPTION) {
            add("")
            add("Caption: ${snapshot.postText}")
        }
        if (reason == ReportReason.POST) {
            add("")
            if (!snapshot.postText.isNullOrEmpty()) add("Update: ${snapshot.postText}")
        }
        if (reason == ReportReason.POST || reason == ReportReason.COMMENT) {
            snapshot.photoIDs.forEach { add("Photo: $webUrl/api/images/posts/$it") }
            if (snapshot.photoIDs.isNotEmpty()) {
                add("Copies are kept in ${ImageKind.REPORT.folder}/, the first at $reportID.jpg.")
            }
        }
        if (reason == ReportReason.WORKOUT_PHOTO) {
            add("Photo: $webUrl/api/images/workouts/${snapshot.photoID}")
            add("A copy is kept at ${ImageKind.REPORT.folder}/$reportID.jpg.")
        }
        if (details != null) {
            add("")
            add("Details: $details")
        }
    }
    val text = lines.joinToString("\n")

    val recipients =
        (findAdminEmails() + listOfNotNull(System.getenv("REPORTS_EMAIL")?.takeIf { it.isNotBlank() }))
            .map { it.trim() }
            .distinctBy { it.lowercase() }
    if (recipients.isEmpty()) {
        log.warn("There are no admins and REPORTS_EMAIL isn't set, so this report is only logged:\n{}", text)
        return
    }
    recipients.forEach { Mail.sendLater(Email(it, "Report: ${reported.username}'s $what", text)) }
}
