// HealthKit access for the Apple Health integration. Workouts are read on the
// device and posted to the backend's import endpoint, which dedupes them by
// HealthKit UUID, so a sync can always safely re-send an overlapping window.
// Workouts deleted from Health are found with an anchored query and removed
// from the backend too.
// Sleep is totalled per day on the device and posted as one figure per day,
// which replaces that day's stored total — so it's just as safe to re-send.
// Steps and distance work the same way, with HealthKit doing the per-day
// totalling.

import { isRunningInExpoGo } from "expo"
import {
    type ApiConfig,
    type ImportedDistanceDay,
    type ImportedSleepDay,
    type ImportedStepsDay,
    type ImportedWorkout,
    type WorkoutType,
    importDistance,
    importSleep,
    importSteps,
    importWorkouts,
    removeDeletedWorkouts
} from "@shared/index"
import {
    DAY_IMPORT_PAGE as SLEEP_IMPORT_PAGE,
    DAY_MS,
    IMPORT_PAGE,
    MAX_METERS_PER_DAY,
    MAX_STEPS_PER_DAY,
    type Span,
    localDayStart,
    sleepDays
} from "./days"

type HealthKit = typeof import("@kingstinct/react-native-healthkit")

const WORKOUTS = "HKWorkoutTypeIdentifier" as const
const SLEEP = "HKCategoryTypeIdentifierSleepAnalysis" as const
const STEPS = "HKQuantityTypeIdentifierStepCount" as const
/** Distance on foot: walking and running, not cycling or wheelchair. */
const DISTANCE = "HKQuantityTypeIdentifierDistanceWalkingRunning" as const
/** Read for a workout's proof: its average and highest heart rate. */
const HEART_RATE = "HKQuantityTypeIdentifierHeartRate" as const
const READ_TYPES = [
    WORKOUTS,
    "HKQuantityTypeIdentifierActiveEnergyBurned",
    SLEEP,
    STEPS,
    DISTANCE,
    HEART_RATE
] as const

/**
 * Workouts newer than this get their heart rate read as proof. It's a query
 * per workout, so a backfill of years doesn't make thousands; the feed only
 * shows the last couple of days anyway.
 */
const PROOF_WINDOW_MS = 7 * DAY_MS

let healthKit: HealthKit | null | undefined

/**
 * The HealthKit module, or null where it can't run. Expo Go doesn't include it,
 * and touching it there throws, so it's loaded on demand.
 */
function getHealthKit(): HealthKit | null {
    if (healthKit === undefined) {
        try {
            healthKit = isRunningInExpoGo()
                ? null
                : (require("@kingstinct/react-native-healthkit") as HealthKit)
            if (healthKit && !healthKit.isHealthDataAvailable())
                healthKit = null
        } catch {
            healthKit = null
        }
    }
    return healthKit
}

export function isAppleHealthSupported(): boolean {
    return getHealthKit() !== null
}

/**
 * Show the HealthKit permission sheet. iOS never reveals whether read access was
 * granted — a denied type simply returns no samples — so this can't fail on a
 * "no"; the sheet is only shown the first time.
 */
export async function requestAppleHealthAccess(): Promise<void> {
    const hk = getHealthKit()
    if (!hk) throw new Error("Apple Health isn't available on this device.")
    await hk.requestAuthorization({ toRead: [...READ_TYPES] })
}

/**
 * Whether the permission sheet has already been answered for every type we read.
 * iOS won't say whether access was granted, so this is the closest it gets to
 * "connected" — it survives anything that wipes the app's own stored flag.
 */
export async function hasRequestedAppleHealthAccess(): Promise<boolean> {
    const hk = getHealthKit()
    if (!hk) return false
    try {
        const status = await hk.getRequestStatusForAuthorization({
            toRead: [...READ_TYPES]
        })
        return status === hk.AuthorizationRequestStatus.unnecessary
    } catch {
        return false
    }
}

/** What changed in Health: a workout or sleep ("data"), or steps. */
export type HealthChange = "data" | "steps"

// HealthKit keeps a single native callback per type, and reconfiguring
// background delivery drops it. So the native subscription is owned here, at
// module level, and fans out to any number of JS listeners: it's made once,
// remade after every reconfigure, and outlives whatever screens are mounted.
const changeListeners = new Set<(change: HealthChange) => void>()
let nativeSubs: { remove: () => unknown }[] = []
/** Changes that arrived before anything was listening, e.g. on a background wake. */
const undelivered = new Set<HealthChange>()

function emit(change: HealthChange): void {
    if (changeListeners.size === 0) undelivered.add(change)
    else changeListeners.forEach((listener) => listener(change))
}

