package features.moderation

import api.suspendTransaction
import features.competition.CompetitionMembers
import features.competition.Competitions
import features.feed.FeedLikes
import features.feed.FeedPosts
import features.goals.Goals
import features.habits.HabitCheckins
import features.habits.Habits
import integrations.api.UserIntegrations
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.serialization.Serializable
import notifications.PushDevices
import org.jetbrains.exposed.sql.Column
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.countDistinct
import org.jetbrains.exposed.sql.max
import org.jetbrains.exposed.sql.selectAll
import user.RefreshTokens
import user.Users

/** How many people (or things) have a [name]: an integration, or a platform. */
@Serializable data class CountEntry(val name: String, val count: Long)

/**
 * People counts. "Active" means they used the app or website within the window; see [lastActive].
 */
@Serializable
data class UserStats(
    val total: Long,
    val new7d: Long,
    val new30d: Long,
    val active1d: Long,
    val active7d: Long,
    val active30d: Long,
)

/** Totals of what people have made. */
@Serializable
data class ContentStats(
    val goals: Long,
    val habits: Long,
    val checkins: Long,
    val checkins7d: Long,
    val competitions: Long,
    val competitionMembers: Long,
    val feedPosts: Long,
    val feedLikes: Long,
)

/** Someone in the recently active list. */
@Serializable
data class ActiveUser(
    val userID: String,
    val username: String,
    val lastActiveAt: Long? = null,
    val createdAt: Long,
    val isAdmin: Boolean,
    val avatarVersion: Long? = null,
)

/**
 * The numbers on the admin overview.
 *
 * @param integrations People with each integration connected, most first.
 * @param platforms People with push set up on each platform, which tells phones apart; people who
 *   never allowed notifications aren't counted.
 * @param recentlyActive The most recently active people, most recent first.
 */
@Serializable
data class AdminStats(
    val generatedAt: Long,
    val users: UserStats,
    val content: ContentStats,
    val integrations: List<CountEntry>,
    val platforms: List<CountEntry>,
    val openReports: Long,
    val recentlyActive: List<ActiveUser>,
)

private const val DAY_MS = 24L * 60 * 60 * 1000

/** How many people [AdminStats.recentlyActive] lists. */
private const val RECENT_LIMIT = 20

/** Count the rows of [table]. */
private fun total(table: Table): Long = table.selectAll().count()

/**
 * When each person was last active: [Users.lastActiveAt], or for those not seen since it was added,
 * when their session last refreshed (each refresh issues a new token), or else when they signed up.
 */
private fun lastActive(): Map<UUID, Long> {
    val refreshed = RefreshTokens.createdAt.max()
    val lastRefresh =
        RefreshTokens.select(RefreshTokens.userID, refreshed)
            .groupBy(RefreshTokens.userID)
            .associate { it[RefreshTokens.userID] to it[refreshed] }
    return Users.select(Users.id, Users.lastActiveAt, Users.createdAt).associate {
        val id = it[Users.id]
        id to listOfNotNull(it[Users.lastActiveAt], lastRefresh[id], it[Users.createdAt]).max()
    }
}

/** Count of distinct people per [name] column value in [table], most first. */
private fun peoplePer(table: Table, name: Column<String>, user: Column<UUID>): List<CountEntry> {
    val people = user.countDistinct()
    return table.select(name, people)
        .groupBy(name)
        .map { CountEntry(it[name], it[people]) }
        .sortedWith(compareByDescending<CountEntry> { it.count }.thenBy { it.name })
}

suspend fun adminStats(now: Long = System.currentTimeMillis()): AdminStats = suspendTransaction {
    val active = lastActive()
    fun activeWithin(ms: Long) = active.values.count { now - it < ms }.toLong()

    val created = Users.select(Users.createdAt).map { it[Users.createdAt] }
    fun newWithin(ms: Long) = created.count { now - it < ms }.toLong()

    val weekAgo = LocalDate.now(ZoneOffset.UTC).minusDays(6)

    val platforms = run {
        val people = PushDevices.userID.countDistinct()
        PushDevices.select(PushDevices.platform, people)
            .groupBy(PushDevices.platform)
            .map { CountEntry(it[PushDevices.platform].name, it[people]) }
            .sortedByDescending { it.count }
    }

    val recentIDs =
        active.entries.sortedByDescending { it.value }.take(RECENT_LIMIT).map { it.key }
    val recent =
        if (recentIDs.isEmpty()) emptyList()
        else
            Users.select(
                    Users.id,
                    Users.username,
                    Users.createdAt,
                    Users.isAdmin,
                    Users.avatarVersion,
                )
                .where { Users.id inList recentIDs }
                .map {
                    ActiveUser(
                        userID = it[Users.id].toString(),
                        username = it[Users.username],
                        lastActiveAt = active[it[Users.id]],
                        createdAt = it[Users.createdAt],
                        isAdmin = it[Users.isAdmin],
                        avatarVersion = it[Users.avatarVersion],
                    )
                }
                .sortedByDescending { it.lastActiveAt }

    AdminStats(
        generatedAt = now,
        users =
            UserStats(
                total = created.size.toLong(),
                new7d = newWithin(7 * DAY_MS),
                new30d = newWithin(30 * DAY_MS),
                active1d = activeWithin(DAY_MS),
                active7d = activeWithin(7 * DAY_MS),
                active30d = activeWithin(30 * DAY_MS),
            ),
        content =
            ContentStats(
                goals = total(Goals),
                habits = total(Habits),
                checkins = total(HabitCheckins),
                checkins7d = HabitCheckins.selectAll().where { HabitCheckins.day greaterEq weekAgo }.count(),
                competitions = total(Competitions),
                competitionMembers = total(CompetitionMembers),
                feedPosts = total(FeedPosts),
                feedLikes = FeedLikes.selectAll().where { FeedLikes.active eq true }.count(),
            ),
        integrations = peoplePer(UserIntegrations, UserIntegrations.integration, UserIntegrations.userID),
        platforms = platforms,
        openReports = UserReports.selectAll().where { UserReports.resolution.isNull() }.count(),
        recentlyActive = recent,
    )
}
