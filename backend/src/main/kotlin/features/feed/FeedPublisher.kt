package features.feed

import api.suspendTransaction
import features.competition.competitionsFor
import features.competition.goalsForCompetition
import features.goals.GoalDefinition
import features.goals.GoalDirection
import features.goals.GoalPeriod
import features.goals.countsWorkout
import features.goals.currentWindow
import features.goals.direction
import features.goals.goalsFor
import features.goals.isMet
import features.goals.metricByDay
import features.goals.sumInRange
import integrations.AppleDistance
import integrations.AppleDistanceTable
import integrations.AppleFitness
import integrations.AppleFitnessWorkouts
import integrations.AppleSleep
import integrations.AppleSleepTable
import integrations.AppleSteps
import integrations.AppleStepsTable
import integrations.ChessCom
import integrations.ChessComTable
import integrations.GitHub
import integrations.GitHubTable
import integrations.LeetCode
import integrations.LeetCodeSolve
import integrations.LeetCodeTable
import integrations.RepoCommits
import integrations.ScreenTime
import integrations.WorkoutSource
import integrations.workoutProof
import integrations.ScreenTimeTable
import integrations.api.IntegrationTable
import io.ktor.util.logging.KtorSimpleLogger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.jetbrains.exposed.sql.Op
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.batchInsert
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import user.zoneOf

private val log = KtorSimpleLogger("FeedPublisher")

/** A workout older than this doesn't post, so importing years of history can't flood the feed. */
private const val WORKOUT_LOOKBACK_MS = 48L * 60 * 60 * 1000

/** How many repos or problems a card names before summing up the rest. */
private const val NAMED_ITEMS = 3

/**
 * Bring [userID]'s cards up to date after their data changed. A failure is only logged: the feed
 * must never break the sync that triggered it, and the next sync catches up.
 */
suspend fun publishFeed(userID: UUID, now: Long = System.currentTimeMillis()) {
    runCatching { syncFeedPosts(userID, now) }
        .onFailure { log.warn("feed publish failed: user=$userID", it) }
}

/** A goal, and the competition it's from; null means it's personal. */
private data class FeedGoal(val competitionID: UUID?, val definition: GoalDefinition)

/** A goal's standing on a card, and whether this card is where it was reached. */
private data class Chip(
    val goal: FeedGoal,
    val value: Long,
    val met: Boolean,
    val reachedOnThisDay: Boolean,
)

private data class Draft(
    val integration: String,
    val key: String,
    val day: LocalDate,
    val detail: FeedDetail,
    val happenedAt: Long,
    val chips: List<Chip>,
)

/**
 * Create, update or remove [userID]'s cards so they match their current data. Idempotent. Today and
 * yesterday are both checked because sleep and LeetCode data can arrive after the day it's for.
 * A source without a goal doesn't post, and its existing cards are left as they are.
 */
