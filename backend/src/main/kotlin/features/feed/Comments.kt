package features.feed

import api.Error
import api.suspendTransaction
import api.toEntity
import java.util.UUID
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.JoinType
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNotNull
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import user.User
import user.Users
import user.displayColor

/** Longest comment, in characters. */
const val MAX_COMMENT = 280

/** Most photos one comment can carry. */
const val MAX_COMMENT_PHOTOS = 4

/** How many of a card's latest comments come with it in the feed. */
internal const val PREVIEW_COMMENTS = 2

/** Most people one comment can mention; any more stay plain text. */
const val MAX_MENTIONS = 10

/** A comment on a card. It goes when the card or its author does. */
object FeedComments : Table("feed_comments") {
    val id = uuid("id").clientDefault { UUID.randomUUID() }
    val postID = uuid("post_id").references(FeedPosts.id, onDelete = ReferenceOption.CASCADE)
    val authorID = uuid("author_id").references(Users.id, onDelete = ReferenceOption.CASCADE)

    /** Empty if it's only photos. */
    val text = varchar("text", MAX_COMMENT)

    /** Its photos' IDs under [user.ImageKind.POST], as a JSON list in order; null if none. */
    val photoIDs = text("photo_ids").nullable()
    val createdAt = long("created_at")

    override val primaryKey = PrimaryKey(id)

    init {
        index("feed_comments_post", false, postID, createdAt)
    }
}

/**
 * Who a comment mentions, by `@username` in its text: kept by ID, so a mention still points at the
 * same person after they change their name. It goes with the comment or the person.
 */