function subscribeNative(hk: HealthKit): void {
    nativeSubs.forEach((sub) => void sub.remove())
    nativeSubs = [
        hk.subscribeToChanges(WORKOUTS, () => emit("data")),
        hk.subscribeToChanges(SLEEP, () => emit("data")),
        hk.subscribeToChanges(STEPS, () => emit("steps"))
    ]
}

let configuring: Promise<void> = Promise.resolve()

/**
 * Have iOS wake the app whenever a workout or sleep is saved to Health, even
 * after it was terminated, and for new steps too — which iOS delivers hourly
 * at most, whatever frequency is asked for. The native observer is registered
 * at launch from persisted config, so this only needs calling once per connect
 * (repeating it is harmless). Configuring drops the native callbacks, so they
 * are always subscribed again afterwards.
 */
export function enableBackgroundSync(): Promise<void> {
    const hk = getHealthKit()
    if (!hk) return Promise.resolve()
    const run = async () => {
        await hk.configureBackgroundTypes(
            [WORKOUTS, SLEEP, STEPS],
            hk.UpdateFrequency.immediate
        )
        subscribeNative(hk)
    }
    // One at a time, so a subscribe never lands between another's two steps.
    const next = configuring.then(run, run)
    configuring = next.catch(() => {})
    return next
}

/**
 * Start receiving Health changes without reconfiguring: on a launch, the
 * observers persisted by {@link enableBackgroundSync} are already running, and
 * this picks up the event that woke the app, which the native side holds until
 * JS subscribes. A no-op once subscribed.
 */
export function listenForHealthChanges(): void {
    const hk = getHealthKit()
    if (hk && nativeSubs.length === 0) subscribeNative(hk)
}

export async function disableBackgroundSync(): Promise<void> {
    nativeSubs.forEach((sub) => void sub.remove())
    nativeSubs = []
    undelivered.clear()
    await getHealthKit()?.clearBackgroundTypes()
}

/**
 * Call [onChange] when Health's workouts, sleep or steps change, including a
 * change that arrived before anything listened. Steps arrive every few minutes
 * while the app is open, so the caller will want to throttle those.
 */
export function onHealthChange(
    onChange: (change: HealthChange) => void
): () => void {
    changeListeners.add(onChange)
    const missed = [...undelivered]
    undelivered.clear()
    missed.forEach(onChange)
    return () => void changeListeners.delete(onChange)
}

/** HealthKit activity → the backend's coarse workout types. */
function workoutType(hk: HealthKit, activity: number): WorkoutType {
    const t = hk.WorkoutActivityType
    switch (activity) {
        case t.running:
        case t.trackAndField:
        case t.wheelchairRunPace:
            return "RUN"
        case t.walking:
        case t.wheelchairWalkPace:
            return "WALK"
        case t.hiking:
            return "HIKE"
        case t.cycling:
        case t.handCycling:
            return "CYCLING"
        case t.swimming:
        case t.waterFitness:
            return "SWIM"
        case t.traditionalStrengthTraining:
        case t.functionalStrengthTraining:
            return "WEIGHTLIFTING"
        case t.coreTraining:
            return "CORE"
        case t.highIntensityIntervalTraining:
        case t.mixedCardio:
        case t.mixedMetabolicCardioTraining:
        case t.crossTraining:
        case t.jumpRope:
            return "HIIT"
        case t.yoga:
            return "YOGA"
        case t.pilates:
        case t.barre:
            return "PILATES"
        case t.rowing:
            return "ROWING"
        case t.elliptical:
            return "ELLIPTICAL"
        case t.stairClimbing:
        case t.stairs:
        case t.stepTraining:
            return "STAIRS"
        case t.dance:
        case t.danceInspiredTraining:
        case t.cardioDance:
        case t.socialDance:
            return "DANCE"
        case t.boxing:
        case t.kickboxing:
        case t.martialArts:
            return "BOXING"
        case t.climbing:
            return "CLIMBING"
        case t.tennis:
            return "TENNIS"
        case t.soccer:
            return "SOCCER"
        case t.basketball:
            return "BASKETBALL"
        case t.pickleball:
            return "PICKLEBALL"
        case t.volleyball:
            return "VOLLEYBALL"
        case t.golf:
            return "GOLF"
        case t.downhillSkiing:
        case t.crossCountrySkiing:
        case t.snowboarding:
        case t.snowSports:
            return "SNOW_SPORTS"
        default:
            return "OTHER"
    }
}

