package features.feed

import api.Error
import api.suspendTransaction
import api.toEntity
import java.util.UUID
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import user.User
import user.Users
import user.displayColor

/** Longest comment, in characters. */
const val MAX_COMMENT = 280

/** How many of a card's latest comments come with it in the feed. */
internal const val PREVIEW_COMMENTS = 2

/** A comment on a card. It goes when the card or its author does. */
object FeedComments : Table("feed_comments") {
    val id = uuid("id").clientDefault { UUID.randomUUID() }
    val postID = uuid("post_id").references(FeedPosts.id, onDelete = ReferenceOption.CASCADE)
    val authorID = uuid("author_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val text = varchar("text", MAX_COMMENT)
    val createdAt = long("created_at")

    override val primaryKey = PrimaryKey(id)

    init {
        index("feed_comments_post", false, postID, createdAt)
    }
}

/**
 * A comment as one viewer sees it. [canDelete] is whether they may delete it: it's theirs, or it's
 * on their card.
 */
@Serializable
data class FeedComment(
    val id: String,
    val author: FeedActor,
    val text: String,
    val createdAt: Long,
    val canDelete: Boolean,
)

/** Request body for [POST /feed/{id}/comments]. */
@Serializable data class AddCommentRequest(val text: String)

/** A card and every comment on it that the viewer can see, oldest first. */
@Serializable data class FeedCommentsResponse(val post: FeedPostView, val comments: List<FeedComment>)

/** What [addComment] did, for its notifications. */
data class AddedComment(val comment: FeedComment, val postActor: UUID, val earlierAuthors: Set<UUID>)

/**
 * [text] as it's stored: trimmed, with runs of blank lines kept to one. A 400 if nothing's left or
 * it's longer than [MAX_COMMENT].
 */
fun normalizeComment(text: String): String {
    val tidy =
        text
            .replace("\r\n", "\n")
            .lines()
            .joinToString("\n") { it.trimEnd() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    if (tidy.isEmpty()) Error.text("write a comment first")
    if (tidy.length > MAX_COMMENT) Error.text("comments must be at most $MAX_COMMENT characters")
    return tidy
}

private fun User.asActor() = FeedActor(id.toString(), username, displayColor, avatarVersion)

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
    val authors =
        Users.selectAll()
            .where { Users.id inList rows.map { it[FeedComments.authorID] }.distinct() }
            .map { it.toEntity<User>() }
            .associateBy { it.id }
    return rows.groupBy({ it[FeedComments.postID] }) { row ->
        val author = row[FeedComments.authorID]
        val postID = row[FeedComments.postID]
        FeedComment(
            id = row[FeedComments.id].toString(),
            author = authors.getValue(author).asActor(),
            text = row[FeedComments.text],
            createdAt = row[FeedComments.createdAt],
            canDelete = author == viewer || actors[postID] == viewer,
        )
    }
}

/** The card [postID] with every comment [viewer] can see on it; a 404 if they can't see it. */
suspend fun commentsFor(viewer: UUID, postID: UUID): FeedCommentsResponse {
    requireVisible(viewer, postID)
    val post = feedFor(viewer, null, 1, postID = postID).posts.firstOrNull() ?: notVisible()
    val actor = UUID.fromString(post.actor.userID)
    val seen = seenBy(viewer)
    val comments = suspendTransaction { commentsOn(listOf(postID), seen, viewer, mapOf(postID to actor)) }
    return FeedCommentsResponse(post, comments[postID].orEmpty())
}

/** Comment [text] on [postID] as [viewer], who must be able to see it. */
suspend fun addComment(viewer: UUID, postID: UUID, text: String): AddedComment {
    val (actor, _) = requireVisible(viewer, postID)
    val body = normalizeComment(text)
    val author = user.findUserByID(viewer) ?: Error.notFound("user")
    val id = UUID.randomUUID()
    val now = System.currentTimeMillis()
    val earlier = suspendTransaction {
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
            it[FeedComments.createdAt] = now
        }
        earlier
    }
    return AddedComment(
        FeedComment(id.toString(), author.asActor(), body, now, canDelete = true),
        actor,
        earlier - viewer,
    )
}

/**
 * Delete [commentID] from [postID] as [viewer]: their own comment, or any on their own card. To
 * anyone else it doesn't exist.
 */
suspend fun deleteComment(viewer: UUID, postID: UUID, commentID: UUID) {
    val deleted = suspendTransaction {
        val actor =
            FeedPosts.select(FeedPosts.actorID)
                .where { FeedPosts.id eq postID }
                .firstOrNull()
                ?.get(FeedPosts.actorID) ?: return@suspendTransaction 0
        FeedComments.deleteWhere {
            it.run {
                (FeedComments.id eq commentID) and
                    (FeedComments.postID eq postID) and
                    if (actor == viewer) Op.TRUE else (FeedComments.authorID eq viewer)
            }
        }
    }
    if (deleted == 0) Error.notFound("comment")
}

/** A comment as it is now, for reporting it. */
data class CommentRef(val authorID: UUID, val text: String)

/** [commentID] on [postID] if [viewer] can see it; otherwise a 404, whether it exists or not. */
suspend fun requireVisibleComment(viewer: UUID, postID: UUID, commentID: UUID): CommentRef {
    val (actor, _) = requireVisible(viewer, postID)
    val ref =
        suspendTransaction {
            FeedComments.selectAll()
                .where { (FeedComments.id eq commentID) and (FeedComments.postID eq postID) }
                .firstOrNull()
                ?.let { CommentRef(it[FeedComments.authorID], it[FeedComments.text]) }
        } ?: Error.notFound("comment")
    if (ref.authorID != actor && ref.authorID !in seenBy(viewer)) Error.notFound("comment")
    return ref
}

/** The comment [commentID] as it is now, or null if it's been deleted; for moderators. */
suspend fun findComment(commentID: UUID): CommentRef? = suspendTransaction {
    FeedComments.selectAll()
        .where { FeedComments.id eq commentID }
        .firstOrNull()
        ?.let { CommentRef(it[FeedComments.authorID], it[FeedComments.text]) }
}

/** Delete [commentID], for a moderator. Returns whether it was still there. */
suspend fun removeComment(commentID: UUID): Boolean = suspendTransaction {
    FeedComments.deleteWhere { it.run { FeedComments.id eq commentID } } > 0
}
