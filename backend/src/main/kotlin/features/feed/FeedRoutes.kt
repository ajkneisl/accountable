package features.feed

import api.Cache
import api.Error
import api.toUUIDOrNull
import auth.userID
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.request.contentType
import io.ktor.server.request.receive
import io.ktor.http.ContentType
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
import integrations.PhotoChange
import integrations.setImportedWorkoutPhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.UUID
import notifications.PushSender
import notifications.NotificationKind
import notifications.Push
import notifications.PushPerson
import notifications.devicesFor
import notifications.optOutsFor
import notifications.sendNow
import user.avatarUrl
import user.ImageKind
import user.Images
import user.findUserByID
import user.photoJpeg
import user.receiveUpload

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
            it.toUUIDOrNull() ?: Error.text("invalid actor")
        }
    call.respond(feedFor(call.userID(), before, limit, sources, actor))
}

private val statusJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

/**
 * POST /api/feed — post an update: { text, competitionID? } as JSON, or multipart with that as the
 * `status` field and up to [MAX_STATUS_PHOTOS] photos as its files. With a competition, only its
 * members see it; without, everyone the author shares a competition with. Responds with the card.
 */
private val POST_STATUS_ROUTE: suspend RoutingContext.() -> Unit = {
    val (req, photos) =
        if (call.request.contentType().match(ContentType.MultiPart.FormData)) {
            val upload = call.receiveUpload(maxFiles = MAX_STATUS_PHOTOS)
            val req =
                upload.fields["status"]
                    ?.let { runCatching { statusJson.decodeFromString<PostStatusRequest>(it) }.getOrNull() }
                    ?: Error.text("missing status")
            req to upload.files
        } else {
            call.receive<PostStatusRequest>() to emptyList()
        }
    val competitionID =
        req.competitionID?.let {
            it.toUUIDOrNull() ?: Error.notFound("competition")
        }
    val userID = call.userID()
    val posted = postStatus(userID, req.text, competitionID, photos)
    notifyMentioned(userID, posted)
    call.respond(HttpStatusCode.Created, posted)
}

/**
 * GET /api/feed/mentionable?competitionID={id} — who the viewer may @ in an update to that
 * competition, or without one, to their own feed.
 */
private val STATUS_MENTIONABLE_ROUTE: suspend RoutingContext.() -> Unit = {
    val competitionID =
        call.request.queryParameters["competitionID"]?.let {
            it.toUUIDOrNull() ?: Error.notFound("competition")
        }
    call.respond(statusMentionableFor(call.userID(), competitionID))
}

/** Tell everyone a new update mentions, unless they've opted out. A failed push doesn't fail it. */
private fun RoutingContext.notifyMentioned(authorID: UUID, posted: FeedPostView) {
    val detail = posted.detail as? StatusDetail ?: return
    val recipients = posted.mentions.map { UUID.fromString(it.userID) }.toSet() - authorID
    if (recipients.isEmpty()) return
    val author = posted.actor.username
    val where = posted.competition?.let { " in ${it.name}" } ?: ""
    val body = if (detail.text.isNotEmpty()) quoted(detail.text) else "Shared ${detail.summary()}"
    call.application.launch {
        val from = findUserByID(authorID)?.let { PushPerson(it.id.toString(), avatarUrl(it)) }
        recipients.forEach { recipient ->
            sendNow(recipient, NotificationKind.FEED_MENTIONS) {
                // No path, as with comments: older versions don't have the update's screen.
                Push(title = "$author mentioned you$where", body = body, thread = "feed-mentions", from = from)
            }
        }
    }
}

/** DELETE /api/feed/{id} — delete one of your own written updates. */
private val DELETE_STATUS_ROUTE: suspend RoutingContext.() -> Unit = {
    deleteStatus(call.userID(), call.postID())
    call.respond(HttpStatusCode.NoContent)
}

/** PUT /api/feed/{id}/like — heart a card, your own included. Idempotent. */
private val LIKE_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val result = likePost(userID, call.postID())
    if (result.firstLike && result.actorID != userID) notifyLiked(userID, result)
    call.respond(result.likes)
}

/** DELETE /api/feed/{id}/like — take back a heart. Idempotent. */
private val UNLIKE_ROUTE: suspend RoutingContext.() -> Unit = {
    call.respond(unlikePost(call.userID(), call.postID()))
}

/** GET /api/feed/{id}/likes — who likes the card, of those the viewer can see. */
private val LIKERS_ROUTE: suspend RoutingContext.() -> Unit = {
    call.respond(postLikersFor(call.userID(), call.postID()))
}

/** GET /api/feed/{id}/comments/{commentID}/likes — who likes the comment, of those the viewer can see. */
private val COMMENT_LIKERS_ROUTE: suspend RoutingContext.() -> Unit = {
    call.respond(commentLikersFor(call.userID(), call.postID(), call.commentID()))
}

/** GET /api/feed/{id}/comments — the card and every comment on it the viewer can see. */
private val COMMENTS_ROUTE: suspend RoutingContext.() -> Unit = {
    call.respond(commentsFor(call.userID(), call.postID()))
}

