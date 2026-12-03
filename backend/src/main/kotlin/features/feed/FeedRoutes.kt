package features.feed

import api.Error
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.http.HttpStatusCode
import io.ktor.util.logging.KtorSimpleLogger
import kotlinx.coroutines.launch
import java.util.UUID
import notifications.PushSender
import notifications.NotificationKind
import notifications.Push
import notifications.devicesFor
import notifications.optOutsFor
import notifications.sendNow
import user.findUserByID

private val log = KtorSimpleLogger("FeedRoutes")

private const val DEFAULT_PAGE_SIZE = 30
private const val MAX_PAGE_SIZE = 50

/**
 * GET /api/feed?before={cursor}&limit={n}&sources={a,b}&actor={userID} — the viewer's feed, newest
 * activity first. With `actor`, only that person's cards, for their profile.
 *
 * `sources` names the sources the app can draw a card for; cards from any other are left out. An
 * app that doesn't send it predates the parameter and gets [LEGACY_FEED_SOURCES].
 */
private val FEED_ROUTE: suspend RoutingContext.() -> Unit = {
    val params = call.request.queryParameters
    val before =
        params["before"]?.let { FeedCursor.parse(it) ?: Error.text("invalid cursor") }
    val limit = (params["limit"]?.toIntOrNull() ?: DEFAULT_PAGE_SIZE).coerceIn(1, MAX_PAGE_SIZE)
    val sources =
        params["sources"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
            ?: LEGACY_FEED_SOURCES
    val actor =
        params["actor"]?.let {
            runCatching { UUID.fromString(it) }.getOrNull() ?: Error.text("invalid actor")
        }
    call.respond(feedFor(call.userID(), before, limit, sources, actor))
}

/** PUT /api/feed/{id}/like — heart a card. Idempotent. */
private val LIKE_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val result = likePost(userID, call.postID())
    if (result.firstLike) notifyLiked(userID, result)
    call.respond(result.likes)
}

/** DELETE /api/feed/{id}/like — take back a heart. Idempotent. */
private val UNLIKE_ROUTE: suspend RoutingContext.() -> Unit = {
    call.respond(unlikePost(call.userID(), call.postID()))
}

/** GET /api/feed/{id}/comments — the card and every comment on it the viewer can see. */
private val COMMENTS_ROUTE: suspend RoutingContext.() -> Unit = {
    call.respond(commentsFor(call.userID(), call.postID()))
}

/** POST /api/feed/{id}/comments — comment on a card: { text }. */
private val COMMENT_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val added = addComment(userID, call.postID(), call.receive<AddCommentRequest>().text)
    notifyCommented(userID, added)
    call.respond(HttpStatusCode.Created, added.comment)
}

/** DELETE /api/feed/{id}/comments/{commentID} — delete your comment, or one on your card. */
private val UNCOMMENT_ROUTE: suspend RoutingContext.() -> Unit = {
    deleteComment(call.userID(), call.postID(), call.commentID())
    call.respond(HttpStatusCode.NoContent)
}

/** Longest stretch of a comment quoted in its notification. */
private const val QUOTED_COMMENT = 120

/**
 * Tell the card's owner about a new comment, and everyone who commented on it before, unless
 * they've opted out. A failed push doesn't fail the comment.
 */
private fun RoutingContext.notifyCommented(authorID: UUID, added: AddedComment) {
    val author = added.comment.author.username
    val text = added.comment.text.replace('\n', ' ')
    val body = if (text.length > QUOTED_COMMENT) text.take(QUOTED_COMMENT - 1).trimEnd() + "…" else text
    val owner = added.postActor
    call.application.launch {
        val ownerName = findUserByID(owner)?.username
        (setOf(owner) + added.earlierAuthors - authorID).forEach { recipient ->
            sendNow(recipient, NotificationKind.FEED_COMMENTS) {
                Push(
                    title =
                        if (recipient == owner) "$author commented on your update"
                        else if (owner == authorID) "$author replied on their update"
                        else "$author also commented on ${ownerName ?: "an"}'s update",
                    body = body,
                    // No path, as with likes: older versions don't have the comments screen.
                    thread = "feed-comments",
                )
            }
        }
    }
}

/** Tell the card's owner, unless they've opted out. A failed push doesn't fail the like. */
private suspend fun notifyLiked(likerID: UUID, like: LikeResult) {
    runCatching {
            if (NotificationKind.FEED_LIKES in optOutsFor(like.actorID)) return
            val liker = findUserByID(likerID)?.username ?: return
            PushSender.send(
                devicesFor(like.actorID),
                Push(
                    title = "$liker liked your update",
                    body = like.detail.summary().replaceFirstChar { it.uppercase() },
                    // No path, so a tap just opens the app. Home was renamed in 1.2.0, so
                    // naming it would strand older versions on the router's error page.
                    thread = "feed-likes",
                ),
            )
        }
        .onFailure { log.warn("like notification failed: user=${like.actorID}", it) }
}

private fun ApplicationCall.userID(): UUID =
    principal<JWTPrincipal>()!!.subject?.let(UUID::fromString) ?: Error.text("invalid token")

private fun ApplicationCall.commentID(): UUID =
    parameters["commentID"]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        ?: Error.notFound("comment")

private fun ApplicationCall.postID(): UUID =
    parameters["id"]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        ?: throw Error("That post does not exist.", 404)

fun Route.feedRoutes() {
    authenticate("jwt") {
        route("/feed") {
            get("", FEED_ROUTE)
            put("/{id}/like", LIKE_ROUTE)
            delete("/{id}/like", UNLIKE_ROUTE)
            get("/{id}/comments", COMMENTS_ROUTE)
            post("/{id}/comments", COMMENT_ROUTE)
            delete("/{id}/comments/{commentID}", UNCOMMENT_ROUTE)
        }
    }
}
