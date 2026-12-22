package features.feed

import api.Error
import api.suspendTransaction
import api.toEntity
import features.competition.Competitions
import features.competition.competitionsFor
import features.competition.goalsForCompetition
import features.competition.membersOf
import features.goals.GoalPeriod
import features.goals.METERS_PER_MILE
import features.habits.HabitColor
import integrations.AppleFitness
import integrations.ChessCom
import integrations.GitHub
import integrations.LeetCode
import integrations.LeetCodeSolve
import integrations.RepoCommits
import integrations.WorkoutProof
import integrations.WorkoutType
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.greaterEq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.SqlExpressionBuilder.isNull
import org.jetbrains.exposed.sql.SqlExpressionBuilder.less
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.compoundOr
import org.jetbrains.exposed.sql.exists
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.javatime.date
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import user.User
import user.Users
import user.displayColor
import user.findUserByID

/**
 * Sources that post whenever there's activity. The rest (steps, sleep, screen time) accumulate or
 * arrive as one daily total, so they only post when a goal is met.
 */
/**
 * The sources every released app can draw a card for. An app that doesn't say which it knows gets
 * only these, since a card for a source it has never heard of would break its feed; newer apps
 * list theirs, so a source added after this just needs adding there.
 */
internal val LEGACY_FEED_SOURCES =
    setOf("github", "leetcode", "apple_fitness", "apple_steps", "apple_sleep", "screen_time")

internal val ACTIVITY_SOURCES =
    setOf(GitHub.name, LeetCode.name, ChessCom.name, AppleFitness.name)

/** The source of an update someone wrote themselves, rather than one their data posted. */
const val STATUS_SOURCE = "status"

/** One card: a person's day on a source, or a single workout. */
object FeedPosts : Table("feed_posts") {
    val id = uuid("id").clientDefault { UUID.randomUUID() }
    val actorID = uuid("actor_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val integration = varchar("integration", 32)

    /**
     * What makes the card unique for its actor: `github:2026-11-05` or `workout:<id>`. Uses the
     * local date rather than a start-of-day instant, so a timezone change can't duplicate a card.
     */
    val postKey = varchar("post_key", 64)

    /** The actor's local calendar date the card is about. */
    val day = date("day")

    /** JSON-encoded [FeedDetail]. */
    val detail = text("detail")

    /** When the card's activity first happened; compared against join dates. */
    val createdAt = long("created_at")

    /** When the card last gained something new. The feed sorts by this, so a growing card rises. */
    val lastActivityAt = long("last_activity_at")

    /**
     * For a written update, the one competition it was posted to: only its members see it. Null
     * for one posted to the author's own feed, which everyone they share a competition with sees,
     * and for every card their data posts.
     */
    val competitionID =
        uuid("competition_id")
            .references(Competitions.id, onDelete = ReferenceOption.CASCADE)
            .nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("feed_posts_actor_key", actorID, postKey)
        index("feed_posts_actor_activity", false, actorID, lastActivityAt)
    }
}

/** A goal's standing as of a card, shown on it as a chip. */
object FeedPostGoals : Table("feed_post_goals") {
    val postID = uuid("post_id").references(FeedPosts.id, onDelete = ReferenceOption.CASCADE).index()

    /** The competition the goal belongs to; null for a personal goal, which only its owner sees. */
    val competitionID =
        uuid("competition_id")
            .references(Competitions.id, onDelete = ReferenceOption.CASCADE)
            .nullable()

    val metric = varchar("metric", 32)
    val period = enumerationByName("period", 16, GoalPeriod::class)
    val target = long("target")
    val value = long("value")
    val met = bool("met")
}

/**
 * Who a written update mentions, by `@username` in its text: kept by ID, as with
 * [FeedCommentMentions], so a mention still points at the same person after they change their
 * name. It goes with the update or the person.
 */
