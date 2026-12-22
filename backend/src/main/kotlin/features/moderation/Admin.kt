package features.moderation

import api.Cache
import api.Error
import api.suspendTransaction
import auth.Auth
import features.competition.competitionsFor
import features.feed.FeedComments
import features.feed.FeedPosts
import features.feed.removeStatus
import features.feed.setWorkoutCaption
import features.feed.setWorkoutPostPhoto
import features.feed.statusExists
import features.feed.workoutCaptions
import features.feed.findComment
import features.feed.removeComment
import integrations.AppleFitnessWorkouts
import integrations.removeWorkoutPhoto
import integrations.workoutPhotoExists
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import org.slf4j.LoggerFactory
import user.ImageKind
import user.Images
import user.Users
import user.findUserByID
import user.findUserByUsername
import user.invalidateViewsOf
import user.setAvatarVersion
import user.updateBio
import user.updateUsername

/** A person as the admin pages show them, as they are now. */
@Serializable
data class AdminUser(
    val userID: String,
    val username: String,
    val avatarVersion: Long? = null,
    val bio: String? = null,
)

/**
 * A report as moderators see it.
 *
 * @param reported The reported person as they are now.
 * @param reportedUsername Their username when they were reported.
 * @param reportedAvatarVersion The reported picture's version; null for other reports.
 * @param reportedBio The reported bio's text; null for other reports.
 * @param reportedComment The reported comment's text, empty if it was only photos; null for other reports. A reported picture
 *   or workout photo is at `GET /admin/reports/{id}/picture`.
 * @param reportedPostText The reported caption, or update's text, empty if it was only photos; null for other
 *   reports.
 * @param reportedPhotoCount How many photos the reported update or comment had; each one's copy is at
 *   `GET /admin/reports/{id}/picture?index={n}`.
 * @param changedSince Whether what was reported has since changed (a new picture, name or bio)
 *   or gone (a deleted comment or photo), so acting on it would hit something nobody reported.
 * @param resolvedBy The username of the moderator who resolved it, if they still have an account.
 */
@Serializable
data class AdminReport(
    val id: String,
    val reason: ReportReason,
    val createdAt: Long,
    val reported: AdminUser,
    val reporter: AdminUser,
    val reportedUsername: String,
    val reportedAvatarVersion: Long? = null,
    val reportedBio: String? = null,
    val reportedComment: String? = null,
    val reportedPostText: String? = null,
    val reportedPhotoCount: Int = 0,
    val details: String? = null,
    val changedSince: Boolean,
    val resolution: ReportResolution? = null,
    val resolvedAt: Long? = null,
    val resolvedBy: String? = null,
)

/** What a moderator can do about a report. */
enum class ReportAction {
    /** Close it; nothing was wrong. */
    DISMISS,

    /** Take down the reported profile picture. Only for [ReportReason.AVATAR]. */
    REMOVE_PICTURE,

    /** Replace the reported username with a generated one. Only for [ReportReason.USERNAME]. */
    RESET_USERNAME,

    /** Clear the reported bio. Only for [ReportReason.BIO]. */
    CLEAR_BIO,

    /** Delete the reported comment. Only for [ReportReason.COMMENT]. */
    DELETE_COMMENT,

    /** Take down the reported workout photo. Only for [ReportReason.WORKOUT_PHOTO]. */
    REMOVE_PHOTO,

    /** Delete the reported update, photos and all. Only for [ReportReason.POST]. */
    DELETE_POST,

    /** Clear the reported caption. Only for [ReportReason.CAPTION]. */
    REMOVE_CAPTION,
}

/** Request body for [POST /admin/reports/{id}/resolve]. */
@Serializable data class ResolveReportRequest(val action: ReportAction)

/** Most resolved reports [listReports] returns; open ones are always all listed. */
private const val RESOLVED_LIMIT = 100

private val log = LoggerFactory.getLogger("features.moderation.Admin")

/**
 * Open reports oldest first, so the queue is worked in order, or with [resolved] the most recently
 * resolved [RESOLVED_LIMIT].
 */
