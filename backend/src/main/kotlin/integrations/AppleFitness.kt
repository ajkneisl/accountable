package integrations

import api.suspendTransaction
import integrations.api.Integration
import integrations.api.IntegrationRecord
import integrations.api.IntegrationTable
import integrations.api.UserIntegrations
import integrations.api.startOfDay
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.statements.UpdateBuilder
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.upsert
import org.slf4j.LoggerFactory
import user.ImageKind
import user.Images
import user.Users
import user.zoneOf

/** Apple Workout activity types we recognize. OTHER is the catch-all for anything else. */
@Serializable
enum class WorkoutType {
    RUN,
    WALK,
    HIKE,
    CYCLING,
    SWIM,
    WEIGHTLIFTING,
    CORE,
    HIIT,
    YOGA,
    PILATES,
    ROWING,
    ELLIPTICAL,
    STAIRS,
    DANCE,
    BOXING,
    CLIMBING,
    TENNIS,
    SOCCER,
    BASKETBALL,
    PICKLEBALL,
    VOLLEYBALL,
    GOLF,
    SNOW_SPORTS,
    OTHER,
}

/** Where a workout row came from. APPLE is reserved for the future iOS companion app. */
@Serializable
enum class WorkoutSource {
    MANUAL,
    APPLE,
}

/**
 * One row per workout. Aggregated per day into [AppleFitnessTable] on every write so goal-summing
 * and dashboard reads can use the existing [IntegrationTable] machinery without joining events.
 */
object AppleFitnessWorkouts : Table("apple_fitness_workouts") {
    val id = uuid("id").clientDefault { UUID.randomUUID() }
    val userID = uuid("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)

    /** Start-of-day in the user's timezone the workout fell in, ms epoch. Indexed for aggregation. */
    val dayStart = long("day_start").index()

    /** When the workout actually occurred, ms epoch. */
    val happenedAt = long("happened_at")

    val type = enumerationByName("type", 24, WorkoutType::class)
    val durationMin = long("duration_min")
    val calories = long("calories")
    val entrySource = enumerationByName("entry_source", 16, WorkoutSource::class)
    val createdAt = long("created_at").clientDefault { System.currentTimeMillis() }

    /** The proof photo of a manual workout, stored under [ImageKind.WORKOUT]; null if none. */
    val photoID = uuid("photo_id").nullable()

    /** [WorkoutProof.heartRateAvg] */
    val heartRateAvg = long("heart_rate_avg").nullable()

    /** [WorkoutProof.heartRateMax] */
    val heartRateMax = long("heart_rate_max").nullable()

    /** [WorkoutProof.distanceMeters] */
    val distanceMeters = long("distance_meters").nullable()

    /** [WorkoutProof.device] */
    val device = varchar("device", MAX_PROOF_TEXT).nullable()

    /** [WorkoutProof.sourceApp] */
    val sourceApp = varchar("source_app", MAX_PROOF_TEXT).nullable()

    /** What its owner wrote about it, shown on its card; null if nothing. */
    val caption = varchar("caption", MAX_CAPTION).nullable()

    override val primaryKey = PrimaryKey(id)
}

/** Longest device or app name kept with a workout. */
const val MAX_PROOF_TEXT = 64

/** Longest caption on a workout, in characters. */
const val MAX_CAPTION = 280

/**
 * What a recorded workout carries to show it really happened, as Apple Health or Health Connect
 * recorded it. Every field is optional: an iPhone without a watch records no heart rate, and a
 * strength workout has no distance.
 *
 * @param heartRateAvg Average heart rate over the workout, in beats per minute.
 * @param heartRateMax Highest heart rate during it, in beats per minute.
 * @param distanceMeters How far it covered.
 * @param device What recorded it, such as "Apple Watch".
 * @param sourceApp The app that recorded it, such as "Workout" or "Strava".
 */
@Serializable
data class WorkoutProof(
    val heartRateAvg: Long? = null,
    val heartRateMax: Long? = null,
    val distanceMeters: Long? = null,
    val device: String? = null,
    val sourceApp: String? = null,
) {
    /** This proof with anything implausible dropped and names trimmed; null if nothing's left. */
    fun cleaned(): WorkoutProof? {
        fun bpm(v: Long?) = v?.takeIf { it in 25..250 }
        fun text(v: String?) = v?.trim()?.take(MAX_PROOF_TEXT)?.takeIf { it.isNotEmpty() }
        val avg = bpm(heartRateAvg)
        val max = bpm(heartRateMax)?.takeIf { avg == null || it >= avg }
        val proof =
            WorkoutProof(
                heartRateAvg = avg,
                heartRateMax = max,
                distanceMeters = distanceMeters?.takeIf { it in 1..MAX_WORKOUT_METERS },
                device = text(device),
                sourceApp = text(sourceApp),
            )
        return proof.takeIf { it != WorkoutProof() }
    }
}

/** Farther than any one workout plausibly goes: 1,000 km. */
private const val MAX_WORKOUT_METERS = 1_000_000L

/** The proof stored on a workout row, or null if it has none. */
fun ResultRow.workoutProof(): WorkoutProof? =
    WorkoutProof(
            heartRateAvg = this[AppleFitnessWorkouts.heartRateAvg],
            heartRateMax = this[AppleFitnessWorkouts.heartRateMax],
            distanceMeters = this[AppleFitnessWorkouts.distanceMeters],
            device = this[AppleFitnessWorkouts.device],
            sourceApp = this[AppleFitnessWorkouts.sourceApp],
        )
        .takeIf { it != WorkoutProof() }

/**
 * HealthKit workout UUIDs already imported for a user, so re-syncing never duplicates a workout.
 *
 * Kept separate from [AppleFitnessWorkouts] (rather than an extra column there) so it's created by
 * `SchemaUtils.create` on existing databases. [workoutID] is nulled, not cascaded, when the workout
 * is deleted: the marker stays, so a workout the user removed doesn't come back on the next sync.
 */
object AppleHealthImports : Table("apple_health_imports") {
    val userID = uuid("user_id").references(Users.id, onDelete = ReferenceOption.CASCADE)
    val externalID = varchar("external_id", 64)
    val workoutID =
        uuid("workout_id")
            .references(AppleFitnessWorkouts.id, onDelete = ReferenceOption.SET_NULL)
            .nullable()