/**
 * POST /api/feed/{id}/comments — comment on a card: { text } as JSON, or multipart with that as the
 * `comment` field and up to [MAX_COMMENT_PHOTOS] photos as its files.
 */
private val COMMENT_ROUTE: suspend RoutingContext.() -> Unit = {
    val (req, photos) =
        if (call.request.contentType().match(ContentType.MultiPart.FormData)) {
            val upload = call.receiveUpload(maxFiles = MAX_COMMENT_PHOTOS)
            val req =
                upload.fields["comment"]
                    ?.let { runCatching { statusJson.decodeFromString<AddCommentRequest>(it) }.getOrNull() }
                    ?: Error.text("missing comment")
            req to upload.files
        } else {
            call.receive<AddCommentRequest>() to emptyList()
        }
    val userID = call.userID()
    val added = addComment(userID, call.postID(), req.text, photos)
    notifyCommented(userID, added)
    call.respond(HttpStatusCode.Created, added.comment)
}

/** PUT /api/feed/{id}/comments/{commentID}/like — heart a comment, your own included. Idempotent. */
private val COMMENT_LIKE_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val result = likeComment(userID, call.postID(), call.commentID())
    if (result.firstLike && result.authorID != userID) notifyCommentLiked(userID, result)
    call.respond(result.likes)
}

/** DELETE /api/feed/{id}/comments/{commentID}/like — take back a heart on a comment. Idempotent. */
private val COMMENT_UNLIKE_ROUTE: suspend RoutingContext.() -> Unit = {
    call.respond(unlikeComment(call.userID(), call.postID(), call.commentID()))
}

/** GET /api/feed/{id}/mentionable — who the viewer may @ in a comment on the card. */
private val MENTIONABLE_ROUTE: suspend RoutingContext.() -> Unit = {
    call.respond(mentionableFor(call.userID(), call.postID()))
}

/** The photo now on a workout's card. */
@Serializable data class PostPhotoResponse(val photoID: String)

private const val MANUAL_PHOTO = "A workout you logged yourself keeps the photo it was logged with."

/**
 * PUT /api/feed/{id}/photo — put a photo (multipart, as `photo`) on your own card for a workout Apple
 * Health or Health Connect recorded, or replace the one it has. It's optional there, and adding one
 * isn't news, so the card doesn't rise. Responds with the photo's ID.
 */
private val PHOTO_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val workoutID = workoutOfPost(userID, call.postID()) ?: notVisible()
    val photo = call.receiveUpload().file ?: Error.text("add a photo")
    val jpeg = withContext(Dispatchers.IO) { photoJpeg(photo) }
    val photoID = UUID.randomUUID()
    withContext(Dispatchers.IO) { Images.storage.put(ImageKind.WORKOUT, photoID, jpeg) }
    val change = setImportedWorkoutPhoto(userID, workoutID, photoID)
    if (change != PhotoChange.CHANGED) {
        withContext(Dispatchers.IO) { runCatching { Images.storage.delete(ImageKind.WORKOUT, photoID) } }
        if (change == PhotoChange.MANUAL) Error.text(MANUAL_PHOTO)
        notVisible()
    }
    setWorkoutPostPhoto(userID, workoutID, photoID)
    Cache.invalidateUser(userID)
    call.respond(PostPhotoResponse(photoID.toString()))
}

/** DELETE /api/feed/{id}/photo — take the photo off your own card for a recorded workout. */
private val UNPHOTO_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val workoutID = workoutOfPost(userID, call.postID()) ?: notVisible()
    when (setImportedWorkoutPhoto(userID, workoutID, null)) {
        PhotoChange.CHANGED -> Unit
        PhotoChange.MANUAL -> Error.text(MANUAL_PHOTO)
        PhotoChange.MISSING -> notVisible()
    }
    setWorkoutPostPhoto(userID, workoutID, null)
    Cache.invalidateUser(userID)
    call.respond(HttpStatusCode.NoContent)
}

/** A workout card's caption: as sent, blank or null clears it; as returned, how it was stored. */
@Serializable data class PostCaption(val caption: String?)

/** PUT /api/feed/{id}/caption — write, change or clear the caption on your own workout's card: { caption }. */
private val CAPTION_ROUTE: suspend RoutingContext.() -> Unit = {
    val userID = call.userID()
    val caption = normalizeCaption(call.receive<PostCaption>().caption)
    if (!setWorkoutCaption(call.postID(), caption, owner = userID)) {
        notVisible()
    }
    Cache.invalidateUser(userID)
    call.respond(PostCaption(caption))
}

/** DELETE /api/feed/{id}/comments/{commentID} — delete your comment, or one on your card. */
private val UNCOMMENT_ROUTE: suspend RoutingContext.() -> Unit = {
    deleteComment(call.userID(), call.postID(), call.commentID())
    call.respond(HttpStatusCode.NoContent)
}

/** Longest stretch of a comment quoted in its notification. */
private const val QUOTED_COMMENT = 120

