package integrations

import integrations.api.IntegrationTable
import integrations.api.startOfDay
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.and
import user.zoneOf

/**
 * Minutes of screen time per local day. Written only by [importScreenTime]: the iOS app's
 * DeviceActivity monitor records each usage threshold the phone crosses, and the app posts the
 * highest one reached per day. Precision is the monitor's threshold step, not the minute.
 */
object ScreenTimeTable : IntegrationTable("integrations_screen_time") {
    val minutes = long("minutes")
}

object ScreenTime :
    DailyTotal<ScreenTime.ScreenTimeData>("screen_time", ScreenTimeTable, ScreenTimeTable.minutes, account = "apple_screen_time") {
    override fun dayOf(date: Long, total: Long) = ScreenTimeData(date, total)

    @Serializable
    @SerialName("screen_time")
    data class ScreenTimeData(override val date: Long, val minutes: Long) : IntegrationData()
}

/** One day's screen time handed to [importScreenTime]. */
@Serializable
data class ImportedScreenTimeDay(
    /**
     * Any ms epoch inside the day; it decides which local day the total lands on. The app sends
     * local noon, so a phone a few hours off the account's zone still lands on the same date.
     */
    val day: Long,
    val minutes: Long,
)

/**
 * Store screen time totals for [userID]. A past day's total only grows, so it keeps the larger of
 * what's stored and what's posted: a phone whose record was reset (reconnected, reinstalled, a new
 * phone) can't lower a total it already reported, and re-sending an overlapping window is safe.
 * Today (in the account's zone) takes whatever the phone posts, even lower, so a bad report from
 * the phone can be corrected while the day is still running. Auto-enables the integration.
 * Returns how many days' totals changed, so a re-send reports 0.
 */
suspend fun importScreenTime(userID: UUID, days: List<ImportedScreenTimeDay>): Int {
    val zone = zoneOf(userID)
    // Each posted day is already a total so far, so a repeat of a day keeps the larger one.
    val byDay = days.groupBy { startOfDay(it.day, zone) }.mapValues { (_, d) -> d.maxOf { it.minutes } }
    val today = startOfDay(System.currentTimeMillis(), zone)
    return ScreenTime.store(userID, byDay) { day, stored, posted -> day == today || posted > stored }
}