object FeedPostMentions : Table("feed_post_mentions") {
    val postID = uuid("post_id").references(FeedPosts.id, onDelete = ReferenceOption.CASCADE)
    val userID = uuid("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)

    override val primaryKey = PrimaryKey(postID, userID)
}

/**
 * A heart on a card. Unliking clears [active] rather than deleting the row, so that liking again
 * can tell it isn't the first time and doesn't send another push.
 */
object FeedLikes : Table("feed_likes") {
    val postID = uuid("post_id").references(FeedPosts.id, onDelete = ReferenceOption.CASCADE)
    val userID = uuid("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val active = bool("active").default(true)
    val createdAt = long("created_at")

    override val primaryKey = PrimaryKey(postID, userID)
}

/** What a card says. One subclass per source; the discriminator is the source's name. */
@Serializable
sealed class FeedDetail {
    /** This detail without the specifics, for someone who has turned feed details off. */
    open fun totalsOnly(): FeedDetail = this

    /** What counts as news on the card: a change here moves it up the feed. */
    open fun news(): FeedDetail = this

    /** A short description, for the like notification. */
    abstract fun summary(): String
}

/**
 * @param repos The busiest public repos.
 * @param otherCommits Commits not named in [repos] or counted in [privateCommits]: quieter repos,
 *   private ones the search could see, and anything past the search's page size.
 * @param privateCommits Private work known only as a count from the contribution graph.
 */
@Serializable
@SerialName("github")
data class GitHubDetail(
    val commits: Long,
    val repos: List<RepoCommits>,
    val otherCommits: Long,
    val privateCommits: Long = 0,
) : FeedDetail() {
    override fun totalsOnly() = copy(repos = emptyList(), otherCommits = commits, privateCommits = 0)

    override fun summary() = plural(commits, "commit")
}

/**
 * @param solves The first few problems solved.
 * @param otherSolved Problems not named in [solves].
 */
@Serializable
@SerialName("leetcode")
data class LeetCodeDetail(
    val solved: Long,
    val solves: List<LeetCodeSolve>,
    val otherSolved: Long,
) : FeedDetail() {
    override fun totalsOnly() = copy(solves = emptyList(), otherSolved = solved)

    override fun summary() = "${plural(solved, "problem")} solved"
}

/** A day's games. [losses] is what's left of [games] after [wins] and [draws]. */
@Serializable
@SerialName("chess_com")
data class ChessDetail(val games: Long, val wins: Long, val draws: Long, val losses: Long) :
    FeedDetail() {
    override fun summary() = "${plural(games, "game")} of chess"
}

/**
 * The first three are null when the actor has turned details off: the card just says they worked
 * out. [manual] stays either way. It counts the same, but it's how competitors can tell the
 * difference, so it isn't one of the details a person can hide. Nor is the proof: a manual
 * workout's [photoID], and what a recorded one's [proof] says about it. The [caption] is what they
 * chose to write on the card, so it shows too.
 */
@Serializable
@SerialName("apple_fitness")
data class WorkoutDetail(
    val workoutType: WorkoutType?,
    val durationMin: Long?,
    val calories: Long?,
    val manual: Boolean = false,
    val photoID: String? = null,
    val proof: WorkoutProof? = null,
    val caption: String? = null,
) : FeedDetail() {
    override fun totalsOnly() = WorkoutDetail(null, null, null, manual, photoID, proof, caption)

    /** Proof turning up later, a photo being taken down, or a caption changing isn't news. */
    override fun news() = copy(photoID = null, proof = null, caption = null)

    override fun summary() = "workout"
}

@Serializable
@SerialName("apple_steps")
data class StepsDetail(val steps: Long) : FeedDetail() {
    override fun summary() = plural(steps, "step")
}

/**
 * A day's distance on foot. The server doesn't know which unit the reader thinks in, so its own
 * wording gives both; the app shows the one the goal was set in.
 */
@Serializable
@SerialName("apple_distance")
data class DistanceDetail(val meters: Long) : FeedDetail() {
    override fun summary() =
        "%.1f km (%.1f mi)".format(Locale.US, meters / 1000.0, meters / METERS_PER_MILE)
}

@Serializable
@SerialName("apple_sleep")
data class SleepDetail(val minutes: Long) : FeedDetail() {
    override fun summary() = "${duration(minutes)} of sleep"
}

@Serializable
@SerialName("screen_time")
data class ScreenTimeDetail(val minutes: Long) : FeedDetail() {
    override fun summary() = "${duration(minutes)} of screen time"
}

/**
 * An update someone wrote: some [text], some photos, or both. [photoIDs] are under
 * [user.ImageKind.POST], in the order they were added. The card's audience is
 * [FeedPosts.competitionID], not part of this.
 */
@Serializable
@SerialName(STATUS_SOURCE)
data class StatusDetail(val text: String = "", val photoIDs: List<String> = emptyList()) :
    FeedDetail() {
    override fun summary(): String {
        if (text.isEmpty()) return if (photoIDs.size == 1) "a photo" else "${photoIDs.size} photos"
        val line = text.replace('\n', ' ')
        return "“${if (line.length > 120) line.take(119).trimEnd() + "…" else line}”"
    }
}

private fun plural(count: Long, noun: String) = "$count $noun${if (count == 1L) "" else "s"}"

private fun duration(minutes: Long) =
    if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"

internal val feedJson = Json { ignoreUnknownKeys = true }

/** Who a card is by. [avatarVersion] is null if they have no profile picture. */
@Serializable
data class FeedActor(
    val userID: String,
    val username: String,
    val color: HabitColor,
    val avatarVersion: Long? = null,
)

/** A goal's standing on a card. The competition fields are null for the viewer's own personal goal. */
@Serializable
data class FeedGoalChip(
    val competitionID: String?,
    val competitionName: String?,
    val metric: String,
    val period: GoalPeriod,
    val target: Long,
    val value: Long,
    val met: Boolean,
    /** The competition's emoji, or null for its first letter (or for a personal goal). */
    val competitionIcon: String? = null,
    /** For the competition's picture's URL, shown in place of its emoji; null if there's none. */
    val competitionPictureVersion: Long? = null,
)

/** The competition a written update was posted to. */
@Serializable
data class FeedCompetition(
    val id: String,
    val name: String,
    val icon: String? = null,
    val pictureVersion: Long? = null,
)

/** A card as one viewer sees it. */
@Serializable
data class FeedPostView(
    val id: String,
    val actor: FeedActor,
    val integration: String,
    /** The actor's local date, `YYYY-MM-DD`. */
    val day: String,
    val lastActivityAt: Long,
    val detail: FeedDetail,
    val goals: List<FeedGoalChip>,
    val likeCount: Long,
    val likedByMe: Boolean,
    /** How many comments [viewer] can see on it. */
    val commentCount: Long = 0,
    /** The latest few of them, oldest first, to show under the card. */
    val comments: List<FeedComment> = emptyList(),
    /**
     * For a written update posted to one competition, that competition; null for one posted to
     * the author's own feed, for any other card, and when [viewer] has since left it.
     */
    val competition: FeedCompetition? = null,
    /**
     * Who a written update's `@username`s name, of those [viewer] can see, in the order they
     * appear; anyone else named in it is just text.
     */
    val mentions: List<FeedActor> = emptyList(),
)

/** A page of the feed. Pass [nextCursor] as `before` for the next; null means that's everything. */
@Serializable data class FeedResponse(val posts: List<FeedPostView>, val nextCursor: String?)

/** A card's likes after liking or unliking it. */
@Serializable data class FeedLikeResponse(val likeCount: Long, val likedByMe: Boolean)

/** A competition [viewer] is in, as far as the feed cares. */
private class SharedCompetition(
    val id: UUID,
    val name: String,
    val icon: String?,
    val pictureVersion: Long?,
    val joinedAt: Map<UUID, Long>,
    val goalKeys: Set<Triple<String, String, GoalPeriod>>,
) {
    val integrations = goalKeys.map { it.first }.toSet()
}

private suspend fun sharedCompetitions(viewer: UUID): List<SharedCompetition> =
    competitionsFor(viewer).map { competition ->
        SharedCompetition(
            id = competition.id,
            name = competition.name,
            icon = competition.icon,
            pictureVersion = competition.pictureVersion,
            joinedAt = membersOf(competition.id).associate { it.userID to it.joinedAt },
            goalKeys =
                goalsForCompetition(competition.id)
                    .map { Triple(it.integration, it.metric, it.period) }
                    .toSet(),
        )
    }

/**
 * Which cards [viewer] may see: their own, and for each competition they share with the actor,
 * from after both of them joined, a card on a source that competition has a goal on, and the
 * updates the actor wrote to their own feed or to that competition. A source that only posts on a
 * met goal also needs one of that competition's goals to be met on the card, so a card earned by a
 * private goal doesn't reach them. Evaluated on read so that leaving a competition stops sharing
 * with it straight away.
 */
private fun visibleTo(viewer: UUID, competitions: List<SharedCompetition>): Op<Boolean> {
    val rules =
        competitions.flatMap { competition ->
            val viewerJoined = competition.joinedAt.getValue(viewer)
            val written =
                (FeedPosts.integration eq STATUS_SOURCE) and
                    (FeedPosts.competitionID.isNull() or (FeedPosts.competitionID eq competition.id))
            competition.joinedAt
                .filterKeys { it != viewer }
                .map { (actor, actorJoined) ->
                    val shared =
                        if (competition.integrations.isEmpty()) written
                        else {
                            val earned =
                                exists(
                                    FeedPostGoals.selectAll().where {
                                        (FeedPostGoals.postID eq FeedPosts.id) and
                                            (FeedPostGoals.competitionID eq competition.id) and
                                            (FeedPostGoals.met eq true)
                                    }
                                )
                            written or
                                ((FeedPosts.integration inList competition.integrations) and
                                    ((FeedPosts.integration inList ACTIVITY_SOURCES) or earned))
                        }
                    (FeedPosts.actorID eq actor) and
                        (FeedPosts.createdAt greaterEq maxOf(viewerJoined, actorJoined)) and
                        shared
                }
        }
    return (rules + (FeedPosts.actorID eq viewer)).compoundOr()
}

/**
 * Since when [viewer] may see [actor]'s personal goals on their profile: from when they first
 * shared a competition, if [actor] shows their personal goals there. Null if they may not, or
 * [actor] is [viewer], who sees all their own cards anyway.
 */
private fun personalGoalsSince(
    viewer: UUID,
    actor: User,
    competitions: List<SharedCompetition>,
): Long? {
    if (actor.id == viewer || !actor.profileGoals) return null
    return competitions
        .filter { actor.id in it.joinedAt }
        .minOfOrNull { maxOf(it.joinedAt.getValue(viewer), it.joinedAt.getValue(actor.id)) }
}

/**
 * Which of [actor]'s cards [viewer] may see: what their feed shows of them, and from [personalSince]
 * on, the cards [actor]'s personal goals earned. With no [actor], [viewer]'s whole feed.
 */
private fun visibleCondition(
    viewer: UUID,
    competitions: List<SharedCompetition>,
    actor: UUID?,
    personalSince: Long?,
): Op<Boolean> {
    var condition = visibleTo(viewer, competitions)
    if (actor == null) return condition
    if (personalSince != null) {
        val personal =
            exists(
                FeedPostGoals.selectAll().where {
                    (FeedPostGoals.postID eq FeedPosts.id) and FeedPostGoals.competitionID.isNull()
                }
            )
        condition = condition or ((FeedPosts.createdAt greaterEq personalSince) and personal)
    }
    return (FeedPosts.actorID eq actor) and condition
}

/** Everyone whose comments [viewer] may see: themselves and the people they share a competition with. */
private fun peopleSeenBy(viewer: UUID, competitions: List<SharedCompetition>): Set<UUID> =
    competitions.flatMap { it.joinedAt.keys }.toSet() + viewer

/** Who made the card [postID], or null if there's no such card. */
private suspend fun actorOf(postID: UUID): UUID? = suspendTransaction {
    FeedPosts.select(FeedPosts.actorID)
        .where { FeedPosts.id eq postID }
        .firstOrNull()
        ?.get(FeedPosts.actorID)
}

/**
 * One page of [viewer]'s feed, newest activity first. With [actor], only that person's cards, for
 * their profile: what [viewer]'s feed would show of them, and if they show their personal goals on
 * their profile, the cards those goals earned too, with the goals on them. With [postID], just that
 * card, if [viewer] could see it on its actor's profile.
 */
suspend fun feedFor(
    viewer: UUID,
    before: FeedCursor?,
    limit: Int,
    sources: Set<String>? = null,
    actor: UUID? = null,
    postID: UUID? = null,
): FeedResponse {
    val actor = actor ?: postID?.let { actorOf(it) ?: return FeedResponse(emptyList(), null) }
    val competitions = sharedCompetitions(viewer)
    val personalSince =
        actor?.let { findUserByID(it) }?.let { personalGoalsSince(viewer, it, competitions) }
    val seen = peopleSeenBy(viewer, competitions)
    return suspendTransaction {
        var condition = visibleCondition(viewer, competitions, actor, personalSince)
        if (postID != null) condition = condition and (FeedPosts.id eq postID)
        // Only the sources the asking app can draw a card for; null is all of them.
        if (sources != null) condition = condition and (FeedPosts.integration inList sources)
        if (before != null) {
            condition =
                condition and
                    ((FeedPosts.lastActivityAt less before.lastActivityAt) or
                        ((FeedPosts.lastActivityAt eq before.lastActivityAt) and
                            (FeedPosts.id less before.id)))
        }
        val rows =
            FeedPosts.selectAll()
                .where { condition }
                .orderBy(FeedPosts.lastActivityAt to SortOrder.DESC, FeedPosts.id to SortOrder.DESC)
                .limit(limit + 1)
                .toList()
        val page = rows.take(limit)
        val ids = page.map { it[FeedPosts.id] }
        val mentions =
            FeedPostMentions.selectAll()
                .where { FeedPostMentions.postID inList ids }
                .groupBy({ it[FeedPostMentions.postID] }) { it[FeedPostMentions.userID] }

        val users =
            Users.selectAll()
                .where {
                    Users.id inList
                        (page.map { it[FeedPosts.actorID] } + mentions.values.flatten()).distinct()
                }
                .map { it.toEntity<User>() }
                .associateBy { it.id }
        val chips =
            FeedPostGoals.selectAll().where { FeedPostGoals.postID inList ids }.groupBy(
                { it[FeedPostGoals.postID] }
            ) {
                it
            }
        val likes =
            FeedLikes.selectAll()
                .where { (FeedLikes.postID inList ids) and (FeedLikes.active eq true) }
                .groupBy({ it[FeedLikes.postID] }) { it[FeedLikes.userID] }
        val actors = page.associate { it[FeedPosts.id] to it[FeedPosts.actorID] }
        val comments = commentsOn(ids, seen, viewer, actors)

        FeedResponse(
            posts =
                page.map { row ->
                    val id = row[FeedPosts.id]
                    val actor = users.getValue(row[FeedPosts.actorID])
                    val integration = row[FeedPosts.integration]
                    val mine = actor.id == viewer
                    val detail =
                        feedJson.decodeFromString(FeedDetail.serializer(), row[FeedPosts.detail])
                    val shared = competitions.filter { actor.id in it.joinedAt }

                    FeedPostView(
                        id = id.toString(),
                        actor =
                            FeedActor(
                                actor.id.toString(),
                                actor.username,
                                actor.displayColor,
                                actor.avatarVersion,
                            ),
                        integration = integration,
                        day = row[FeedPosts.day].toString(),
                        lastActivityAt = row[FeedPosts.lastActivityAt],
                        detail = if (mine || actor.feedDetails) detail else detail.totalsOnly(),
                        goals =
                            chips[id].orEmpty().mapNotNull { chip ->
                                val competitionID = chip[FeedPostGoals.competitionID]
                                val competition = shared.find { it.id == competitionID }
                                val key =
                                    Triple(
                                        integration,
                                        chip[FeedPostGoals.metric],
                                        chip[FeedPostGoals.period],
                                    )
                                val visible =
                                    if (competitionID == null) mine || personalSince != null
                                    else competition != null && key in competition.goalKeys
                                if (!visible) return@mapNotNull null
                                FeedGoalChip(
                                    competitionID = competition?.id?.toString(),
                                    competitionName = competition?.name,
                                    metric = chip[FeedPostGoals.metric],
                                    period = chip[FeedPostGoals.period],
                                    target = chip[FeedPostGoals.target],
                                    value = chip[FeedPostGoals.value],
                                    met = chip[FeedPostGoals.met],
                                    competitionIcon = competition?.icon,
                                    competitionPictureVersion = competition?.pictureVersion,
                                )
                            },
                        likeCount = likes[id].orEmpty().size.toLong(),
                        likedByMe = viewer in likes[id].orEmpty(),
                        commentCount = comments[id].orEmpty().size.toLong(),
                        comments = comments[id].orEmpty().takeLast(PREVIEW_COMMENTS),
                        competition =
                            row[FeedPosts.competitionID]?.let { posted ->
                                competitions.find { it.id == posted }?.let {
                                    FeedCompetition(it.id.toString(), it.name, it.icon, it.pictureVersion)
                                }
                            },
                        mentions =
                            mentions[id].orEmpty()
                                // As with comments, someone the viewer can't see stays plain text.
                                .filter { it in seen || it == actor.id }
                                .mapNotNull { users[it] }
                                .map { FeedActor(it.id.toString(), it.username, it.displayColor, it.avatarVersion) }
                                .sortedBy {
                                    mentionedHandles((detail as? StatusDetail)?.text.orEmpty())
                                        .indexOf(it.username.lowercase())
                                },
                    )
                },
            nextCursor =
                if (rows.size > limit) {
                    page.last().let { FeedCursor(it[FeedPosts.lastActivityAt], it[FeedPosts.id]) }
                        .encode()
                } else null,
        )
    }
}

/** A position in the feed: everything older than this card comes next. */
data class FeedCursor(val lastActivityAt: Long, val id: UUID) {
    fun encode() = "${lastActivityAt}_$id"