object FeedCommentMentions : Table("feed_comment_mentions") {
    val commentID = uuid("comment_id").references(FeedComments.id, onDelete = ReferenceOption.CASCADE)
    val userID = uuid("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)

    override val primaryKey = PrimaryKey(commentID, userID)
}

/**
 * A heart on a comment. As with [FeedLikes], unliking clears [active] rather than deleting the row,
 * so liking again doesn't send another push. It goes with the comment or the person.
 */
object FeedCommentLikes : Table("feed_comment_likes") {
    val commentID = uuid("comment_id").references(FeedComments.id, onDelete = ReferenceOption.CASCADE)
    val userID = uuid("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val active = bool("active").default(true)
    val createdAt = long("created_at")

    override val primaryKey = PrimaryKey(commentID, userID)
}

/**
 * A comment as one viewer sees it. [canDelete] is whether they may delete it: it's theirs, or it's
 * on their card. [mentions] is who its `@username`s name, of those the viewer can see; anyone else
 * named in it is just text. [text] is empty if it's only photos; [photoIDs] are under
 * [user.ImageKind.POST], in the order they were added.
 */
@Serializable
data class FeedComment(
    val id: String,
    val author: FeedActor,
    val text: String,
    val createdAt: Long,
    val canDelete: Boolean,
    val mentions: List<FeedActor> = emptyList(),
    val likeCount: Long = 0,
    val likedByMe: Boolean = false,
    val photoIDs: List<String> = emptyList(),
)

/**
 * What to comment, for [POST /feed/{id}/comments]: as the JSON body, or as the `comment` field of a
 * multipart upload whose files are its photos.
 */
@Serializable data class AddCommentRequest(val text: String = "")

/**
 * A card and every comment on it that the viewer can see, oldest first. [likers] is the latest few
 * people to like the card, of those the viewer can see; [postLikersFor] has them all.
 */
@Serializable
data class FeedCommentsResponse(
    val post: FeedPostView,
    val comments: List<FeedComment>,
    val likers: List<FeedActor> = emptyList(),
)

/** Everyone the viewer may mention in a comment on a card, by username. */
@Serializable data class MentionableResponse(val people: List<FeedActor>)

/**
 * What [addComment] did, for its notifications. [earlierAuthors] are those who commented on the card
 * before and can see the new comment.
 */
data class AddedComment(
    val comment: FeedComment,
    val postActor: UUID,
    val earlierAuthors: Set<UUID>,
    val mentioned: Set<UUID> = emptySet(),
)

/** `@username`, not inside a word or an email address. */
private val MENTION = Regex("(?<![A-Za-z0-9_-])@([A-Za-z0-9_-]{3,32})(?![A-Za-z0-9_-])")

/** The usernames [text] mentions, lowercased, in the order they first appear. */
internal fun mentionedHandles(text: String): List<String> =
    MENTION.findAll(text).map { it.groupValues[1].lowercase() }.distinct().toList()

/**
 * [text] as it's stored: trimmed, with runs of blank lines kept to one. A 400 if nothing's left or
 * there are no photos to carry the comment instead, or it's longer than [MAX_COMMENT].
 */
fun normalizeComment(text: String, hasPhotos: Boolean = false): String {
    val tidy = tidyText(text)
    if (tidy.isEmpty() && !hasPhotos) Error.text("write a comment or add a photo first")
    if (tidy.length > MAX_COMMENT) Error.text("comments must be at most $MAX_COMMENT characters")
    return tidy
}

/** [text] trimmed, each line's trailing space dropped, and runs of blank lines kept to one. */
internal fun tidyText(text: String): String =
    text
        .replace("\r\n", "\n")
        .lines()
        .joinToString("\n") { it.trimEnd() }
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

/** The photos on a stored comment's [FeedComments.photoIDs]. */
private fun commentPhotos(stored: String?): List<UUID> =
    stored?.let { feedJson.decodeFromString<List<String>>(it) }.orEmpty().map(UUID::fromString)

/** The photos on every comment on the cards matching [cards]. Call inside a transaction. */
internal fun commentPhotosOn(cards: Op<Boolean>): List<UUID> =
    FeedComments.join(FeedPosts, JoinType.INNER, FeedComments.postID, FeedPosts.id)
        .select(FeedComments.photoIDs)
        .where { cards and FeedComments.photoIDs.isNotNull() }
        .flatMap { commentPhotos(it[FeedComments.photoIDs]) }

/** The photos on every comment [authorID] wrote. Call inside a transaction. */
internal fun commentPhotosBy(authorID: UUID): List<UUID> =
    FeedComments.select(FeedComments.photoIDs)
        .where { (FeedComments.authorID eq authorID) and FeedComments.photoIDs.isNotNull() }
        .flatMap { commentPhotos(it[FeedComments.photoIDs]) }

internal fun User.asActor() = FeedActor(id.toString(), username, displayColor, avatarVersion)

/** Whether [viewer] may see [postID]. */
private suspend fun canSee(viewer: UUID, postID: UUID): Boolean =
    try {
        requireVisible(viewer, postID)
        true
    } catch (e: Error) {
        false
    }

/**
 * Who [viewer] may mention on [postID], [actor]'s card: whoever would see both the card and
 * [viewer]'s comment on it. That's [actor], and anyone [viewer] shares a competition with who can
 * see the card.
 */
private suspend fun mentionable(viewer: UUID, postID: UUID, actor: UUID): List<User> {
    val ids = (seenBy(viewer) + actor - viewer).filter { it == actor || canSee(it, postID) }
    if (ids.isEmpty()) return emptyList()
    return suspendTransaction {
        Users.selectAll().where { Users.id inList ids }.map { it.toEntity<User>() }
    }
}

/** Who [viewer] may mention in a comment on [postID], by name; a 404 if they can't see it. */
suspend fun mentionableFor(viewer: UUID, postID: UUID): MentionableResponse {
    val (actor, _) = requireVisible(viewer, postID)
    return MentionableResponse(
        mentionable(viewer, postID, actor).sortedBy { it.username.lowercase() }.map { it.asActor() }
    )
}

/**
 * The comments on each of [postIDs] by people in [seen], oldest first. Someone [viewer] doesn't
 * share a competition with stays out of sight here too, as they do everywhere else. [actors] is who
 * made each card, whose comments can be deleted by them. Call inside a transaction.
 */
internal fun commentsOn(
    postIDs: List<UUID>,
    seen: Set<UUID>,
    viewer: UUID,
    actors: Map<UUID, UUID>,
): Map<UUID, List<FeedComment>> {
    if (postIDs.isEmpty()) return emptyMap()
    val rows =
        FeedComments.selectAll()
            .where { FeedComments.postID inList postIDs }
            .orderBy(FeedComments.createdAt to SortOrder.ASC, FeedComments.id to SortOrder.ASC)
            .filter { it[FeedComments.authorID] in seen || it[FeedComments.authorID] == actors[it[FeedComments.postID]] }
    // Mentions of people the viewer can't see stay plain text, as their comments stay hidden.
    val mentions =
        FeedCommentMentions.selectAll()
            .where { FeedCommentMentions.commentID inList rows.map { it[FeedComments.id] } }
            .groupBy({ it[FeedCommentMentions.commentID] }) { it[FeedCommentMentions.userID] }
    val likes = commentLikers(rows.map { it[FeedComments.id] })
    val people =
        Users.selectAll()
            .where {
                Users.id inList (rows.map { it[FeedComments.authorID] } + mentions.values.flatten()).distinct()
            }
            .map { it.toEntity<User>() }
            .associateBy { it.id }
    return rows.groupBy({ it[FeedComments.postID] }) { row ->
        val author = row[FeedComments.authorID]
        val postID = row[FeedComments.postID]
        FeedComment(
            id = row[FeedComments.id].toString(),
            author = people.getValue(author).asActor(),
            text = row[FeedComments.text],
            createdAt = row[FeedComments.createdAt],
            canDelete = author == viewer || actors[postID] == viewer,
            mentions =
                mentions[row[FeedComments.id]].orEmpty()
                    .filter { it in seen || it == actors[postID] }
                    .mapNotNull { people[it]?.asActor() }
                    .sortedBy { mentionedHandles(row[FeedComments.text]).indexOf(it.username.lowercase()) },
            likeCount = likes[row[FeedComments.id]].orEmpty().size.toLong(),
            likedByMe = viewer in likes[row[FeedComments.id]].orEmpty(),
            photoIDs = commentPhotos(row[FeedComments.photoIDs]).map { it.toString() },
        )
    }
}

/** The card [postID] with every comment [viewer] can see on it; a 404 if they can't see it. */
suspend fun commentsFor(viewer: UUID, postID: UUID): FeedCommentsResponse {
    requireVisible(viewer, postID)
    val post = feedFor(viewer, null, 1, postID = postID).posts.firstOrNull() ?: notVisible()
    val actor = UUID.fromString(post.actor.userID)
    val seen = seenBy(viewer)
    return suspendTransaction {
        FeedCommentsResponse(
            post,
            commentsOn(listOf(postID), seen, viewer, mapOf(postID to actor))[postID].orEmpty(),
            likersOfPost(postID, seen + actor).people.take(PREVIEW_LIKERS),
        )
    }
}

/**
 * Comment [text] and [photos] (as uploaded; each is checked and stored through [user.photoJpeg]) on
 * [postID] as [viewer], who must be able to see it. Each `@username` in it names
 * someone [viewer] may mention there, up to [MAX_MENTIONS]; any other is left as text.
 */
suspend fun addComment(
    viewer: UUID,
    postID: UUID,
    text: String,
    photos: List<ByteArray> = emptyList(),
): AddedComment {
    val (actor, _) = requireVisible(viewer, postID)
    if (photos.size > MAX_COMMENT_PHOTOS) Error.text("at most $MAX_COMMENT_PHOTOS photos")
    val body = normalizeComment(text, photos.isNotEmpty())
    val author = user.findUserByID(viewer) ?: Error.notFound("user")
    val handles = mentionedHandles(body)
    val mentioned =
        if (handles.isEmpty()) emptyList()
        else {
            val byName = mentionable(viewer, postID, actor).associateBy { it.username.lowercase() }
            handles.mapNotNull { byName[it] }.take(MAX_MENTIONS)
        }
    val id = UUID.randomUUID()
    val now = System.currentTimeMillis()
    val (earlier, photoIDs) =
        withStoredPhotos(photos) { stored ->
            val photoIDs = stored.map { it.toString() }
            suspendTransaction {
                val earlier =
                    FeedComments.select(FeedComments.authorID)
                        .where { FeedComments.postID eq postID }
                        .map { it[FeedComments.authorID] }
                        .toSet()
                FeedComments.insert {
                    it[FeedComments.id] = id
                    it[FeedComments.postID] = postID
                    it[FeedComments.authorID] = viewer
                    it[FeedComments.text] = body
                    it[FeedComments.photoIDs] =
                        photoIDs.takeIf { ids -> ids.isNotEmpty() }?.let { ids -> feedJson.encodeToString(ids) }
                    it[FeedComments.createdAt] = now
                }
                for (person in mentioned) {
                    FeedCommentMentions.insert {
                        it[FeedCommentMentions.commentID] = id
                        it[FeedCommentMentions.userID] = person.id
                    }
                }
                earlier to photoIDs
            }
        }
    // Someone who has since lost sight of the card, or never could see [viewer], can't read this
    // comment, so they mustn't be sent it either.
    val seen = seenBy(viewer)
    val notified =
        (earlier - viewer).filter { (viewer == actor || it in seen) && canSee(it, postID) }.toSet()
    return AddedComment(
        FeedComment(
            id.toString(),
            author.asActor(),
            body,
            now,
            canDelete = true,
            mentions = mentioned.map { it.asActor() },
            photoIDs = photoIDs,
        ),
        actor,
        notified,
        mentioned.map { it.id }.toSet(),
    )
}

/** Delete the comments matching [condition], with their photos. Returns how many there were. */
private suspend fun deleteComments(condition: Op<Boolean>): Int {
    val (deleted, photos) = suspendTransaction {
        val photos =
            FeedComments.select(FeedComments.photoIDs)
                .where { condition }
                .flatMap { commentPhotos(it[FeedComments.photoIDs]) }
        FeedComments.deleteWhere { condition } to photos
    }
    deleteFeedPhotos(photos)
    return deleted
}

/**
 * Delete [commentID] from [postID] as [viewer]: their own comment, or any on their own card. To
 * anyone else it doesn't exist.
 */
suspend fun deleteComment(viewer: UUID, postID: UUID, commentID: UUID) {
    val actor =
        suspendTransaction {
            FeedPosts.select(FeedPosts.actorID)
                .where { FeedPosts.id eq postID }
                .firstOrNull()
                ?.get(FeedPosts.actorID)
        } ?: Error.notFound("comment")
    val deleted =
        deleteComments(
            (FeedComments.id eq commentID) and
                (FeedComments.postID eq postID) and
                if (actor == viewer) Op.TRUE else (FeedComments.authorID eq viewer)
        )
    if (deleted == 0) Error.notFound("comment")
}

/** Who has a heart on each of [commentIDs] now. Call inside a transaction. */
private fun commentLikers(commentIDs: List<UUID>): Map<UUID, Set<UUID>> {
    if (commentIDs.isEmpty()) return emptyMap()
    return FeedCommentLikes.selectAll()
        .where { (FeedCommentLikes.commentID inList commentIDs) and (FeedCommentLikes.active eq true) }
        .groupBy({ it[FeedCommentLikes.commentID] }) { it[FeedCommentLikes.userID] }
        .mapValues { it.value.toSet() }
}

private fun commentLikesOn(commentID: UUID, viewer: UUID): FeedLikeResponse {
    val likers = commentLikers(listOf(commentID))[commentID].orEmpty()
    return FeedLikeResponse(likers.size.toLong(), viewer in likers)
}

/**
 * The result of [likeComment]. [firstLike] is whether this person has never liked the comment
 * before; [authorID], [text] and [photoCount] are for the notification.
 */
data class CommentLikeResult(
    val likes: FeedLikeResponse,
    val firstLike: Boolean,
    val authorID: UUID,
    val text: String,
    val photoCount: Int = 0,
)

/**
 * Heart [commentID] on [postID] as [viewer], who must be able to see it; it can be their own.
 * Idempotent.
 */
suspend fun likeComment(viewer: UUID, postID: UUID, commentID: UUID): CommentLikeResult {
    val ref = requireVisibleComment(viewer, postID, commentID)
    return suspendTransaction {
        val updated =
            FeedCommentLikes.update({
                (FeedCommentLikes.commentID eq commentID) and (FeedCommentLikes.userID eq viewer)
            }) {
                it[FeedCommentLikes.active] = true
            }
        if (updated == 0) {
            FeedCommentLikes.insert {
                it[FeedCommentLikes.commentID] = commentID
                it[FeedCommentLikes.userID] = viewer
                it[FeedCommentLikes.active] = true
                it[FeedCommentLikes.createdAt] = System.currentTimeMillis()
            }
        }
        CommentLikeResult(
            commentLikesOn(commentID, viewer),
            firstLike = updated == 0,
            ref.authorID,
            ref.text,
            ref.photoIDs.size,
        )
    }
}

/** Take back a heart on [commentID]. Idempotent; a 404 if [viewer] can't see it. */
suspend fun unlikeComment(viewer: UUID, postID: UUID, commentID: UUID): FeedLikeResponse {
    requireVisibleComment(viewer, postID, commentID)
    return suspendTransaction {
        FeedCommentLikes.update({
            (FeedCommentLikes.commentID eq commentID) and (FeedCommentLikes.userID eq viewer)
        }) {
            it[FeedCommentLikes.active] = false
        }
        commentLikesOn(commentID, viewer)
    }
}

/** A comment as it is now, for reporting it. */
data class CommentRef(val authorID: UUID, val text: String, val photoIDs: List<UUID> = emptyList())

private fun ResultRow.toCommentRef() =
    CommentRef(this[FeedComments.authorID], this[FeedComments.text], commentPhotos(this[FeedComments.photoIDs]))

/** [commentID] on [postID] if [viewer] can see it; otherwise a 404, whether it exists or not. */
suspend fun requireVisibleComment(viewer: UUID, postID: UUID, commentID: UUID): CommentRef {
    val (actor, _) = requireVisible(viewer, postID)
    val ref =
        suspendTransaction {
            FeedComments.selectAll()
                .where { (FeedComments.id eq commentID) and (FeedComments.postID eq postID) }
                .firstOrNull()
                ?.toCommentRef()
        } ?: Error.notFound("comment")
    if (ref.authorID != actor && ref.authorID !in seenBy(viewer)) Error.notFound("comment")
    return ref
}

/** The comment [commentID] as it is now, or null if it's been deleted; for moderators. */
suspend fun findComment(commentID: UUID): CommentRef? = suspendTransaction {
    FeedComments.selectAll()
        .where { FeedComments.id eq commentID }
        .firstOrNull()
        ?.toCommentRef()
}

/** Delete [commentID] and its photos, for a moderator. Returns whether it was still there. */
suspend fun removeComment(commentID: UUID): Boolean = deleteComments(FeedComments.id eq commentID) > 0
