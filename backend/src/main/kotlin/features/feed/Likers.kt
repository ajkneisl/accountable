package features.feed

import api.suspendTransaction
import api.toEntity
import java.util.UUID
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.selectAll
import user.User
import user.Users

/** How many of a card's likers come with its comments, for their pictures. */
internal const val PREVIEW_LIKERS = 5

/**
 * Who has a heart on a card or comment, newest first. [people] is only those the viewer can see, as
 * with comments; [likeCount] is everyone, so the two can differ.
 */
@Serializable data class LikersResponse(val people: List<FeedActor>, val likeCount: Long)

/** [ids], in order, as a viewer who sees the people in [seen] is shown them. Call inside a transaction. */
private fun likersSeen(ids: List<UUID>, seen: Set<UUID>): LikersResponse {
    val visible = ids.filter { it in seen }
    val people =
        if (visible.isEmpty()) emptyMap()
        else
            Users.selectAll()
                .where { Users.id inList visible }
                .map { it.toEntity<User>() }
                .associateBy { it.id }
    return LikersResponse(visible.mapNotNull { people[it]?.asActor() }, ids.size.toLong())
}

/** Who likes the card [postID], of the people in [seen]. Call inside a transaction. */
internal fun likersOfPost(postID: UUID, seen: Set<UUID>): LikersResponse =
    likersSeen(
        FeedLikes.selectAll()
            .where { (FeedLikes.postID eq postID) and (FeedLikes.active eq true) }
            .orderBy(FeedLikes.createdAt to SortOrder.DESC, FeedLikes.userID to SortOrder.ASC)
            .map { it[FeedLikes.userID] },
        seen,
    )

/** Who likes the card [postID], as [viewer] sees them; a 404 if they can't see the card. */
suspend fun postLikersFor(viewer: UUID, postID: UUID): LikersResponse {
    val (actor, _) = requireVisible(viewer, postID)
    val seen = seenBy(viewer) + actor
    return suspendTransaction { likersOfPost(postID, seen) }
}

/** Who likes [commentID] on [postID], as [viewer] sees them, who must be able to see the comment. */
suspend fun commentLikersFor(viewer: UUID, postID: UUID, commentID: UUID): LikersResponse {
    requireVisibleComment(viewer, postID, commentID)
    val seen = seenBy(viewer) + (actorOf(postID) ?: notVisible())
    return suspendTransaction {
        likersSeen(
            FeedCommentLikes.selectAll()
                .where { (FeedCommentLikes.commentID eq commentID) and (FeedCommentLikes.active eq true) }
                .orderBy(
                    FeedCommentLikes.createdAt to SortOrder.DESC,
                    FeedCommentLikes.userID to SortOrder.ASC,
                )
                .map { it[FeedCommentLikes.userID] },
            seen,
        )
    }
}
