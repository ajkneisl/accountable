package features.feed

import api.Error
import api.suspendTransaction
import features.competition.competitionsFor
import io.ktor.util.logging.KtorSimpleLogger
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import user.ImageKind
import user.Images
import user.photoJpeg
import user.zoneOf

private val log = KtorSimpleLogger("Status")

/** Longest written update, in characters. */
const val MAX_STATUS = 500

/** Most photos one update can carry. */
const val MAX_STATUS_PHOTOS = 4

/**
 * What to post, for [POST /feed]: as the JSON body, or as the `status` field of a multipart upload
 * whose files are its photos. With [competitionID], only that competition's members see it;
 * without, everyone the author shares a competition with does.
 */
@Serializable data class PostStatusRequest(val text: String = "", val competitionID: String? = null)

private const val STATUS_KEY = "status:"

/**
 * [text] as it's stored: trimmed, with runs of blank lines kept to one. A 400 if it's longer than
 * [MAX_STATUS], or if nothing's left and there are no photos to carry the update instead.
 */
fun normalizeStatus(text: String, hasPhotos: Boolean = false): String {
    val tidy = tidyText(text)
    if (tidy.isEmpty() && !hasPhotos) Error.text("write something or add a photo first")
    if (tidy.length > MAX_STATUS) Error.text("updates must be at most $MAX_STATUS characters")
    return tidy
}

/**
 * Post an update from [author] of [text] and [photos] (as uploaded; each is checked and stored
 * through [photoJpeg]): to [competitionID], which they must be in, or with none, to their own feed.
 * Returns the card as they see it.
 */
suspend fun postStatus(
    author: UUID,
    text: String,
    competitionID: UUID?,
    photos: List<ByteArray> = emptyList(),
    now: Long = System.currentTimeMillis(),
): FeedPostView {
    if (photos.size > MAX_STATUS_PHOTOS) Error.text("at most $MAX_STATUS_PHOTOS photos")
    val body = normalizeStatus(text, photos.isNotEmpty())
    if (competitionID != null && competitionsFor(author).none { it.id == competitionID }) {
        Error.notFound("competition")
    }
    // Every photo is checked before any is stored, so a bad one leaves nothing behind.
    val jpegs = withContext(Dispatchers.IO) { photos.map { photoJpeg(it) } }
    val photoIDs = jpegs.map { UUID.randomUUID() }
    val id = UUID.randomUUID()
    val day = Instant.ofEpochMilli(now).atZone(zoneOf(author)).toLocalDate()
    try {
        withContext(Dispatchers.IO) {
            photoIDs.zip(jpegs).forEach { (photoID, jpeg) -> Images.storage.put(ImageKind.POST, photoID, jpeg) }
        }
        suspendTransaction {
            FeedPosts.insert {
                it[FeedPosts.id] = id
                it[FeedPosts.actorID] = author
                it[FeedPosts.integration] = STATUS_SOURCE
                it[FeedPosts.postKey] = "$STATUS_KEY$id"
                it[FeedPosts.day] = day
                it[FeedPosts.detail] =
                    feedJson.encodeToString(
                        FeedDetail.serializer(),
                        StatusDetail(body, photoIDs.map { it.toString() }),
                    )
                it[FeedPosts.createdAt] = now
                it[FeedPosts.lastActivityAt] = now
                it[FeedPosts.competitionID] = competitionID
            }
        }
    } catch (e: Throwable) {
        deleteStatusPhotos(photoIDs)
        throw e
    }
    return feedFor(author, null, 1, postID = id).posts.single()
}

/** The photos on a stored update's [detail]; none if it isn't an update's. */
private fun photosOf(detail: String): List<UUID> =
    (runCatching { feedJson.decodeFromString(FeedDetail.serializer(), detail) }.getOrNull() as? StatusDetail)
        ?.photoIDs
        .orEmpty()
        .mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }

/** Take [photoIDs] out of storage. Best-effort: one left behind is only orphaned. */
suspend fun deleteStatusPhotos(photoIDs: List<UUID>) {
    if (photoIDs.isEmpty()) return
    withContext(Dispatchers.IO) {
        photoIDs.forEach { photoID ->
            runCatching { Images.storage.delete(ImageKind.POST, photoID) }
                .onFailure { log.warn("couldn't delete update photo $photoID", it) }
        }
    }
}

/**
 * Delete the written updates matching [where], with their likes, comments and photos. Returns how
 * many there were.
 */
private suspend fun deleteStatuses(where: () -> Op<Boolean>): Int {
    val (deleted, photos) = suspendTransaction {
        val condition = where() and (FeedPosts.integration eq STATUS_SOURCE)
        val photos = FeedPosts.select(FeedPosts.detail).where { condition }.flatMap { photosOf(it[FeedPosts.detail]) }
        FeedPosts.deleteWhere { condition } to photos
    }
    deleteStatusPhotos(photos)
    return deleted
}

/**
 * Delete [postID], one of [author]'s own written updates, with its likes, comments and photos. To
 * anyone else, and for a card their data posted, it doesn't exist.
 */
suspend fun deleteStatus(author: UUID, postID: UUID) {
    val deleted = deleteStatuses { (FeedPosts.id eq postID) and (FeedPosts.actorID eq author) }
    if (deleted == 0) notVisible()
}

/** Delete the written update [postID], for a moderator. Returns whether it was still there. */
suspend fun removeStatus(postID: UUID): Boolean = deleteStatuses { FeedPosts.id eq postID } > 0

/** Whether the written update [postID] is still there; for moderators. */
suspend fun statusExists(postID: UUID): Boolean = suspendTransaction {
    FeedPosts.selectAll()
        .where { (FeedPosts.id eq postID) and (FeedPosts.integration eq STATUS_SOURCE) }
        .limit(1)
        .any()
}

/** The photos on [userID]'s written updates, to delete with their account. */
fun statusPhotosOf(userID: UUID): List<UUID> = transaction {
    FeedPosts.select(FeedPosts.detail)
        .where { (FeedPosts.actorID eq userID) and (FeedPosts.integration eq STATUS_SOURCE) }
        .flatMap { photosOf(it[FeedPosts.detail]) }
}

/** The photos on updates posted to [competitionID], which go when it's deleted. */
suspend fun statusPhotosIn(competitionID: UUID): List<UUID> = suspendTransaction {
    FeedPosts.select(FeedPosts.detail)
        .where { (FeedPosts.competitionID eq competitionID) and (FeedPosts.integration eq STATUS_SOURCE) }
        .flatMap { photosOf(it[FeedPosts.detail]) }
}
