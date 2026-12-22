package features.feed

import api.Error
import api.suspendTransaction
import integrations.AppleFitnessWorkouts
import integrations.MAX_CAPTION
import java.util.UUID
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update

/** [text] as a workout's caption is stored: tidied, or null if nothing's left. A 400 if it's too long. */
fun normalizeCaption(text: String?): String? {
    val tidy = tidyText(text.orEmpty())
    if (tidy.length > MAX_CAPTION) Error.text("captions must be at most $MAX_CAPTION characters")
    return tidy.takeIf { it.isNotEmpty() }
}

/**
 * Put [caption] on the workout whose card is [postID], or clear it when null. The card is changed
 * along with the workout, rather than republished, since publishing only reaches recent workouts.
 * It isn't news, so the card doesn't rise. With [owner], only if the card is theirs. Returns
 * whether there was such a card.
 */
suspend fun setWorkoutCaption(postID: UUID, caption: String?, owner: UUID? = null): Boolean =
    suspendTransaction {
        val post =
            FeedPosts.selectAll().where { FeedPosts.id eq postID }.limit(1).firstOrNull()
                ?: return@suspendTransaction false
        if (owner != null && post[FeedPosts.actorID] != owner) return@suspendTransaction false
        val workoutID = workoutOfKey(post[FeedPosts.postKey]) ?: return@suspendTransaction false
        val detail = workoutDetailOf(post[FeedPosts.detail]) ?: return@suspendTransaction false

        AppleFitnessWorkouts.update({ AppleFitnessWorkouts.id eq workoutID }) {
            it[AppleFitnessWorkouts.caption] = caption
        }
        FeedPosts.update({ FeedPosts.id eq postID }) {
            it[FeedPosts.detail] =
                feedJson.encodeToString(FeedDetail.serializer(), detail.copy(caption = caption))
        }
        true
    }

/**
 * The captions now on those of [postIDs] that are workout cards with one, for moderators. Call it in
 * a transaction.
 */
fun workoutCaptions(postIDs: List<UUID>): Map<UUID, String> {
    if (postIDs.isEmpty()) return emptyMap()
    return FeedPosts.selectAll()
        .where { FeedPosts.id inList postIDs }
        .mapNotNull { row ->
            workoutDetailOf(row[FeedPosts.detail])?.caption?.let { row[FeedPosts.id] to it }
        }
        .toMap()
}

/** A stored card's [detail], if it's a workout's. */
internal fun workoutDetailOf(detail: String): WorkoutDetail? =
    runCatching { feedJson.decodeFromString(FeedDetail.serializer(), detail) }.getOrNull() as? WorkoutDetail
