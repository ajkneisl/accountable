package integrations.api

import api.suspendTransaction
import integrations.IntegrationData
import java.util.UUID
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.selectAll
import user.zoneOf

/**
 * A read-only adapter over an upstream provider, like GitHub. Implementations are responsible
 * for both fetching from upstream and persisting per-day rows in their own [IntegrationTable].
 */
interface Integration<T : IntegrationData> {
    /** Stable provider identifier used in logs, config, and the polymorphic JSON discriminator. */
    val name: String

    /** The per-day table this integration persists its records in. */
    val table: IntegrationTable

    /**
     * Fetch fresh data from the upstream provider for the calendar day (in [userID]'s timezone)
     * containing [date], using the external account linked in [UserIntegrations] for [userID].
     * Does not persist.
     */
    suspend fun pullData(userID: UUID, date: Long): T

    /**
     * [pullData] + upsert into the integration's table. Returns the freshly written record with
     * its `fetchedAt` timestamp.
     */
    suspend fun refresh(userID: UUID, date: Long): IntegrationRecord<T>

    /** The day stored in a [row] of [table]. */
    fun dataOf(row: ResultRow): T

    /** Read a single day's stored row, including when it was last fetched. */
    suspend fun getDay(userID: UUID, date: Long): IntegrationRecord<T>? {
        val dayStart = startOfDay(date, zoneOf(userID))
        return suspendTransaction {
            table
                .selectAll()
                .where { (table.userID eq userID) and (table.date eq dayStart) }
                .firstOrNull()
                ?.let { IntegrationRecord(dataOf(it), it[table.fetchedAt]) }
        }
    }

    /**
     * Stored per-day data for [userID] on or after [since] (ms epoch), most-recent day first.
     * Backs the integration detail page's history view. Reads only — never hits upstream.
     */
    suspend fun history(userID: UUID, since: Long): List<T> = suspendTransaction {
        table
            .selectAll()
            .where { (table.userID eq userID) and (table.date greaterEq since) }
            .orderBy(table.date, SortOrder.DESC)
            .map(::dataOf)
    }
}

/**
 * One persisted day of integration data plus its row metadata.
 *
 * @property data The provider-specific payload.
 * @property fetchedAt When [data] was last refreshed from the upstream provider.
 */
data class IntegrationRecord<T : IntegrationData>(val data: T, val fetchedAt: Long)
