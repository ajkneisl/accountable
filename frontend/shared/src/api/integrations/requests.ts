import { request, type ApiConfig } from "../http"
import type { UploadFile } from "../user/requests"

/**
 * Configuration status of a single integration for the authenticated user.
 */
export interface IntegrationStatus {
    name: string
    enabled: boolean
    externalID: string | null
    /** Ms epoch of the last upstream refresh; null when not enabled or never fetched. */
    lastFetched: number | null
}

/**
 * A day's integration data plus, for today, when it was last refreshed upstream.
 * `data` is the provider-specific payload and is left untyped here.
 */
export interface IntegrationDayResponse {
    data: unknown
    lastFetched: number | null
}

/**
 * One day of stored integration data. Discriminated by `type`, matching the backend's
 * polymorphic `IntegrationData` serialization. `date` is the UTC-day start in ms epoch.
 */
export type IntegrationHistoryDay =
    | { type: "github"; date: number; commits: number }
    | {
          type: "leetcode"
          date: number
          easy: number
          medium: number
          hard: number
      }
    | {
          type: "apple_fitness"
          date: number
          calories: number
          workouts: number
      }
    | { type: "apple_sleep"; date: number; minutes: number }
    | { type: "apple_steps"; date: number; steps: number }
    | { type: "apple_distance"; date: number; meters: number }
    | { type: "screen_time"; date: number; minutes: number }
    | {
          type: "chess_com"
          date: number
          /** Games finished that day; the ones neither won nor drawn were lost. */
          games: number
          wins: number
          draws: number
      }

/**
 * GET /api/integrations/{name}/history?days={n} — stored per-day data for the last {days}
 * calendar days (default 14), most-recent day first. Read-only; never triggers an upstream refresh.
 */
export function getIntegrationHistory(
    config: ApiConfig,
    name: string,
    days = 14
): Promise<IntegrationHistoryDay[]> {
    return request(
        config,
        "GET",
        `/integrations/${encodeURIComponent(name)}/history?days=${days}`,
        undefined,
        { auth: true }
    )
}

/** GET /api/integrations — list every supported integration with the user's connection state. */
export function listIntegrations(
    config: ApiConfig
): Promise<IntegrationStatus[]> {
    return request(config, "GET", "/integrations", undefined, { auth: true })
}

/**
 * POST /api/integrations/refresh — refresh every enabled integration at once. The backend skips
 * any integration refreshed within the last 5 minutes, so calling this repeatedly is cheap.
 * Resolves to the updated status list (with new `lastFetched` times).
 */
export function refreshAllIntegrations(
    config: ApiConfig
): Promise<IntegrationStatus[]> {
    return request(config, "POST", "/integrations/refresh", undefined, {
        auth: true
    })
}

/**
 * GET /api/integrations/{name}?date={ms} — fetch a day's data. When {date} is today
 * (the default) and the stored row is missing or stale, the backend refreshes it from
 * upstream before responding.
 */
export function getIntegration(
    config: ApiConfig,
    name: string,
    date: number = Date.now()
): Promise<IntegrationDayResponse> {
    return request(
        config,
        "GET",
        `/integrations/${encodeURIComponent(name)}?date=${date}`,
        undefined,
        { auth: true }
    )
}

/** POST /api/integrations/{name} — link {name} to an upstream account. */
export function enableIntegration(
    config: ApiConfig,
    name: string,
    externalID: string
): Promise<void> {
    return request(
        config,
        "POST",
        `/integrations/${encodeURIComponent(name)}`,
        { externalID },
        { auth: true, expectJson: false }
    )
}

/** DELETE /api/integrations/{name} — disconnect {name}. */
export function disableIntegration(
    config: ApiConfig,
    name: string
): Promise<void> {
    return request(
        config,
        "DELETE",
        `/integrations/${encodeURIComponent(name)}`,
        undefined,
        { auth: true, expectJson: false }
    )
}

/** Recognized Apple Workout types. Matches the backend enum. */
export type WorkoutType =
    | "RUN"
    | "WALK"
    | "HIKE"
    | "CYCLING"
    | "SWIM"
    | "WEIGHTLIFTING"
    | "CORE"
    | "HIIT"
    | "YOGA"
    | "PILATES"
    | "ROWING"
    | "ELLIPTICAL"
    | "STAIRS"
    | "DANCE"
    | "BOXING"
    | "CLIMBING"
    | "TENNIS"
    | "SOCCER"
    | "BASKETBALL"
    | "PICKLEBALL"
    | "VOLLEYBALL"
    | "GOLF"
    | "SNOW_SPORTS"
    | "OTHER"