/** [text] on one line, cut to [QUOTED_COMMENT] characters for a notification. */
private fun quoted(text: String): String {
    val line = text.replace('\n', ' ')
    return if (line.length > QUOTED_COMMENT) line.take(QUOTED_COMMENT - 1).trimEnd() + "…" else line
}

/** What a comment says in a notification: its [text], or how many photos it is without any. */
private fun quotedComment(text: String, photoCount: Int): String =
    when {
        text.isNotEmpty() -> quoted(text)
        photoCount == 1 -> "Photo"
        else -> "$photoCount photos"
    }

/**
 * Tell everyone it mentions about a new comment, then the card's owner and everyone who commented
 * on it before, unless they've opted out. Someone mentioned hears only of the mention. A failed push
 * doesn't fail the comment.
 */
private fun RoutingContext.notifyCommented(authorID: UUID, added: AddedComment) {
    val author = added.comment.author.username
    val body = quotedComment(added.comment.text, added.comment.photoIDs.size)
    val owner = added.postActor
    call.application.launch {
        val ownerName = findUserByID(owner)?.username
        val from = findUserByID(authorID)?.let { PushPerson(it.id.toString(), avatarUrl(it)) }
        (added.mentioned - authorID).forEach { recipient ->
            sendNow(recipient, NotificationKind.FEED_MENTIONS) {
                Push(
                    title =
                        if (recipient == owner) "$author mentioned you on your update"
                        else "$author mentioned you in a comment",
                    body = body,
                    thread = "feed-comments",
                    from = from,
                )
            }
        }
        (setOf(owner) + added.earlierAuthors - authorID - added.mentioned).forEach { recipient ->
            sendNow(recipient, NotificationKind.FEED_COMMENTS) {
                Push(
                    title =
                        if (recipient == owner) "$author commented on your update"
                        else if (owner == authorID) "$author replied on their update"
                        else "$author also commented on ${ownerName ?: "an"}'s update",
                    body = body,
                    // No path, as with likes: older versions don't have the comments screen.
                    thread = "feed-comments",
                    from = from,
                )
            }
        }
    }
}

/**
 * Tell the comment's author, unless they've turned off like notifications. A failed push doesn't
 * fail the like.
 */
private suspend fun notifyCommentLiked(likerID: UUID, like: CommentLikeResult) {
    sendNow(like.authorID, NotificationKind.FEED_LIKES) {
        val liker = findUserByID(likerID) ?: return@sendNow null
        Push(
            title = "${liker.username} liked your comment",
            body = quotedComment(like.text, like.photoCount),
            thread = "feed-likes",
            from = PushPerson(liker.id.toString(), avatarUrl(liker)),
        )
    }
}

/** Tell the card's owner, unless they've opted out. A failed push doesn't fail the like. */
private suspend fun notifyLiked(likerID: UUID, like: LikeResult) {
    runCatching {
            if (NotificationKind.FEED_LIKES in optOutsFor(like.actorID)) return
            val liker = findUserByID(likerID) ?: return
            PushSender.send(
                devicesFor(like.actorID),
                Push(
                    title = "${liker.username} liked your update",
                    body = like.detail.summary().replaceFirstChar { it.uppercase() },
                    // No path, so a tap just opens the app. Home was renamed in 1.2.0, so
                    // naming it would strand older versions on the router's error page.
                    thread = "feed-likes",
                    from = PushPerson(liker.id.toString(), avatarUrl(liker)),
                ),
            )
        }
        .onFailure { log.warn("like notification failed: user=${like.actorID}", it) }
}

private fun ApplicationCall.commentID(): UUID =
    parameters["commentID"]?.toUUIDOrNull()
        ?: Error.notFound("comment")

private fun ApplicationCall.postID(): UUID =
    parameters["id"]?.toUUIDOrNull()
        ?: notVisible()

fun Route.feedRoutes() {
    authenticate("jwt") {
        route("/feed") {
            get("", FEED_ROUTE)
            post("", POST_STATUS_ROUTE)
            get("/mentionable", STATUS_MENTIONABLE_ROUTE)
            delete("/{id}", DELETE_STATUS_ROUTE)
            put("/{id}/like", LIKE_ROUTE)
            delete("/{id}/like", UNLIKE_ROUTE)
            get("/{id}/likes", LIKERS_ROUTE)
            get("/{id}/comments", COMMENTS_ROUTE)
            post("/{id}/comments", COMMENT_ROUTE)
            get("/{id}/mentionable", MENTIONABLE_ROUTE)
            delete("/{id}/comments/{commentID}", UNCOMMENT_ROUTE)
            put("/{id}/comments/{commentID}/like", COMMENT_LIKE_ROUTE)
            delete("/{id}/comments/{commentID}/like", COMMENT_UNLIKE_ROUTE)
            get("/{id}/comments/{commentID}/likes", COMMENT_LIKERS_ROUTE)
            put("/{id}/photo", PHOTO_ROUTE)
            delete("/{id}/photo", UNPHOTO_ROUTE)
            put("/{id}/caption", CAPTION_ROUTE)
        }
    }
}