    override val primaryKey = PrimaryKey(userID, externalID)
}

/** Per-day rollup that [GoalMetric]s sum over. Rebuilt by [AppleFitness.refresh]. */
object AppleFitnessTable : IntegrationTable("integrations_apple_fitness") {
    val calories = long("calories")
    val workouts = long("workouts")
}

/**
 * A single workout as returned to the frontend. [photoID] is a manual workout's proof photo, for
 * its URL; [proof] is what a recorded one carries.
 */
@Serializable
data class WorkoutResponse(
    val id: String,
    val type: WorkoutType,
    val durationMin: Long,
    val calories: Long,
    val happenedAt: Long,
    val source: WorkoutSource,
    val photoID: String? = null,
    val proof: WorkoutProof? = null,
    val caption: String? = null,
)

object AppleFitness : Integration<AppleFitness.AppleFitnessData> {
    override val name = "apple_fitness"
    override val table = AppleFitnessTable

    /** Placeholder externalID. Apple Fitness has no upstream account today, but the
     *  [UserIntegrations] schema requires a non-null value. */
    const val MANUAL_SOURCE = "manual"

    override suspend fun pullData(userID: UUID, date: Long): AppleFitnessData {
        val zone = zoneOf(userID)
        val dayStart = startOfDay(date, zone)
        val dayEnd = startOfNextDay(dayStart, zone)
        // Bucket by when the workout actually happened, evaluated in the user's *current* zone, so a
        // timezone change re-buckets correctly. The stored `day_start` is frozen at insert time and
        // would strand events under a stale key if the zone later changed.
        return suspendTransaction {
            val rows =
                AppleFitnessWorkouts.selectAll()
                    .where {
                        (AppleFitnessWorkouts.userID eq userID) and
                            (AppleFitnessWorkouts.happenedAt greaterEq dayStart) and
                            (AppleFitnessWorkouts.happenedAt less dayEnd)
                    }
                    .toList()
            AppleFitnessData(
                date = dayStart,
                calories = rows.sumOf { it[AppleFitnessWorkouts.calories] },
                workouts = rows.size.toLong(),
            )
        }
    }

