package integrations

import integrations.api.IntegrationTable
import integrations.api.startOfDay
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.and
import user.zoneOf

/**
 * Distance walked and run per local day, in metres. Written only by [importDistance]: the iOS app
 * asks HealthKit for each day's total (already deduped across watch and phone) and posts those
 * totals. Goals are set in kilometres or miles, but both are held against this one figure.
 */
object AppleDistanceTable : IntegrationTable("integrations_apple_distance") {
    val meters = long("meters")
}

object AppleDistance :
    DailyTotal<AppleDistance.AppleDistanceData>("apple_distance", AppleDistanceTable, AppleDistanceTable.meters, account = "apple_health") {
    override fun dayOf(date: Long, total: Long) = AppleDistanceData(date, total)

    @Serializable
    @SerialName("apple_distance")
    data class AppleDistanceData(override val date: Long, val meters: Long) : IntegrationData()
}

/** One day's distance handed to [importDistance]. */
@Serializable
data class ImportedDistanceDay(
    /**
     * Any ms epoch inside the day; it decides which local day the total lands on. The app sends
     * local noon, so a phone a few hours off the account's zone still lands on the same date.
     */
    val day: Long,
    val meters: Long,
)

/**
 * Store Apple Health distance totals for [userID], replacing whatever each day held before — the
 * app always sends a day's complete total, so re-sending an overlapping window is safe.
 * Auto-enables the integration. Returns how many days' totals changed, so a re-send of the same
 * data reports 0.
 */
suspend fun importDistance(userID: UUID, days: List<ImportedDistanceDay>): Int {
    val zone = zoneOf(userID)
    // Each posted day is already a complete total, so a repeat of a day keeps the larger one.
    val byDay = days.groupBy { startOfDay(it.day, zone) }.mapValues { (_, d) -> d.maxOf { it.meters } }
    return AppleDistance.store(userID, byDay)
}
