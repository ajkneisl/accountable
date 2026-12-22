package integrations

import integrations.api.IntegrationTable
import integrations.api.startOfDay
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.and
import user.zoneOf

/**
 * Minutes asleep per day, keyed by the local day the sleep ended in (so a night's sleep counts
 * toward the morning you wake up). Written only by [importSleep]: the iOS app reads HealthKit,
 * merges overlapping samples from every source into one total per day, and posts those totals.
 */
object AppleSleepTable : IntegrationTable("integrations_apple_sleep") {
    val minutes = long("minutes")
}

object AppleSleep :
    DailyTotal<AppleSleep.AppleSleepData>("apple_sleep", AppleSleepTable, AppleSleepTable.minutes, account = "apple_health") {
    override fun dayOf(date: Long, total: Long) = AppleSleepData(date, total)

    @Serializable
    @SerialName("apple_sleep")
    data class AppleSleepData(override val date: Long, val minutes: Long) : IntegrationData()
}

/** One day's sleep total handed to [importSleep]. */
@Serializable
data class ImportedSleepDay(
    /** Ms epoch when the day's last sleep ended; it decides which local day the total lands on. */
    val endedAt: Long,
    val minutes: Long,
)

/**
 * Store Apple Health sleep totals for [userID], replacing whatever each day held before — the app
 * always sends a day's complete total, so re-sending an overlapping window is safe. Auto-enables
 * the integration. Returns how many days' totals changed, so a re-send of the same data reports 0.
 */
suspend fun importSleep(userID: UUID, days: List<ImportedSleepDay>): Int {
    val zone = zoneOf(userID)
    // Two entries can land on the same local day if the phone's zone differs from the account's.
    val byDay =
        days.groupBy { startOfDay(it.endedAt, zone) }.mapValues { (_, d) -> d.sumOf { it.minutes } }
    return AppleSleep.store(userID, byDay)
}