    override suspend fun refresh(userID: UUID, date: Long): IntegrationRecord<AppleFitnessData> {
        val data = pullData(userID, date)
        val now = System.currentTimeMillis()
        suspendTransaction {
            AppleFitnessTable.upsert {
                it[AppleFitnessTable.userID] = userID
                it[AppleFitnessTable.date] = data.date
                it[AppleFitnessTable.calories] = data.calories
                it[AppleFitnessTable.workouts] = data.workouts
                it[AppleFitnessTable.fetchedAt] = now
            }
        }
        return IntegrationRecord(data, now)
    }

    override suspend fun getDay(userID: UUID, date: Long): IntegrationRecord<AppleFitnessData>? {
        val dayStart = startOfDay(date, zoneOf(userID))
        return suspendTransaction {
            AppleFitnessTable.selectAll()
                .where {
                    (AppleFitnessTable.userID eq userID) and
                        (AppleFitnessTable.date eq dayStart)
                }
                .limit(1)
                .firstOrNull()
                ?.let {
                    IntegrationRecord(
                        data =
                            AppleFitnessData(
                                date = it[AppleFitnessTable.date],
                                calories = it[AppleFitnessTable.calories],
                                workouts = it[AppleFitnessTable.workouts],
                            ),
                        fetchedAt = it[AppleFitnessTable.fetchedAt],
                    )
                }
        }
    }

    override suspend fun history(userID: UUID, since: Long): List<AppleFitnessData> =
        suspendTransaction {
            AppleFitnessTable.selectAll()
                .where {
                    (AppleFitnessTable.userID eq userID) and (AppleFitnessTable.date greaterEq since)
                }
                .orderBy(AppleFitnessTable.date, SortOrder.DESC)
                .map {
                    AppleFitnessData(
                        date = it[AppleFitnessTable.date],
                        calories = it[AppleFitnessTable.calories],
                        workouts = it[AppleFitnessTable.workouts],
                    )
                }
        }

