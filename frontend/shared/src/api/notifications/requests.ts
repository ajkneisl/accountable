import { request, type ApiConfig } from "../http"

/**
 * The notifications a user can switch off, sent at their local time unless noted:
 * - GOALS_STATUS: 5pm, how today's goals and habits stand
 * - STREAK_RISK: 9pm, a streak that ends at midnight unless today is finished
 * - COMPETITION_RECAP: Monday 9am, where they finished last week, all competitions in one push
 * - FEED_LIKES: as it happens, someone liked one of their feed updates
 * - COMPETITION_STANDINGS: 1pm Tuesday to Sunday, where they stand this week
 * - WORKOUT_PROGRESS: as it happens, workout goal progress after a workout
 * - STEPS_CLOSE: as it happens, a step goal is nearly met
 * - FEED_COMMENTS: as it happens, a comment on their update, or one they commented on
 * - FEED_MENTIONS: as it happens, someone mentioned them in a comment or update
 * - SCREEN_TIME_CLOSE: as it happens, while on the phone, a screen time limit is nearly used up
 */
export type NotificationKind =
    | "GOALS_STATUS"
    | "STREAK_RISK"
    | "COMPETITION_RECAP"
    | "FEED_LIKES"
    | "COMPETITION_STANDINGS"
    | "WORKOUT_PROGRESS"
    | "STEPS_CLOSE"
    | "FEED_COMMENTS"
    | "FEED_MENTIONS"
    | "SCREEN_TIME_CLOSE"

export interface NotificationSettings {
    /** Whether each kind is on; every kind is present in a response. */
    enabled: Record<NotificationKind, boolean>
}

/** The push service a device token belongs to: APNs or FCM. */
export type PushPlatform = "ios" | "android"

/**
 * PUT /api/notifications/devices — start pushing to this device. [sandbox]
 * hints that it's a development build; the server corrects a wrong guess
 * (iOS only). [platform] says whose token it is.
 */
export function registerPushDevice(
    config: ApiConfig,
    token: string,
    sandbox: boolean,
    platform: PushPlatform = "ios"
): Promise<void> {
    return request(
        config,
        "PUT",
        "/notifications/devices",
        { token, sandbox, platform },
        { auth: true, expectJson: false }
    )
}

/**
 * DELETE /api/notifications/devices/{token} — stop pushing to this device.
 * Needs no session, so it works after the server has already ended one.
 */
export function unregisterPushDevice(
    config: ApiConfig,
    token: string
): Promise<void> {
    return request(
        config,
        "DELETE",
        `/notifications/devices/${encodeURIComponent(token)}`,
        undefined,
        { expectJson: false }
    )
}

/** GET /api/notifications/settings — which notifications are on. */
export function getNotificationSettings(
    config: ApiConfig
): Promise<NotificationSettings> {
    return request(config, "GET", "/notifications/settings", undefined, {
        auth: true
    })
}

/** PUT /api/notifications/settings — switch kinds on or off; omitted kinds are left alone. */
export function updateNotificationSettings(
    config: ApiConfig,
    enabled: Partial<Record<NotificationKind, boolean>>
): Promise<NotificationSettings> {
    return request(
        config,
        "PUT",
        "/notifications/settings",
        { enabled },
        { auth: true }
    )
}