suspend fun listReports(resolved: Boolean): List<AdminReport> = suspendTransaction {
    val rows =
        UserReports.selectAll()
            .where {
                if (resolved) UserReports.resolution.isNotNull() else UserReports.resolution.isNull()
            }
            .let {
                if (resolved) {
                    it.orderBy(UserReports.resolvedAt, SortOrder.DESC).limit(RESOLVED_LIMIT)
                } else {
                    it.orderBy(UserReports.createdAt, SortOrder.ASC)
                }
            }
            .toList()

    val ids =
        rows
            .flatMap {
                listOfNotNull(
                    it[UserReports.reporterID],
                    it[UserReports.reportedID],
                    it[UserReports.resolvedBy],
                )
            }
            .toSet()
    val people =
        if (ids.isEmpty()) emptyMap()
        else
            Users.select(Users.id, Users.username, Users.avatarVersion, Users.bio)
                .where { Users.id inList ids }
                .associate {
                    it[Users.id] to
                        AdminUser(
                            it[Users.id].toString(),
                            it[Users.username],
                            it[Users.avatarVersion],
                            it[Users.bio],
                        )
                }

    // Reports cascade away with either person, so both are always found; resolvers may not be.
    fun person(id: UUID) = people[id] ?: AdminUser(id.toString(), "(deleted)")

    val commentIDs = rows.mapNotNull { it[UserReports.commentID] }
    val liveComments =
        if (commentIDs.isEmpty()) emptySet()
        else
            FeedComments.select(FeedComments.id)
                .where { FeedComments.id inList commentIDs }
                .map { it[FeedComments.id] }
                .toSet()
    val photoIDs = rows.mapNotNull { it[UserReports.photoID] }
    val livePhotos =
        if (photoIDs.isEmpty()) emptySet()
        else
            AppleFitnessWorkouts.select(AppleFitnessWorkouts.photoID)
                .where { AppleFitnessWorkouts.photoID inList photoIDs }
                .mapNotNull { it[AppleFitnessWorkouts.photoID] }
                .toSet()
    val postIDs = rows.mapNotNull { it[UserReports.postID] }
    val livePosts =
        if (postIDs.isEmpty()) emptySet()
        else
            FeedPosts.select(FeedPosts.id)
                .where { FeedPosts.id inList postIDs }
                .map { it[FeedPosts.id] }
                .toSet()
    val liveCaptions =
        workoutCaptions(
            rows
                .filter { it[UserReports.reason] == ReportReason.CAPTION }
                .mapNotNull { it[UserReports.postID] }
        )

    rows.map { row ->
        val reported = person(row[UserReports.reportedID])
        AdminReport(
            id = row[UserReports.id].toString(),
            reason = row[UserReports.reason],
            createdAt = row[UserReports.createdAt],
            reported = reported,
            reporter = person(row[UserReports.reporterID]),
            reportedUsername = row[UserReports.username],
            reportedAvatarVersion = row[UserReports.avatarVersion],
            reportedBio = row[UserReports.bio],
            reportedComment = row[UserReports.comment],
            reportedPostText = row[UserReports.postText],
            reportedPhotoCount = row[UserReports.postPhotos] ?: 0,
            details = row[UserReports.details],
            changedSince =
                changedSince(
                    row,
                    reported.username,
                    reported.avatarVersion,
                    reported.bio,
                    row[UserReports.commentID] in liveComments,
                    row[UserReports.photoID] in livePhotos,
                    row[UserReports.postID] in livePosts,
                    row[UserReports.postID]?.let { liveCaptions[it] },
                ),
            resolution = row[UserReports.resolution],
            resolvedAt = row[UserReports.resolvedAt],
            resolvedBy = row[UserReports.resolvedBy]?.let { people[it]?.username },
        )
    }
}

/**
 * Whether the reported person's name, picture, bio or [caption] is no longer the one in [row], or the reported
 * comment, photo or update is gone.
 */
private fun changedSince(
    row: ResultRow,
    username: String,
    avatarVersion: Long?,
    bio: String?,
    commentExists: Boolean,
    photoExists: Boolean,
    postExists: Boolean,
    caption: String?,
): Boolean =
    when (row[UserReports.reason]) {
        ReportReason.AVATAR -> avatarVersion != row[UserReports.avatarVersion]
        ReportReason.USERNAME -> username != row[UserReports.username]
        ReportReason.BIO -> bio != row[UserReports.bio]
        ReportReason.COMMENT -> !commentExists
        ReportReason.WORKOUT_PHOTO -> !photoExists
        ReportReason.POST -> !postExists
        ReportReason.CAPTION -> caption != row[UserReports.postText]
    }

/**
 * Do [action] about [reportID] on behalf of [adminID], and close it along with every other open
 * report about the same picture, name or bio, since those were answered too.
 *
 * Taking something down only works while it's still what was reported: if they've since changed
 * it, the new one wasn't reported, so it's left alone.
 */