    @Serializable
    @SerialName("apple_fitness")
    data class AppleFitnessData(
        override val date: Long,
        val calories: Long,
        val workouts: Long,
    ) : IntegrationData()
}

/** Auto-enable Apple Fitness with a placeholder externalID. Idempotent. */
suspend fun ensureAppleFitnessEnabled(userID: UUID) = suspendTransaction {
    UserIntegrations.upsert {
        it[UserIntegrations.userID] = userID
        it[UserIntegrations.integration] = AppleFitness.name
        it[UserIntegrations.externalID] = AppleFitness.MANUAL_SOURCE
    }
}

/**
 * Log a workout for [userID] and refresh the day-rollup so goals and the dashboard see it
 * immediately. Auto-enables the integration on first call.
 */
suspend fun addWorkout(
    userID: UUID,
    type: WorkoutType,
    durationMin: Long,
    calories: Long,
    happenedAt: Long,
    source: WorkoutSource = WorkoutSource.MANUAL,
    photoID: UUID? = null,
    caption: String? = null,
): WorkoutResponse {
    ensureAppleFitnessEnabled(userID)
    val zone = zoneOf(userID)
    val dayStart = startOfDay(happenedAt, zone)
    val id = UUID.randomUUID()
    suspendTransaction {
        AppleFitnessWorkouts.insert {
            it[AppleFitnessWorkouts.id] = id
            it[AppleFitnessWorkouts.userID] = userID
            it[AppleFitnessWorkouts.dayStart] = dayStart
            it[AppleFitnessWorkouts.happenedAt] = happenedAt
            it[AppleFitnessWorkouts.type] = type
            it[AppleFitnessWorkouts.durationMin] = durationMin
            it[AppleFitnessWorkouts.calories] = calories
            it[AppleFitnessWorkouts.entrySource] = source
            it[AppleFitnessWorkouts.photoID] = photoID
            it[AppleFitnessWorkouts.caption] = caption
        }
    }
    AppleFitness.refresh(userID, dayStart)
    return WorkoutResponse(
        id.toString(),
        type,
        durationMin,
        calories,
        happenedAt,
        source,
        photoID?.toString(),
        caption = caption,
    )
}

/** One HealthKit workout handed to [importWorkouts]. */
@Serializable
data class ImportedWorkout(
    /** HealthKit sample UUID; the dedupe key. */
    val externalID: String,
    val type: WorkoutType,
    val durationMin: Long,
    val calories: Long,
    val happenedAt: Long,
    /** Heart rate and the like, as Health recorded them; absent from apps before proof existed. */
    val proof: WorkoutProof? = null,
)

/**
 * Import Apple Health workouts for [userID]. One whose [ImportedWorkout.externalID] was imported
 * before isn't added again, but its stored type is corrected if the app now recognizes it
 * differently (e.g. it was imported as OTHER before that type existed), and it gains its proof if
 * it was imported without any. A workout the user deleted stays deleted. Refreshes the day-rollup
 * once per day with a new workout.
 */
suspend fun importWorkoutsDetailed(userID: UUID, workouts: List<ImportedWorkout>): WorkoutImport {
    if (workouts.isEmpty()) return WorkoutImport(emptyList(), 0)
    ensureAppleFitnessEnabled(userID)
    val zone = zoneOf(userID)

    val (fresh, retyped) = suspendTransaction {
        // External ID → the workout it created, or null if the user deleted it.
        val seen =
            AppleHealthImports.selectAll()
                .where {
                    (AppleHealthImports.userID eq userID) and
                        (AppleHealthImports.externalID inList workouts.map { it.externalID })
                }
                .associate { it[AppleHealthImports.externalID] to it[AppleHealthImports.workoutID] }
        val unique = workouts.distinctBy { it.externalID }
        val fresh = unique.filter { it.externalID !in seen }

        var retyped = 0
        unique.forEach { w ->
            val workoutID = seen[w.externalID] ?: return@forEach
            retyped +=
                AppleFitnessWorkouts.update({
                    (AppleFitnessWorkouts.id eq workoutID) and (AppleFitnessWorkouts.type neq w.type)
                }) {
                    it[AppleFitnessWorkouts.type] = w.type
                }
            // Proof only fills in a workout that has none, so re-sending the same one is a no-op.
            val proof = w.proof?.cleaned() ?: return@forEach
            retyped +=
                AppleFitnessWorkouts.update({
                    (AppleFitnessWorkouts.id eq workoutID) and
                        AppleFitnessWorkouts.heartRateAvg.isNull() and
                        AppleFitnessWorkouts.heartRateMax.isNull() and
                        AppleFitnessWorkouts.distanceMeters.isNull() and
                        AppleFitnessWorkouts.device.isNull() and
                        AppleFitnessWorkouts.sourceApp.isNull()
                }) {
                    it.setProof(proof)
                }
        }

        fresh.forEach { w ->
            val id = UUID.randomUUID()
            AppleFitnessWorkouts.insert {
                it[AppleFitnessWorkouts.id] = id
                it[AppleFitnessWorkouts.userID] = userID
                it[AppleFitnessWorkouts.dayStart] = startOfDay(w.happenedAt, zone)
                it[AppleFitnessWorkouts.happenedAt] = w.happenedAt
                it[AppleFitnessWorkouts.type] = w.type
                it[AppleFitnessWorkouts.durationMin] = w.durationMin
                it[AppleFitnessWorkouts.calories] = w.calories
                it[AppleFitnessWorkouts.entrySource] = WorkoutSource.APPLE
                w.proof?.cleaned()?.let { proof -> it.setProof(proof) }
            }
            AppleHealthImports.insert {
                it[AppleHealthImports.userID] = userID
                it[AppleHealthImports.externalID] = w.externalID
                it[AppleHealthImports.workoutID] = id
            }
        }
        fresh to retyped
    }

    fresh.map { startOfDay(it.happenedAt, zone) }.distinct().forEach { AppleFitness.refresh(userID, it) }
    return WorkoutImport(fresh, retyped)
}

private fun UpdateBuilder<*>.setProof(proof: WorkoutProof) {
    this[AppleFitnessWorkouts.heartRateAvg] = proof.heartRateAvg
    this[AppleFitnessWorkouts.heartRateMax] = proof.heartRateMax
    this[AppleFitnessWorkouts.distanceMeters] = proof.distanceMeters
    this[AppleFitnessWorkouts.device] = proof.device
    this[AppleFitnessWorkouts.sourceApp] = proof.sourceApp
}

/** [importWorkoutsDetailed], for callers that only need how many workouts were added or retyped. */
suspend fun importWorkouts(userID: UUID, workouts: List<ImportedWorkout>): Int =
    importWorkoutsDetailed(userID, workouts).changed

/** What an import did: the workouts that were new, and how many known ones changed type or gained proof. */
data class WorkoutImport(val added: List<ImportedWorkout>, val retyped: Int) {
    val changed: Int
        get() = added.size + retyped
}

private val log = LoggerFactory.getLogger("integrations.AppleFitness")

/** Remove a workout owned by [userID], and its photo. Returns true if it existed. */
suspend fun removeWorkout(userID: UUID, workoutID: UUID): Boolean {
    var photoID: UUID? = null
    val happenedAt: Long? = suspendTransaction {
        val row =
            AppleFitnessWorkouts.selectAll()
                .where {
                    (AppleFitnessWorkouts.id eq workoutID) and
                        (AppleFitnessWorkouts.userID eq userID)
                }
                .limit(1)
                .firstOrNull() ?: return@suspendTransaction null
        val ts = row[AppleFitnessWorkouts.happenedAt]
        photoID = row[AppleFitnessWorkouts.photoID]
        AppleFitnessWorkouts.deleteWhere {
            it.run {
                (AppleFitnessWorkouts.id eq workoutID) and
                    (AppleFitnessWorkouts.userID eq userID)
            }
        }
        ts
    }
    if (happenedAt == null) return false
    photoID?.let { id ->
        runCatching { Images.storage.delete(ImageKind.WORKOUT, id) }
            .onFailure { log.warn("couldn't delete the photo of workout {}", workoutID, it) }
    }
    // Re-bucket from happened_at in the current zone rather than the event's frozen day_start.
    AppleFitness.refresh(userID, startOfDay(happenedAt, zoneOf(userID)))
    return true
}

/**
 * Remove [userID]'s workouts that were imported from the Apple Health workouts with these
 * [externalIDs] (HealthKit UUIDs) and then deleted from Health. IDs that were never imported, or
 * whose workout was already removed here, are skipped. The import markers stay, so a deleted
 * workout can't come back on a later sync. Returns the IDs of the workouts removed.
 */
suspend fun removeDeletedImports(userID: UUID, externalIDs: List<String>): List<UUID> {
    if (externalIDs.isEmpty()) return emptyList()
    val workoutIDs = suspendTransaction {
        AppleHealthImports.selectAll()
            .where {
                (AppleHealthImports.userID eq userID) and
                    (AppleHealthImports.externalID inList externalIDs.distinct())
            }
            .mapNotNull { it[AppleHealthImports.workoutID] }
    }
    return workoutIDs.filter { removeWorkout(userID, it) }
}

/**
 * Rebuild [userID]'s daily rollup ([AppleFitnessTable]) from their stored workout events, bucketed
 * in their current timezone. Run after a timezone change re-buckets days, since the rollup is keyed
 * by local midnight and old rows would otherwise linger under stale keys (and miss events).
 */
suspend fun rebuildAppleFitnessRollup(userID: UUID) = suspendTransaction {
    val zone = zoneOf(userID)
    AppleFitnessTable.deleteWhere { it.run { AppleFitnessTable.userID eq userID } }
    val now = System.currentTimeMillis()
    AppleFitnessWorkouts.selectAll()
        .where { AppleFitnessWorkouts.userID eq userID }
        .toList()
        .groupBy { startOfDay(it[AppleFitnessWorkouts.happenedAt], zone) }
        .forEach { (day, events) ->
            AppleFitnessTable.insert {
                it[AppleFitnessTable.userID] = userID
                it[AppleFitnessTable.date] = day
                it[AppleFitnessTable.calories] =
                    events.sumOf { e -> e[AppleFitnessWorkouts.calories] }
                it[AppleFitnessTable.workouts] = events.size.toLong()
                it[AppleFitnessTable.fetchedAt] = now
            }
        }
}

/** Start-of-day, in [zone], of the calendar day after the one beginning at [dayStartMs]. */
private fun startOfNextDay(dayStartMs: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(dayStartMs)
        .atZone(zone)
        .toLocalDate()
        .plusDays(1)
        .atStartOfDay(zone)
        .toInstant()
        .toEpochMilli()

/** [userID]'s workouts for the local-day containing [date], newest first. */
suspend fun workoutsForDay(userID: UUID, date: Long): List<WorkoutResponse> {
    val zone = zoneOf(userID)
    val dayStart = startOfDay(date, zone)
    val dayEnd = startOfNextDay(dayStart, zone)
    return suspendTransaction {
        AppleFitnessWorkouts.selectAll()
            .where {
                (AppleFitnessWorkouts.userID eq userID) and
                    (AppleFitnessWorkouts.happenedAt greaterEq dayStart) and
                    (AppleFitnessWorkouts.happenedAt less dayEnd)
            }
            .orderBy(AppleFitnessWorkouts.happenedAt, SortOrder.DESC)
            .map {
                WorkoutResponse(
                    id = it[AppleFitnessWorkouts.id].toString(),
                    type = it[AppleFitnessWorkouts.type],
                    durationMin = it[AppleFitnessWorkouts.durationMin],
                    calories = it[AppleFitnessWorkouts.calories],
                    happenedAt = it[AppleFitnessWorkouts.happenedAt],
                    source = it[AppleFitnessWorkouts.entrySource],
                    photoID = it[AppleFitnessWorkouts.photoID]?.toString(),
                    proof = it.workoutProof(),
                    caption = it[AppleFitnessWorkouts.caption],
                )
            }
    }
}

/** The proof photos of [userID]'s workouts, to delete along with their account. */
fun workoutPhotosOf(userID: UUID): List<UUID> = transaction {
    AppleFitnessWorkouts.select(AppleFitnessWorkouts.photoID)
        .where { (AppleFitnessWorkouts.userID eq userID) and AppleFitnessWorkouts.photoID.isNotNull() }
        .mapNotNull { it[AppleFitnessWorkouts.photoID] }
}

/**
 * Take down the proof photo [photoID], for a moderator. Returns the workout it was on, whose card
 * needs to drop it too, or null if no workout has that photo any more.
 */
suspend fun removeWorkoutPhoto(photoID: UUID): OwnedWorkout? {
    val workout = suspendTransaction {
        val row =
            AppleFitnessWorkouts.selectAll()
                .where { AppleFitnessWorkouts.photoID eq photoID }
                .limit(1)
                .firstOrNull() ?: return@suspendTransaction null
        AppleFitnessWorkouts.update({ AppleFitnessWorkouts.photoID eq photoID }) {
            it[AppleFitnessWorkouts.photoID] = null
        }
        OwnedWorkout(row[AppleFitnessWorkouts.userID], row[AppleFitnessWorkouts.id])
    }
    runCatching { Images.storage.delete(ImageKind.WORKOUT, photoID) }
        .onFailure { log.warn("couldn't delete workout photo {}", photoID, it) }
    return workout
}

/** A workout, and whose it is. */
data class OwnedWorkout(val userID: UUID, val workoutID: UUID)

/** Whether a workout still has the proof photo [photoID]. */
suspend fun workoutPhotoExists(photoID: UUID): Boolean = suspendTransaction {
    AppleFitnessWorkouts.selectAll().where { AppleFitnessWorkouts.photoID eq photoID }.limit(1).any()
}

/** What [setImportedWorkoutPhoto] did. */
enum class PhotoChange {
    CHANGED,
    /** [userID] has no such workout. */
    MISSING,
    /** It was logged by hand, so it keeps the photo it was logged with. */
    MANUAL,
}

/**
 * Put [photoID] on [userID]'s workout [workoutID], one Apple Health or Health Connect recorded, or
 * take its photo off when null. The photo it had is deleted. The photo is optional there, unlike on
 * a manual workout, where it's the proof and stays.
 */
suspend fun setImportedWorkoutPhoto(userID: UUID, workoutID: UUID, photoID: UUID?): PhotoChange {
    var replaced: UUID? = null
    val change = suspendTransaction {
        val row =
            AppleFitnessWorkouts.selectAll()
                .where {
                    (AppleFitnessWorkouts.id eq workoutID) and
                        (AppleFitnessWorkouts.userID eq userID)
                }
                .limit(1)
                .firstOrNull() ?: return@suspendTransaction PhotoChange.MISSING
        if (row[AppleFitnessWorkouts.entrySource] == WorkoutSource.MANUAL)
            return@suspendTransaction PhotoChange.MANUAL
        replaced = row[AppleFitnessWorkouts.photoID]
        AppleFitnessWorkouts.update({ AppleFitnessWorkouts.id eq workoutID }) {
            it[AppleFitnessWorkouts.photoID] = photoID
        }
        PhotoChange.CHANGED
    }
    replaced
        ?.takeIf { it != photoID }
        ?.let { old ->
            runCatching { Images.storage.delete(ImageKind.WORKOUT, old) }
                .onFailure { log.warn("couldn't delete workout photo {}", old, it) }
        }
    return change
}