function minutes(q: { unit: string; quantity: number }): number {
    switch (q.unit) {
        case "min":
            return q.quantity
        case "hr":
            return q.quantity * 60
        default:
            return q.quantity / 60
    }
}

/** A heart rate statistic in beats per minute, or null if there's none. */
function bpm(q?: { unit: string; quantity: number }): number | null {
    if (!q || !(q.quantity > 0)) return null
    return Math.round(q.unit === "count/s" ? q.quantity * 60 : q.quantity)
}

/** A distance in meters; 0 if there's none. */
function meters(q?: { unit: string; quantity: number }): number {
    if (!q) return 0
    switch (q.unit) {
        case "km":
            return q.quantity * 1000
        case "mi":
            return q.quantity * 1609.344
        case "ft":
            return q.quantity * 0.3048
        case "yd":
            return q.quantity * 0.9144
        default:
            return q.quantity
    }
}

function kilocalories(q?: { unit: string; quantity: number }): number {
    if (!q) return 0
    return q.unit === "J"
        ? q.quantity / 4184
        : q.unit === "kJ"
          ? q.quantity / 4.184
          : q.quantity
}

export async function syncAppleHealthWorkouts(
    api: ApiConfig,
    since: number
): Promise<number> {
    const hk = getHealthKit()
    if (!hk) return 0

    const proxies = await hk.queryWorkoutSamples({
        limit: 0,
        ascending: true,
        filter: { date: { startDate: new Date(since) } }
    })

    // Copy each proxy to plain data and release the native HKWorkout once its
    // heart rate has been read.
    const proofSince = Date.now() - PROOF_WINDOW_MS
    const workouts: ImportedWorkout[] = await Promise.all(
        proxies.map(async (proxy) => {
            const w = proxy.toJSON()
            const happenedAt = new Date(w.startDate).getTime()
            const heart =
                happenedAt >= proofSince
                    ? await proxy
                          .getStatistic(HEART_RATE, "count/min")
                          .catch(() => undefined)
                    : undefined
            proxy.dispose()
            const distance = meters(w.totalDistance)
            return {
                externalID: w.uuid,
                type: workoutType(hk, w.workoutActivityType),
                durationMin: Math.round(minutes(w.duration)),
                calories: Math.round(kilocalories(w.totalEnergyBurned)),
                happenedAt,
                proof: {
                    heartRateAvg: bpm(heart?.averageQuantity),
                    heartRateMax: bpm(heart?.maximumQuantity),
                    distanceMeters: distance > 0 ? Math.round(distance) : null,
                    device: w.device?.name ?? w.device?.model ?? null,
                    sourceApp: w.sourceRevision?.source?.name ?? null
                }
            }
        })
    )

    let imported = 0
    for (let i = 0; i < workouts.length; i += IMPORT_PAGE) {
        const res = await importWorkouts(
            api,
            workouts.slice(i, i + IMPORT_PAGE)
        )
        imported += res.imported
    }
    return imported
}

/**
 * Most workouts and deletions read per anchored query. A first run, with no
 * anchor yet, walks every workout in Health, so it's read a page at a time.
 */
const ANCHOR_PAGE = 500

/**
 * Remove the workouts that were deleted from Health since [anchor] (an opaque
 * HealthKit anchor from the last call, or null the first time). Resolves to the
 * anchor to pass next time, and how many workouts were removed. On a failure it
 * rejects, and the caller keeps the old anchor, so the same deletions are
 * reported again next time (removing is idempotent).
 *
 * HealthKit only reports deletions made after an anchor was taken, so a first
 * call removes nothing: it only takes the anchor.
 */
export async function syncAppleHealthDeletions(
    api: ApiConfig,
    anchor: string | null
): Promise<{ anchor: string | null; removed: number }> {
    const hk = getHealthKit()
    if (!hk) return { anchor, removed: 0 }

    let next = anchor ?? undefined
    const deleted: string[] = []
    for (;;) {
        const page = await hk.queryWorkoutSamplesWithAnchor({
            limit: ANCHOR_PAGE,
            anchor: next
        })
        // Only deletions matter here; new workouts come in through the import.
        page.workouts.forEach((w) => w.dispose())
        page.deletedSamples.forEach((s) => deleted.push(s.uuid))
        const advanced = page.newAnchor !== next
        next = page.newAnchor
        // The limit covers samples and deletions together.
        const count = page.workouts.length + page.deletedSamples.length
        if (count < ANCHOR_PAGE || !advanced) break
    }

    let removed = 0
    for (let i = 0; i < deleted.length; i += IMPORT_PAGE) {
        const res = await removeDeletedWorkouts(
            api,
            deleted.slice(i, i + IMPORT_PAGE)
        )
        removed += res.removed
    }
    return { anchor: next ?? null, removed }
}

