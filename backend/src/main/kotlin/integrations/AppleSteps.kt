package integrations

import integrations.api.IntegrationTable
import integrations.api.startOfDay
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.and
import user.zoneOf

/**
 * Steps per local day. Written only by [importSteps]: the iOS app asks HealthKit for each day's
 * step total (already deduped across watch and phone) and posts those totals.
 */
object AppleStepsTable : IntegrationTable("integrations_apple_steps") {
    val steps = long("steps")
}

object AppleSteps :
    DailyTotal<AppleSteps.AppleStepsData>("apple_steps", AppleStepsTable, AppleStepsTable.steps, account = "apple_health") {
    override fun dayOf(date: Long, total: Long) = AppleStepsData(date, total)

    @Serializable
    @SerialName("apple_steps")
    data class AppleStepsData(override val date: Long, val steps: Long) : IntegrationData()
}

/** One day's step total handed to [importSteps]. */
@Serializable
data class ImportedStepsDay(
    /**
     * Any ms epoch inside the day; it decides which local day the total lands on. The app sends
     * local noon, so a phone a few hours off the account's zone still lands on the same date.
     */
    val day: Long,
    val steps: Long,
)

/**
 * Store Apple Health step totals for [userID], replacing whatever each day held before — the app
 * always sends a day's complete total, so re-sending an overlapping window is safe. Auto-enables
 * the integration. Returns how many days' totals changed, so a re-send of the same data reports 0.
 */
suspend fun importSteps(userID: UUID, days: List<ImportedStepsDay>): Int {
    val zone = zoneOf(userID)
    // Each posted day is already a complete total, so a repeat of a day keeps the larger one.
    val byDay = days.groupBy { startOfDay(it.day, zone) }.mapValues { (_, d) -> d.maxOf { it.steps } }
    return AppleSteps.store(userID, byDay)
}
