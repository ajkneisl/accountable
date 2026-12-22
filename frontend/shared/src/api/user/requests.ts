import { request, type ApiConfig } from "../http"
import type { User } from "../model/user"
import type { SignInProvider, TokenResponse } from "../auth/requests"
import type { HabitColor } from "../habits/requests"

/**
 * A response to retrieving yourself.
 *
 * @param email The user's email.
 */
export interface SelfResponse extends User {
    email: string
    /** The user's IANA timezone id, used to bucket their data by local day. */
    timezone: string
    /** The color that stands for them in competitions; a default until they pick one. */
    color: HabitColor
    /** Whether others see the specifics on their feed updates, or only totals. */
    feedDetails: boolean
    /** For their profile picture's URL ({@link avatarUrl}); absent if they have none. */
    avatarVersion?: number | null
    /** Whether they can moderate on the website. */
    isAdmin?: boolean
    /** What they wrote about themselves for their profile; absent if they haven't. */
    bio?: string | null
    /** Whether their personal goals show on their profile; absent from older servers. */
    profileGoals?: boolean
    /** Whether they have a password, or only Apple or Google; absent from older servers. */
    hasPassword?: boolean
    /** The Apple and Google accounts that sign in to theirs. */
    signInMethods?: { provider: SignInProvider; email?: string | null }[]
}

/**
 * A fresh identity token from an Apple or Google account connected to the
 * user's, in place of their password, to confirm a change to the account.
 */
export interface IdentityProof {
    provider: SignInProvider
    idToken: string
}

/** The body's `currentPassword`, or `proof` for an account confirmed with Apple or Google. */
function confirmation(by: string | IdentityProof) {
    return typeof by === "string" ? { currentPassword: by } : { proof: by }
}

/** Longest bio the server accepts, in characters. */
export const MAX_BIO = 160

/**
 * Someone's profile, as those who share a competition with them (and they
 * themselves) see it.
 */
export interface Profile extends User {
    /** The color that stands for them in competitions. */
    color: HabitColor
    /** For their profile picture's URL ({@link avatarUrl}); absent if they have none. */
    avatarVersion?: number | null
    /** What they wrote about themselves; absent if they haven't. */
    bio?: string | null
    /**
     * Whether their profile's activity includes what their personal goals
     * earned; absent from older servers.
     */
    showsGoals?: boolean
}

/**
 * GET /api/users/{userID}/profile — yours, or that of someone you share a
 * competition with. Anyone else's is a "does not exist" error.
 */
export function getProfile(
    config: ApiConfig,
    userID: string
): Promise<Profile> {
    return request(
        config,
        "GET",
        `/users/${encodeURIComponent(userID)}/profile`,
        undefined,
        { auth: true }
    )
}

/**
 * PUT /api/user/bio — set the authenticated user's bio; blank clears it.
 * Resolves to the bio as stored (trimmed), or null if it was cleared.
 */
export async function updateBio(
    config: ApiConfig,
    bio: string
): Promise<string | null> {
    const res: { bio?: string | null } = await request(
        config,
        "PUT",
        "/user/bio",
        { bio },
        { auth: true }
    )
    return res.bio ?? null
}

/**
 * Get the current authorized user.
 *
 * @param config API
 */
export function getSelf(config: ApiConfig): Promise<SelfResponse> {
    return request(config, "GET", "/user", undefined, { auth: true })
}

/** The browser's IANA timezone id (e.g. "America/Chicago"), or "UTC" if unavailable. */
export function browserTimezone(): string {
    try {
        return Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC"
    } catch {
        return "UTC"
    }
}

/** PUT /api/user/timezone — set the authenticated user's IANA timezone. */
export function updateTimezone(
    config: ApiConfig,
    timezone: string
): Promise<void> {
    return request(
        config,
        "PUT",
        "/user/timezone",
        { timezone },
        { auth: true, expectJson: false }
    )
}

/**
 * Ensure the backend has the user's current browser timezone, correcting accounts created before a
 * timezone was captured (the cause of data landing on the wrong day). PUTs only when [current]
 * differs from the browser zone. Best-effort: failures are swallowed so they never block bootstrap.
 */
export async function syncTimezone(
    config: ApiConfig,
    current: string | undefined
): Promise<void> {
    const tz = browserTimezone()
    if (current === tz) return
    try {
        await updateTimezone(config, tz)
    } catch {
        // Non-fatal: a failed sync just leaves the existing zone in place.
    }
}

/**
 * Get a user.
 *
 * @param config API
 * @param username The username of the user to retrieve.
 */
export function getUser(config: ApiConfig, username: string): Promise<User> {
    return request(
        config,
        "GET",
        `/user/${encodeURIComponent(username)}`,
        undefined,
        { auth: true }
    )
}

