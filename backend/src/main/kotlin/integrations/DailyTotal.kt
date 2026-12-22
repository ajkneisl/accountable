package integrations

import api.Error
import api.suspendTransaction
import integrations.api.Integration
import integrations.api.IntegrationRecord
import integrations.api.IntegrationTable
import integrations.api.UserIntegrations
import integrations.api.startOfDay
import java.util.UUID
import org.jetbrains.exposed.sql.Column
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.upsert
import user.zoneOf

/**
 * An integration whose data is one figure per day that the phone posts, such as steps. There's no
 * upstream to fetch from or account to link: [store] is the only thing that writes real data.
 *
 * @param column The day's figure in [table].
 * @param account Placeholder for [UserIntegrations.externalID], which can't be null.
 */
abstract class DailyTotal<T : IntegrationData>(
    final override val name: String,
    final override val table: IntegrationTable,
    private val column: Column<Long>,
    private val account: String,
) : Integration<T> {
    /** The [total] for the day starting at [date], as this integration's data. */
    protected abstract fun dayOf(date: Long, total: Long): T

    final override fun dataOf(row: ResultRow): T = dayOf(row[table.date], row[column])

    /** Reads what's stored. */
    final override suspend fun pullData(userID: UUID, date: Long): T =
        getDay(userID, date)?.data ?: dayOf(startOfDay(date, zoneOf(userID)), 0)

    /**
     * Nothing to fetch, so a "refresh" only makes sure the day has a row and never overwrites an
     * imported total: the 11pm sweep and the integration GET route both call this.
     */
    final override suspend fun refresh(userID: UUID, date: Long): IntegrationRecord<T> {
        val dayStart = startOfDay(date, zoneOf(userID))
        suspendTransaction {
            table.insertIgnore {
                it[table.userID] = userID
                it[table.date] = dayStart
                it[column] = 0
            }
        }
        return getDay(userID, dayStart)!!
    }

    /**
     * Store [totals], keyed by day start, for [userID], and enable the integration. A day that
     * already has a total only takes the new one if it [replaces] it, given the day, the stored
     * total and the new one. Returns how many days' totals changed, so a re-send reports 0.
     */
    internal suspend fun store(
        userID: UUID,
        totals: Map<Long, Long>,
        replaces: (day: Long, stored: Long, posted: Long) -> Boolean = { _, _, _ -> true },
    ): Int {
        if (totals.isEmpty()) return 0
        val now = System.currentTimeMillis()
        return suspendTransaction {
            val stored =
                table
                    .selectAll()
                    .where { (table.userID eq userID) and (table.date inList totals.keys) }
                    .associate { it[table.date] to it[column] }
            UserIntegrations.upsert {
                it[UserIntegrations.userID] = userID
                it[UserIntegrations.integration] = name
                it[UserIntegrations.externalID] = account
            }
            val taken = totals.filter { (day, total) -> stored[day]?.let { replaces(day, it, total) } ?: true }
            taken.forEach { (day, total) ->
                table.upsert {
                    it[table.userID] = userID
                    it[table.date] = day
                    it[column] = total
                    it[table.fetchedAt] = now
                }
            }
            taken.count { (day, total) -> stored[day] != total }
        }
    }
}

/** Most days accepted by a single import call: a generous backfill. */
private const val MAX_IMPORT_DAYS = 400

private const val DAY_MS = 24L * 60 * 60 * 1000

/** Most minutes a day can hold, for sleep and screen time. */
internal const val MINUTES_PER_DAY = 24L * 60

/**
 * 400 unless [days] is a sane import: not too many, each with a [total] of [unit] up to [max], and
 * none in the future by its [time] (called [timeField] in the request).
 */
internal fun <D> validateDailyTotals(
    days: List<D>,
    unit: String,
    max: Long,
    total: (D) -> Long,
    time: (D) -> Long,
    timeField: String = "day",
) {
    if (days.size > MAX_IMPORT_DAYS) Error.text("at most $MAX_IMPORT_DAYS days per import")
    val latest = System.currentTimeMillis() + DAY_MS
    days.forEach {
        if (total(it) !in 0..max) Error.text("$unit must be between 0 and $max")
        if (time(it) > latest) Error.text("$timeField must not be in the future")
    }
}