suspend fun syncFeedPosts(userID: UUID, now: Long = System.currentTimeMillis()) {
    val goals = feedGoalsOf(userID)
    if (goals.isEmpty()) return

    val zone = zoneOf(userID)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val evaluator = GoalEvaluator(userID, zone, now)
    val drafts = mutableListOf<Draft>()
    val retracted = mutableListOf<String>()

    for ((integration, sourceGoals) in goals.groupBy { it.definition.integration }) {
        if (integration == AppleFitness.name) {
            drafts += workoutDrafts(userID, sourceGoals, zone, now)
            continue
        }
        for (day in listOf(today, today.minusDays(1))) {
            val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
            // No row means no data: not a zero, which would pass a limit goal.
            val detail = dayDetail(integration, userID, dayStart) ?: continue
            val chips = sourceGoals.map { evaluator.chip(it, day) }
            val key = "$integration:$day"
            val earned =
                if (integration in ACTIVITY_SOURCES) detail.hasActivity()
                else chips.any { it.reachedOnThisDay }
            if (earned) {
                // A finished day that only just turned up (late sleep data) dates from its end.
                val happenedAt = minOf(now, day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
                drafts += Draft(integration, key, day, detail, happenedAt, chips)
            } else {
                retracted += key
            }
        }
    }
    save(userID, drafts, retracted, now)
}

private fun FeedDetail.hasActivity(): Boolean =
    when (this) {
        is GitHubDetail -> commits > 0
        is LeetCodeDetail -> solved > 0
        is ChessDetail -> games > 0
        else -> true
    }

private suspend fun feedGoalsOf(userID: UUID): List<FeedGoal> =
    goalsFor(userID).map { FeedGoal(null, it) } +
        competitionsFor(userID).flatMap { competition ->
            goalsForCompetition(competition.id).map { FeedGoal(competition.id, it) }
        }

/** The card's content for one day of a source, or null if there's no data for that day. */
private suspend fun dayDetail(integration: String, userID: UUID, dayStart: Long): FeedDetail? {
    fun IntegrationTable.dayRow(): ResultRow? =
        selectAll().where { (this@dayRow.userID eq userID) and (date eq dayStart) }.firstOrNull()

    return suspendTransaction {
        when (integration) {
            GitHub.name -> GitHubTable.dayRow()?.let { githubDetail(it) }
            LeetCode.name -> LeetCodeTable.dayRow()?.let { leetCodeDetail(it) }
            ChessCom.name -> ChessComTable.dayRow()?.let { chessDetail(it) }
            AppleSteps.name -> AppleStepsTable.dayRow()?.let { StepsDetail(it[AppleStepsTable.steps]) }
            AppleDistance.name ->
                AppleDistanceTable.dayRow()?.let { DistanceDetail(it[AppleDistanceTable.meters]) }
            AppleSleep.name -> AppleSleepTable.dayRow()?.let { SleepDetail(it[AppleSleepTable.minutes]) }
            ScreenTime.name -> ScreenTimeTable.dayRow()?.let { ScreenTimeDetail(it[ScreenTimeTable.minutes]) }
            else -> null
        }
    }
}

private fun githubDetail(row: ResultRow): GitHubDetail {
    val commits = row[GitHubTable.commits]
    val named =
        row[GitHubTable.repos]
            ?.let { feedJson.decodeFromString<List<RepoCommits>>(it) }
            .orEmpty()
            .take(NAMED_ITEMS)
    val private = row[GitHubTable.privateCommits]
    val other = (commits - private - named.sumOf { it.commits }).coerceAtLeast(0)
    return GitHubDetail(commits, named, other, private)
}

private fun chessDetail(row: ResultRow): ChessDetail {
    val games = row[ChessComTable.games]
    val wins = row[ChessComTable.wins]
    val draws = row[ChessComTable.draws]
    return ChessDetail(games, wins, draws, (games - wins - draws).coerceAtLeast(0))
}

private fun leetCodeDetail(row: ResultRow): LeetCodeDetail {
    val solved = row[LeetCodeTable.easy] + row[LeetCodeTable.medium] + row[LeetCodeTable.hard]
    val named =
        row[LeetCodeTable.solves]
            ?.let { feedJson.decodeFromString<List<LeetCodeSolve>>(it) }
            .orEmpty()
            .take(NAMED_ITEMS)
    return LeetCodeDetail(solved, named, (solved - named.size).coerceAtLeast(0))
}

/**
 * One card per recent workout. Reads the workouts themselves rather than the daily rollup, so each
 * card's goals stand as of that workout: the morning's run stays 1/5 after the evening's lift.
 */
private suspend fun workoutDrafts(
    userID: UUID,
    goals: List<FeedGoal>,
    zone: ZoneId,
    now: Long,
): List<Draft> {
    val cutoff = now - WORKOUT_LOOKBACK_MS
    // Back to the start of the oldest card's week, which its weekly goals count from.
    val since = currentWindow(GoalPeriod.WEEKLY, cutoff, zone).first
    val history =
        suspendTransaction {
                AppleFitnessWorkouts.selectAll()
                    .where {
                        (AppleFitnessWorkouts.userID eq userID) and
                            (AppleFitnessWorkouts.happenedAt greaterEq since)
                    }
                    .toList()
            }
            // The ID settles a tie, so workouts at the same moment still number the same each sync.
            .sortedWith(
                compareBy(
                    { it[AppleFitnessWorkouts.happenedAt] },
                    { it[AppleFitnessWorkouts.id].toString() },
                )
            )

    return history.mapIndexedNotNull { index, row ->
        val happenedAt = row[AppleFitnessWorkouts.happenedAt]
        if (happenedAt < cutoff) return@mapIndexedNotNull null
        val upToThisOne = history.subList(0, index + 1)
        Draft(
            integration = AppleFitness.name,
            key = workoutKey(row[AppleFitnessWorkouts.id]),
            day = Instant.ofEpochMilli(happenedAt).atZone(zone).toLocalDate(),
            detail =
                WorkoutDetail(
                    row[AppleFitnessWorkouts.type],
                    row[AppleFitnessWorkouts.durationMin],
                    row[AppleFitnessWorkouts.calories],
                    manual = row[AppleFitnessWorkouts.entrySource] == WorkoutSource.MANUAL,
                    photoID = row[AppleFitnessWorkouts.photoID]?.toString(),
                    proof = row.workoutProof(),
                    caption = row[AppleFitnessWorkouts.caption],
                ),
            happenedAt = minOf(now, happenedAt),
            // A goal limited to other workout types has nothing to show on this one's card.
            chips =
                goals
                    .filter { it.definition.workoutTypes?.contains(row[AppleFitnessWorkouts.type]) != false }
                    .map { workoutChip(it, upToThisOne, happenedAt, zone) },
        )
    }
}

/** Where [goal] stood once the last of [upToThisOne], which happened at [happenedAt], was done. */
private fun workoutChip(
    goal: FeedGoal,
    upToThisOne: List<ResultRow>,
    happenedAt: Long,
    zone: ZoneId,
): Chip {
    val definition = goal.definition
    val windowStart = currentWindow(definition.period, happenedAt, zone).first
    // Only the workouts that count toward the goal (its types, its minimum), as its progress does.
    val inWindow =
        upToThisOne.filter {
            it[AppleFitnessWorkouts.happenedAt] >= windowStart &&
                definition.countsWorkout(it[AppleFitnessWorkouts.type], it[AppleFitnessWorkouts.durationMin])
        }
    val value =
        if (definition.metric == "calories") inWindow.sumOf { it[AppleFitnessWorkouts.calories] }
        else inWindow.size.toLong()
    val met = definition.isMet(value)
    return Chip(goal, value, met, met)
}

private const val WORKOUT_KEY = "workout:"

private fun workoutKey(workoutID: UUID) = "$WORKOUT_KEY$workoutID"

/** The workout on [userID]'s own card [postID]; null if the card isn't theirs or a workout's. */
suspend fun workoutOfPost(userID: UUID, postID: UUID): UUID? = suspendTransaction {
    FeedPosts.selectAll()
        .where { (FeedPosts.id eq postID) and (FeedPosts.actorID eq userID) }
        .limit(1)
        .firstOrNull()
        ?.get(FeedPosts.postKey)
        ?.let { workoutOfKey(it) }
}

/** The workout a card with this [postKey] is for; null if it isn't a workout's. */
internal fun workoutOfKey(postKey: String): UUID? =
    postKey
        .takeIf { it.startsWith(WORKOUT_KEY) }
        ?.let { runCatching { UUID.fromString(it.removePrefix(WORKOUT_KEY)) }.getOrNull() }

/** Works out where goals stood on a given day, reading each metric's window only once. */
private class GoalEvaluator(val userID: UUID, val zone: ZoneId, val now: Long) {
    private val windows = mutableMapOf<List<Any>, Map<Long, Long>>()

    suspend fun chip(goal: FeedGoal, day: LocalDate): Chip {
        val definition = goal.definition
        val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val (windowStart, windowEnd) = currentWindow(definition.period, dayStart, zone)
        val values =
            // Keyed on both ends: on a Monday, a day and its week start at the same moment.
            windows.getOrPut(listOf(definition.integration, definition.metric, windowStart, windowEnd)) {
                metricByDay(userID, definition, windowStart, windowEnd)
            }
        val value = values.sumInRange(windowStart, dayEnd)

        return when (definition.direction) {
            GoalDirection.AT_LEAST -> {
                val met = definition.isMet(value)
                val before = values.sumInRange(windowStart, dayStart)
                Chip(goal, value, met, met && !definition.isMet(before))
            }
            // A limit can still be broken until its window ends, so it isn't met before then. A
            // weekly limit is reached on the week's last day, only if that day has data; earlier
            // days in the week with no data count as zero, as they do on the goal's own card.
            GoalDirection.AT_MOST -> {
                val met = windowEnd <= now && dayEnd == windowEnd && definition.isMet(value)
                Chip(goal, value, met, met)
            }
        }
    }
}

/** Write [drafts] and remove [retracted], in one transaction so a card and its chips stay in step. */
private suspend fun save(
    userID: UUID,
    drafts: List<Draft>,
    retracted: List<String>,
    now: Long,
) {
    val photos = suspendTransaction {
        val photos =
            if (retracted.isEmpty()) emptyList()
            else deletePosts((FeedPosts.actorID eq userID) and (FeedPosts.postKey inList retracted))
        if (drafts.isNotEmpty()) saveDrafts(userID, drafts, now)
        photos
    }
    deleteFeedPhotos(photos)
}

/**
 * Delete the cards matching [condition], returning the photos on their comments, to take out of
 * storage once that's committed. Call inside a transaction.
 */
private fun deletePosts(condition: Op<Boolean>): List<UUID> {
    val photos = commentPhotosOn(condition)
    FeedPosts.deleteWhere { condition }
    return photos
}

/** Create or update a card for each of [drafts]. Call inside a transaction. */
private fun saveDrafts(userID: UUID, drafts: List<Draft>, now: Long) {

    val existing =
        FeedPosts.selectAll()
            .where { (FeedPosts.actorID eq userID) and (FeedPosts.postKey inList drafts.map { it.key }) }
            .associate { it[FeedPosts.postKey] to (it[FeedPosts.id] to it[FeedPosts.detail]) }

    for (draft in drafts) {
        val detail = feedJson.encodeToString(FeedDetail.serializer(), draft.detail)
        val current = existing[draft.key]
        val postID =
            if (current == null) {
                FeedPosts.insertIgnore {
                    it[FeedPosts.actorID] = userID
                    it[FeedPosts.integration] = draft.integration
                    it[FeedPosts.postKey] = draft.key
                    it[FeedPosts.day] = draft.day
                    it[FeedPosts.detail] = detail
                    it[FeedPosts.createdAt] = draft.happenedAt
                    it[FeedPosts.lastActivityAt] = draft.happenedAt
                }
                // Read back rather than trust the insert: a concurrent sync may have won the race.
                FeedPosts.selectAll()
                    .where { (FeedPosts.actorID eq userID) and (FeedPosts.postKey eq draft.key) }
                    .single()[FeedPosts.id]
            } else {
                val (id, previous) = current
                // Only real news moves a card: a chip changing on its own doesn't, and nor does
                // proof turning up.
                if (previous != detail) {
                    val news =
                        runCatching {
                                feedJson.decodeFromString(FeedDetail.serializer(), previous).news()
                            }
                            .getOrNull() != draft.detail.news()
                    FeedPosts.update({ FeedPosts.id eq id }) {
                        it[FeedPosts.detail] = detail
                        if (news) it[FeedPosts.lastActivityAt] = now
                    }
                }
                id
            }

        FeedPostGoals.deleteWhere { it.run { FeedPostGoals.postID eq postID } }
        FeedPostGoals.batchInsert(draft.chips) { chip ->
            this[FeedPostGoals.postID] = postID
            this[FeedPostGoals.competitionID] = chip.goal.competitionID
            this[FeedPostGoals.metric] = chip.goal.definition.metric
            this[FeedPostGoals.period] = chip.goal.definition.period
            this[FeedPostGoals.target] = chip.goal.definition.target
            this[FeedPostGoals.value] = chip.value
            this[FeedPostGoals.met] = chip.met
        }
    }
}

/**
 * Show [photoID], or no photo when null, on the card of [userID]'s workout [workoutID]. The card is
 * changed directly, since publishing only reaches recent workouts and would leave an older one's
 * card pointing at a photo that's gone. It isn't news, so the card doesn't rise.
 */
suspend fun setWorkoutPostPhoto(userID: UUID, workoutID: UUID, photoID: UUID?) = suspendTransaction {
    val post =
        FeedPosts.selectAll()
            .where { (FeedPosts.actorID eq userID) and (FeedPosts.postKey eq workoutKey(workoutID)) }
            .limit(1)
            .firstOrNull() ?: return@suspendTransaction
    val detail = workoutDetailOf(post[FeedPosts.detail]) ?: return@suspendTransaction
    FeedPosts.update({ FeedPosts.id eq post[FeedPosts.id] }) {
        it[FeedPosts.detail] =
            feedJson.encodeToString(FeedDetail.serializer(), detail.copy(photoID = photoID?.toString()))
    }
}

/** Remove a deleted workout's card, along with its likes and comments. */
suspend fun deleteWorkoutPost(userID: UUID, workoutID: UUID) {
    val photos = suspendTransaction {
        deletePosts((FeedPosts.actorID eq userID) and (FeedPosts.postKey eq workoutKey(workoutID)))
    }
    deleteFeedPhotos(photos)
}