/** Where a workout row came from. `APPLE` rows are imported from Apple Health. */
export type WorkoutSource = "MANUAL" | "APPLE"

/**
 * What a recorded workout carries to show it really happened, as Apple Health
 * or Health Connect recorded it. Every field is optional: an iPhone without a
 * watch records no heart rate, and a strength workout has no distance.
 */
export interface WorkoutProof {
    /** Average heart rate, in beats per minute. */
    heartRateAvg?: number | null
    /** Highest heart rate, in beats per minute. */
    heartRateMax?: number | null
    distanceMeters?: number | null
    /** What recorded it, such as "Apple Watch". */
    device?: string | null
    /** The app that recorded it, such as "Workout" or "Strava". */
    sourceApp?: string | null
}

/** A single Apple Fitness workout as stored on the backend. */
export interface Workout {
    id: string
    type: WorkoutType
    durationMin: number
    calories: number
    happenedAt: number
    source: WorkoutSource
    /** Its photo, for {@link workoutPhotoUrl}: a manual workout's proof, or one added to a recorded one. */
    photoID?: string | null
    /** What a recorded workout carries as proof. */
    proof?: WorkoutProof | null
    /** What its owner wrote about it; absent or null for nothing. */
    caption?: string | null
}

/** Longest caption the server accepts on a workout, in characters. */
export const MAX_CAPTION = 280

export interface LogWorkoutRequest {
    type: WorkoutType
    durationMin: number
    calories: number
    /** Ms epoch when the workout occurred. Defaults to now if omitted. */
    happenedAt?: number
    /** Something to say about it, shown on its card; blank or omitted for none. */
    caption?: string
}

/** GET /api/integrations/apple_fitness/workouts?date={ms} — workouts for that calendar day. */
export function listWorkouts(
    config: ApiConfig,
    date: number = Date.now()
): Promise<Workout[]> {
    return request(
        config,
        "GET",
        `/integrations/apple_fitness/workouts?date=${date}`,
        undefined,
        { auth: true }
    )
}

/**
 * POST /api/integrations/apple_fitness/workouts — manually log a workout, with
 * a photo as proof (required): a Blob on the web, an {@link UploadFile} in the
 * app. The server shrinks the photo and drops its metadata.
 */
export function logWorkout(
    config: ApiConfig,
    body: LogWorkoutRequest,
    photo: Blob | UploadFile
): Promise<Workout> {
    const form = new FormData()
    form.append("workout", JSON.stringify(body))
    form.append("photo", photo as Blob)
    return request(
        config,
        "POST",
        "/integrations/apple_fitness/workouts",
        form,
        { auth: true }
    )
}

/** The URL of a workout's photo. Each photo has its own ID, so it's cached for good. */
export function workoutPhotoUrl(config: ApiConfig, photoID: string): string {
    const baseUrl = config.baseUrl.replace(/\/$/, "")
    return `${baseUrl}/images/workouts/${encodeURIComponent(photoID)}`
}

/** DELETE /api/integrations/apple_fitness/workouts/{id} — remove a workout. */
export function deleteWorkout(config: ApiConfig, id: string): Promise<void> {
    return request(
        config,
        "DELETE",
        `/integrations/apple_fitness/workouts/${encodeURIComponent(id)}`,
        undefined,
        { auth: true, expectJson: false }
    )
}

/** One Apple Health workout to import. `externalID` is the HealthKit UUID. */
export interface ImportedWorkout {
    externalID: string
    type: WorkoutType
    durationMin: number
    calories: number
    happenedAt: number
    /** Heart rate and the like, as Health recorded them. */
    proof?: WorkoutProof
}

/**
 * POST /api/integrations/apple_fitness/workouts/import — import Apple Health
 * workouts (at most 500 per call). Already-imported UUIDs are skipped, so this
 * is safe to repeat. Resolves to how many were new.
 */
export function importWorkouts(
    config: ApiConfig,
    workouts: ImportedWorkout[]
): Promise<{ imported: number }> {
    return request(
        config,
        "POST",
        "/integrations/apple_fitness/workouts/import",
        { workouts },
        { auth: true }
    )
}