/**
 * PUT /api/user/password — change the authenticated user's password, confirmed
 * by the current one; or set one, on an account made with Apple or Google,
 * confirmed by an {@link IdentityProof}. Every other session is signed out; the
 * returned tokens replace this device's.
 */
export function changePassword(
    config: ApiConfig,
    current: string | IdentityProof,
    newPassword: string
): Promise<TokenResponse> {
    return request(
        config,
        "PUT",
        "/user/password",
        { ...confirmation(current), newPassword },
        { auth: true }
    )
}

/** PUT /api/user/email — change the authenticated user's email, confirmed by their password or an {@link IdentityProof}. */
export function changeEmail(
    config: ApiConfig,
    current: string | IdentityProof,
    email: string
): Promise<void> {
    return request(
        config,
        "PUT",
        "/user/email",
        { ...confirmation(current), email },
        { auth: true, expectJson: false }
    )
}

/**
 * DELETE /api/user — permanently delete the authenticated user and all of
 * their data, confirmed by their password or an {@link IdentityProof}.
 */
export function deleteAccount(
    config: ApiConfig,
    current: string | IdentityProof
): Promise<void> {
    return request(config, "DELETE", "/user", confirmation(current), {
        auth: true,
        expectJson: false
    })
}

/** PUT /api/user/feed-details — set whether others see the specifics on this user's feed updates. */
export function updateFeedDetails(
    config: ApiConfig,
    enabled: boolean
): Promise<void> {
    return request(
        config,
        "PUT",
        "/user/feed-details",
        { enabled },
        { auth: true, expectJson: false }
    )
}

/** PUT /api/user/profile-goals — set whether the authenticated user's personal goals show on their profile. */
export function updateProfileGoals(
    config: ApiConfig,
    enabled: boolean
): Promise<void> {
    return request(
        config,
        "PUT",
        "/user/profile-goals",
        { enabled },
        { auth: true, expectJson: false }
    )
}

/** PUT /api/user/color — set the color that stands for the authenticated user in competitions. */
export function updateColor(
    config: ApiConfig,
    color: HabitColor
): Promise<void> {
    return request(
        config,
        "PUT",
        "/user/color",
        { color },
        { auth: true, expectJson: false }
    )
}

/**
 * The URL of [userID]'s profile picture at [avatarVersion], or null if they
 * have none. The version changes with every upload, so the image can be cached
 * for good.
 */
export function avatarUrl(
    config: ApiConfig,
    userID: string,
    avatarVersion: number | null | undefined
): string | null {
    if (avatarVersion == null) return null
    const baseUrl = config.baseUrl.replace(/\/$/, "")
    return `${baseUrl}/avatars/${userID}?v=${avatarVersion}`
}

/**
 * A file part for {@link uploadAvatar} in the app. Expo's fetch reads a
 * FormData file through `bytes()`; React Native's `{ uri, name, type }` isn't
 * supported there and fails before anything is sent.
 */
export interface UploadFile {
    name: string
    type: string
    bytes(): Promise<Uint8Array>
}

/**
 * PUT /api/user/avatar — set the user's profile picture: a Blob on the web,
 * an {@link UploadFile} in the app. The server crops it square and shrinks it.
 */
export function uploadAvatar(
    config: ApiConfig,
    picture: Blob | UploadFile
): Promise<{ avatarVersion: number }> {
    const form = new FormData()
    form.append("picture", picture as Blob)
    return request(config, "PUT", "/user/avatar", form, { auth: true })
}

/** DELETE /api/user/avatar — remove the user's profile picture. */
export function removeAvatar(config: ApiConfig): Promise<void> {
    return request(config, "DELETE", "/user/avatar", undefined, {
        auth: true,
        expectJson: false
    })
}

/**
 * What about a person is being reported. Comments and workout photos are
 * reported from the update they're on ({@link reportComment},
 * {@link reportWorkoutPhoto}).
 */
export type ReportReason =
    | "AVATAR"
    | "USERNAME"
    | "BIO"
    | "COMMENT"
    | "WORKOUT_PHOTO"
    | "CAPTION"
    | "POST"

/**
 * POST /api/users/{userID}/report — report someone you share a competition
 * with for their profile picture, username or bio. Reporting the same thing twice
 * is accepted but only filed once.
 */
export function reportUser(
    config: ApiConfig,
    userID: string,
    reason: ReportReason,
    details?: string
): Promise<void> {
    return request(
        config,
        "POST",
        `/users/${encodeURIComponent(userID)}/report`,
        { reason, details },
        { auth: true, expectJson: false }
    )
}