/**
 * Import per-day sleep totals for every day from [since] (ms epoch) on. Resolves
 * to how many days were written. Counts time asleep (any stage); a day with no
 * asleep samples falls back to time in bed, which is all an iPhone without a
 * watch records.
 */
export async function syncAppleHealthSleep(
    api: ApiConfig,
    since: number
): Promise<number> {
    const hk = getHealthKit()
    if (!hk) return 0

    // Start a day early so a night already under way at [since] is read whole.
    const samples = await hk.queryCategorySamples(SLEEP, {
        limit: 0,
        ascending: true,
        filter: { date: { startDate: new Date(since - DAY_MS) } }
    })

    const stage = hk.CategoryValueSleepAnalysis
    const asleep: Span[] = []
    const inBed: Span[] = []
    for (const s of samples) {
        const span: Span = [
            new Date(s.startDate).getTime(),
            new Date(s.endDate).getTime()
        ]
        if (s.value === stage.inBed) inBed.push(span)
        else if (s.value !== stage.awake) asleep.push(span)
    }

    // Asleep wins over in bed; every day in the window is sent (see sleepDays).
    const days: ImportedSleepDay[] = sleepDays(asleep, inBed, since)

    let imported = 0
    for (let i = 0; i < days.length; i += SLEEP_IMPORT_PAGE) {
        const res = await importSleep(api, days.slice(i, i + SLEEP_IMPORT_PAGE))
        imported += res.imported
    }
    return imported
}

/**
 * Import per-day step totals for every day from [since] (ms epoch) on. Resolves
 * to how many days were written. HealthKit's cumulative sum dedupes steps a
 * watch and phone both counted, so each day's figure is already its total.
 */
export async function syncAppleHealthSteps(
    api: ApiConfig,
    since: number
): Promise<number> {
    const hk = getHealthKit()
    if (!hk) return 0

    const firstDay = localDayStart(since)
    const stats = await hk.queryStatisticsCollectionForQuantity(
        STEPS,
        ["cumulativeSum"],
        new Date(firstDay),
        { day: 1 },
        { filter: { date: { startDate: new Date(firstDay) } }, unit: "count" }
    )

    const days: ImportedStepsDay[] = []
    for (const s of stats) {
        if (!s.startDate) continue
        const start = localDayStart(new Date(s.startDate).getTime())
        if (start < firstDay) continue
        days.push({
            // Local noon, so a few hours' gap to the account's zone keeps the date.
            day: start + DAY_MS / 2,
            steps: Math.min(
                MAX_STEPS_PER_DAY,
                Math.round(s.sumQuantity?.quantity ?? 0)
            )
        })
    }

    let imported = 0
    for (let i = 0; i < days.length; i += SLEEP_IMPORT_PAGE) {
        const res = await importSteps(api, days.slice(i, i + SLEEP_IMPORT_PAGE))
        imported += res.imported
    }
    return imported
}

/**
 * Import per-day walking and running distance, in metres, for every day from
 * [since] (ms epoch) on. Resolves to how many days were written. Like steps,
 * HealthKit's cumulative sum dedupes what a watch and phone both measured.
 * There's no change subscription of its own: distance moves with steps, so it
 * syncs whenever they do.
 */
export async function syncAppleHealthDistance(
    api: ApiConfig,
    since: number
): Promise<number> {
    const hk = getHealthKit()
    if (!hk) return 0

    const firstDay = localDayStart(since)
    const stats = await hk.queryStatisticsCollectionForQuantity(
        DISTANCE,
        ["cumulativeSum"],
        new Date(firstDay),
        { day: 1 },
        { filter: { date: { startDate: new Date(firstDay) } }, unit: "m" }
    )

    const days: ImportedDistanceDay[] = []
    for (const s of stats) {
        if (!s.startDate) continue
        const start = localDayStart(new Date(s.startDate).getTime())
        if (start < firstDay) continue
        days.push({
            // Local noon, so a few hours' gap to the account's zone keeps the date.
            day: start + DAY_MS / 2,
            meters: Math.min(
                MAX_METERS_PER_DAY,
                Math.round(s.sumQuantity?.quantity ?? 0)
            )
        })
    }

    let imported = 0
    for (let i = 0; i < days.length; i += SLEEP_IMPORT_PAGE) {
        const res = await importDistance(
            api,
            days.slice(i, i + SLEEP_IMPORT_PAGE)
        )
        imported += res.imported
    }
    return imported
}