/**
 * POST /api/integrations/apple_fitness/workouts/deleted — remove imported
 * workouts that were deleted from Apple Health, by HealthKit UUID (at most 500
 * per call). UUIDs never imported, or already removed, are skipped, so this is
 * safe to repeat. Resolves to how many were removed.
 */
export function removeDeletedWorkouts(
    config: ApiConfig,
    externalIDs: string[]
): Promise<{ removed: number }> {
    return request(
        config,
        "POST",
        "/integrations/apple_fitness/workouts/deleted",
        { externalIDs },
        { auth: true }
    )
}

/**
 * One day's Apple Health sleep total. `endedAt` (ms epoch) is when that day's
 * last sleep ended and decides which local day the total counts toward.
 */
export interface ImportedSleepDay {
    endedAt: number
    minutes: number
}

/**
 * POST /api/integrations/apple_sleep/import — store per-day sleep totals (at
 * most 400 per call). Each day replaces what was stored for it, so this is safe
 * to repeat. Resolves to how many days were written.
 */
export function importSleep(
    config: ApiConfig,
    days: ImportedSleepDay[]
): Promise<{ imported: number }> {
    return request(
        config,
        "POST",
        "/integrations/apple_sleep/import",
        { days },
        { auth: true }
    )
}

/**
 * One day's Apple Health step total. `day` is any ms epoch inside that day
 * (the app sends local noon) and decides which local day the total counts toward.
 */
export interface ImportedStepsDay {
    day: number
    steps: number
}

/**
 * POST /api/integrations/apple_steps/import — store per-day step totals (at
 * most 400 per call). Each day replaces what was stored for it, so this is safe
 * to repeat. Resolves to how many days were written.
 */
export function importSteps(
    config: ApiConfig,
    days: ImportedStepsDay[]
): Promise<{ imported: number }> {
    return request(
        config,
        "POST",
        "/integrations/apple_steps/import",
        { days },
        { auth: true }
    )
}

/**
 * One day's Apple Health walking and running distance, in metres. `day` is any
 * ms epoch inside that day (the app sends local noon) and decides which local
 * day the total counts toward.
 */
export interface ImportedDistanceDay {
    day: number
    meters: number
}

/**
 * POST /api/integrations/apple_distance/import — store per-day distance totals
 * (at most 400 per call). Each day replaces what was stored for it, so this is
 * safe to repeat. Resolves to how many days were written.
 */
export function importDistance(
    config: ApiConfig,
    days: ImportedDistanceDay[]
): Promise<{ imported: number }> {
    return request(
        config,
        "POST",
        "/integrations/apple_distance/import",
        { days },
        { auth: true }
    )
}

/**
 * One day's screen time in minutes. `day` is any ms epoch inside that day (the
 * app sends local noon) and decides which local day the total counts toward.
 */
export interface ImportedScreenTimeDay {
    day: number
    minutes: number
}

/**
 * POST /api/integrations/screen_time/import — store per-day screen time totals
 * (at most 400 per call). A past day keeps the larger of its stored and posted
 * totals, while today takes the posted one, so this is safe to repeat. Resolves
 * to how many days' totals changed.
 */
export function importScreenTime(
    config: ApiConfig,
    days: ImportedScreenTimeDay[]
): Promise<{
    imported: number
    /**
     * Today's total from which the phone should report more use straight
     * away, so a nearly-used-up limit is warned about in time; null for no
     * hurry, absent from older servers.
     */
    urgentFromMinutes?: number | null
}> {
    return request(
        config,
        "POST",
        "/integrations/screen_time/import",
        { days },
        { auth: true }
    )
}

/** A token the phone's Screen Time extension posts with; see {@link screenTimeToken}. */
export interface ScreenTimeToken {
    token: string
    /** Ms epoch the token stops working. */
    expiresAt: number
}

/**
 * POST /api/integrations/screen_time/token — a long-lived token accepted only by
 * {@link importScreenTime}'s endpoint, for the iOS Screen Time extension, which
 * posts totals on its own but can't sign in or renew a session.
 */
export function screenTimeToken(config: ApiConfig): Promise<ScreenTimeToken> {
    return request(
        config,
        "POST",
        "/integrations/screen_time/token",
        undefined,
        { auth: true }
    )
}