    companion object {
        /** Null if [raw] isn't a cursor from [encode]. */
        fun parse(raw: String): FeedCursor? {
            val at = raw.substringBefore('_').toLongOrNull() ?: return null
            val id = runCatching { UUID.fromString(raw.substringAfter('_')) }.getOrNull()
            return id?.let { FeedCursor(at, it) }
        }
    }
}

/** The result of [likePost]. [firstLike] is whether this person has never liked the card before. */
data class LikeResult(
    val likes: FeedLikeResponse,
    val firstLike: Boolean,
    val actorID: UUID,
    val detail: FeedDetail,
)

internal fun notVisible(): Nothing = throw Error("That post does not exist.", 404)

/** [viewer] and everyone they share a competition with: whose comments they may see. */
internal suspend fun seenBy(viewer: UUID): Set<UUID> = peopleSeenBy(viewer, sharedCompetitions(viewer))

/**
 * The post's actor and detail if [viewer] may see it, on the feed or on its actor's profile;
 * otherwise a 404, whether it exists or not.
 */
internal suspend fun requireVisible(viewer: UUID, postID: UUID): Pair<UUID, FeedDetail> {
    val actor = actorOf(postID) ?: notVisible()
    val competitions = sharedCompetitions(viewer)
    val personalSince = findUserByID(actor)?.let { personalGoalsSince(viewer, it, competitions) }
    return suspendTransaction {
        FeedPosts.selectAll()
            .where {
                (FeedPosts.id eq postID) and
                    visibleCondition(viewer, competitions, actor, personalSince)
            }
            .limit(1)
            .firstOrNull()
            ?.let {
                it[FeedPosts.actorID] to
                    feedJson.decodeFromString(FeedDetail.serializer(), it[FeedPosts.detail])
            }
    } ?: notVisible()
}

private fun likesOn(postID: UUID, viewer: UUID): FeedLikeResponse {
    val likers =
        FeedLikes.selectAll()
            .where { (FeedLikes.postID eq postID) and (FeedLikes.active eq true) }
            .map { it[FeedLikes.userID] }
    return FeedLikeResponse(likers.size.toLong(), viewer in likers)
}

/** Heart a card. Idempotent. Hearts are for other people's cards, so your own is rejected. */
suspend fun likePost(viewer: UUID, postID: UUID): LikeResult {
    val (actor, detail) = requireVisible(viewer, postID)
    if (actor == viewer) Error.text("You can't like your own update.")
    return suspendTransaction {
        val updated =
            FeedLikes.update({ (FeedLikes.postID eq postID) and (FeedLikes.userID eq viewer) }) {
                it[FeedLikes.active] = true
            }
        if (updated == 0) {
            FeedLikes.insert {
                it[FeedLikes.postID] = postID
                it[FeedLikes.userID] = viewer
                it[FeedLikes.active] = true
                it[FeedLikes.createdAt] = System.currentTimeMillis()
            }
        }
        LikeResult(likesOn(postID, viewer), firstLike = updated == 0, actor, detail)
    }
}

/** Take back a heart. Idempotent. */
suspend fun unlikePost(viewer: UUID, postID: UUID): FeedLikeResponse {
    requireVisible(viewer, postID)
    return suspendTransaction {
        FeedLikes.update({ (FeedLikes.postID eq postID) and (FeedLikes.userID eq viewer) }) {
            it[FeedLikes.active] = false
        }
        likesOn(postID, viewer)
    }
}