suspend fun resolveReport(reportID: UUID, adminID: UUID, action: ReportAction) {
    val report =
        suspendTransaction {
            UserReports.selectAll().where { UserReports.id eq reportID }.limit(1).firstOrNull()
        } ?: Error.notFound("report")
    if (report[UserReports.resolution] != null) Error.text("this report was already resolved")

    val reportedID = report[UserReports.reportedID]
    val reason = report[UserReports.reason]
    val reported = findUserByID(reportedID) ?: Error.notFound("user")
    val stale =
        changedSince(
            report,
            reported.username,
            reported.avatarVersion,
            reported.bio,
            report[UserReports.commentID]?.let { findComment(it) } != null,
            report[UserReports.photoID]?.let { workoutPhotoExists(it) } == true,
            report[UserReports.postID]?.let { statusExists(it) } == true,
            report[UserReports.postID]?.let { suspendTransaction { workoutCaptions(listOf(it))[it] } },
        )

    val resolution =
        when (action) {
            ReportAction.DISMISS -> ReportResolution.DISMISSED
            ReportAction.REMOVE_PICTURE -> {
                if (reason != ReportReason.AVATAR) Error.text("only a picture report can remove a picture")
                if (stale) Error.text("they've changed their picture since it was reported")
                setAvatarVersion(reportedID, null)
                withContext(Dispatchers.IO) { Images.storage.delete(ImageKind.AVATAR, reportedID) }
                invalidateViewsOf(reportedID)
                ReportResolution.PICTURE_REMOVED
            }
            ReportAction.RESET_USERNAME -> {
                if (reason != ReportReason.USERNAME) Error.text("only a username report can reset a name")
                if (stale) Error.text("they've changed their username since it was reported")
                updateUsername(reportedID, generatedUsername(reportedID))
                invalidateViewsOf(reportedID)
                ReportResolution.USERNAME_RESET
            }
            ReportAction.CLEAR_BIO -> {
                if (reason != ReportReason.BIO) Error.text("only a bio report can clear a bio")
                if (stale) Error.text("they've changed their bio since it was reported")
                updateBio(reportedID, null)
                ReportResolution.BIO_CLEARED
            }
            ReportAction.DELETE_COMMENT -> {
                if (reason != ReportReason.COMMENT) Error.text("only a comment report can delete a comment")
                if (stale) Error.text("that comment has already been deleted")
                removeComment(report[UserReports.commentID]!!)
                ReportResolution.COMMENT_DELETED
            }
            ReportAction.REMOVE_PHOTO -> {
                if (reason != ReportReason.WORKOUT_PHOTO) Error.text("only a photo report can remove a photo")
                if (stale) Error.text("that photo has already been removed")
                removeWorkoutPhoto(report[UserReports.photoID]!!)?.let {
                    setWorkoutPostPhoto(it.userID, it.workoutID, null)
                    Cache.invalidateUser(it.userID)
                }
                ReportResolution.PHOTO_REMOVED
            }
            ReportAction.DELETE_POST -> {
                if (reason != ReportReason.POST) Error.text("only an update report can delete an update")
                if (stale || !removeStatus(report[UserReports.postID]!!)) {
                    Error.text("that update has already been deleted")
                }
                ReportResolution.POST_DELETED
            }
            ReportAction.REMOVE_CAPTION -> {
                if (reason != ReportReason.CAPTION) Error.text("only a caption report can remove a caption")
                if (stale || !setWorkoutCaption(report[UserReports.postID]!!, null)) {
                    Error.text("they've changed their caption since it was reported")
                }
                Cache.invalidateUser(reportedID)
                ReportResolution.CAPTION_REMOVED
            }
        }

    val now = System.currentTimeMillis()
    val closed = suspendTransaction {
        UserReports.update({
            (UserReports.reportedID eq reportedID) and
                (UserReports.reason eq reason) and
                UserReports.resolution.isNull() and
                when (reason) {
                    ReportReason.AVATAR -> UserReports.avatarVersion eq report[UserReports.avatarVersion]
                    ReportReason.USERNAME -> UserReports.username eq report[UserReports.username]
                    ReportReason.BIO -> UserReports.bio eq report[UserReports.bio]
                    ReportReason.COMMENT -> UserReports.commentID eq report[UserReports.commentID]
                    ReportReason.WORKOUT_PHOTO -> UserReports.photoID eq report[UserReports.photoID]
                    ReportReason.POST -> UserReports.postID eq report[UserReports.postID]
                    ReportReason.CAPTION ->
                        (UserReports.postID eq report[UserReports.postID]) and
                            (UserReports.postText eq report[UserReports.postText])
                }
        }) {
            it[UserReports.resolution] = resolution
            it[resolvedAt] = now
            it[resolvedBy] = adminID
        }
    }
    log.info("Admin {} resolved report {} as {} ({} closed)", adminID, reportID, resolution, closed)
}

/** A free name for [userID] made from its ID, like `user_1a2b3c4d`. */
private fun generatedUsername(userID: UUID): String {
    val hex = userID.toString().replace("-", "")
    // Longer slices of the ID until one is free; 24 characters keeps it within the 32 allowed.
    for (length in 8..24 step 4) {
        val name = "user_${hex.take(length)}"
        val owner = findUserByUsername(name)
        if (owner == null || owner.id == userID) return name
    }
    Error.text("couldn't find a free username")
}

/**
 * The kept copy of the picture or photo reported in [reportID] (for an update or comment, its [index]th photo),
 * or null if none was kept.
 */
suspend fun reportedPicture(reportID: UUID, index: Int = 0): ByteArray? =
    withContext(Dispatchers.IO) { Images.storage.get(ImageKind.REPORT, reportCopyID(reportID, index)) }

/**
 * Delete [userID]'s account and everything in it, on behalf of [adminID]. Their reports go with
 * them. Admins can't be deleted this way, so one moderator can't remove another.
 */
suspend fun deleteUserAsAdmin(userID: UUID, adminID: UUID) {
    val user = findUserByID(userID) ?: Error.notFound("user")
    if (user.isAdmin) Error.text("an admin can't be deleted here")

    // Read before deleting: afterwards they're in no competition, but every one they were in showed them.
    val competitions = competitionsFor(userID)
    Auth.purgeAccount(userID)
    competitions.forEach { Cache.invalidateCompetition(it.id) }
    log.info("Admin {} deleted user {} ({})", adminID, userID, user.username)
}
