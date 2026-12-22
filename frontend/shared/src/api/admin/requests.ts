import { request, type ApiConfig } from "../http"
import type { ReportReason } from "../user/requests"

/** What a moderator did about a report. */
export type ReportResolution =
    | "DISMISSED"
    | "PICTURE_REMOVED"
    | "USERNAME_RESET"
    | "BIO_CLEARED"
    | "COMMENT_DELETED"
    | "PHOTO_REMOVED"
    | "POST_DELETED"
    | "CAPTION_REMOVED"

/** What a moderator can do about a report. */
export type ReportAction =
    | "DISMISS"
    | "REMOVE_PICTURE"
    | "RESET_USERNAME"
    | "CLEAR_BIO"
    | "DELETE_COMMENT"
    | "REMOVE_PHOTO"
    | "DELETE_POST"
    | "REMOVE_CAPTION"

/** A person as the admin pages show them, as they are now. */
export interface AdminUser {
    userID: string
    username: string
    avatarVersion?: number | null
    bio?: string | null
}

/** A report as moderators see it. */
export interface AdminReport {
    id: string
    reason: ReportReason
    /** ms epoch */
    createdAt: number
    /** The reported person as they are now. */
    reported: AdminUser
    reporter: AdminUser
    /** Their username when they were reported. */
    reportedUsername: string
    /** The reported picture's version; null for other reports. */
    reportedAvatarVersion?: number | null
    /** The reported bio's text; null for other reports. */
    reportedBio?: string | null
    /**
     * The reported comment's text, empty if it was only photos; null for other
     * reports. A reported picture or workout photo is fetched with {@link getReportPicture}.
     */
    reportedComment?: string | null
    /**
     * The reported workout caption, or the reported update's text, empty if it
     * was only photos; null for other reports.
     */
    reportedPostText?: string | null
    /**
     * How many photos the reported update or comment had; each one's copy is
     * fetched with {@link getReportPicture} and its index.
     */
    reportedPhotoCount?: number
    details?: string | null
    /**
     * The reported picture, name or bio has since been replaced, or the comment
     * or photo is gone, so it can't be taken down.
     */
    changedSince: boolean
    resolution?: ReportResolution | null
    resolvedAt?: number | null
    /** The resolving moderator's username, if they still have an account. */
    resolvedBy?: string | null
}

/**
 * GET /api/admin/reports — open reports oldest first, or with [resolved] the
 * most recently resolved ones.
 */
export function listReports(
    config: ApiConfig,
    resolved = false
): Promise<AdminReport[]> {
    return request(
        config,
        "GET",
        `/admin/reports?resolved=${resolved}`,
        undefined,
        { auth: true }
    )
}

/**
 * GET /api/admin/reports/{id}/picture — the copy kept when it was reported;
 * for an update or comment, its [index]th photo.
 */
export function getReportPicture(
    config: ApiConfig,
    id: string,
    index = 0
): Promise<Blob> {
    return request(
        config,
        "GET",
        `/admin/reports/${encodeURIComponent(id)}/picture?index=${index}`,
        undefined,
        { auth: true, expectBlob: true }
    )
}

/**
 * POST /api/admin/reports/{id}/resolve — act on a report. Closes every other
 * open report about the same picture or name too.
 */
export function resolveReport(
    config: ApiConfig,
    id: string,
    action: ReportAction
): Promise<void> {
    return request(
        config,
        "POST",
        `/admin/reports/${encodeURIComponent(id)}/resolve`,
        { action },
        { auth: true, expectJson: false }
    )
}

/** DELETE /api/admin/users/{id} — delete an account and all its data. */
export function deleteUserAsAdmin(
    config: ApiConfig,
    userID: string
): Promise<void> {
    return request(
        config,
        "DELETE",
        `/admin/users/${encodeURIComponent(userID)}`,
        undefined,
        { auth: true, expectJson: false }
    )
}

/** How many people (or things) have a name: an integration, or a platform. */
export interface CountEntry {
    name: string
    count: number
}

/** People counts; "active" means they used the app or website within the window. */
export interface UserStats {
    total: number
    new7d: number
    new30d: number
    active1d: number
    active7d: number
    active30d: number
}

/** Totals of what people have made. */
export interface ContentStats {
    goals: number
    habits: number
    checkins: number
    checkins7d: number
    competitions: number
    competitionMembers: number
    feedPosts: number
    feedLikes: number
}

/** Someone in the recently active list. */
export interface ActiveUser {
    userID: string
    username: string
    /** ms epoch */
    lastActiveAt?: number | null
    createdAt: number
    isAdmin: boolean
    avatarVersion?: number | null
}

/** The numbers on the admin overview. */
export interface AdminStats {
    generatedAt: number
    users: UserStats
    content: ContentStats
    /** People with each integration connected, most first. */
    integrations: CountEntry[]
    /** People with push set up per platform ("IOS" | "ANDROID"). */
    platforms: CountEntry[]
    openReports: number
    /** Most recently active first. */
    recentlyActive: ActiveUser[]
}

/** GET /api/admin/stats */
export function getAdminStats(config: ApiConfig): Promise<AdminStats> {
    return request(config, "GET", "/admin/stats", undefined, { auth: true })
}
