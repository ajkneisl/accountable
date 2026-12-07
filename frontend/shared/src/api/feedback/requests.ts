import type { AdminUser } from "../admin/requests"
import { request, type ApiConfig } from "../http"

/** What feedback is about. */
export type FeedbackKind = "BUG" | "IDEA" | "OTHER"

/** Longest feedback message the server accepts, in characters. */
export const MAX_FEEDBACK = 2000

export interface SendFeedbackRequest {
    kind: FeedbackKind
    message: string
    /** The app's version and build, e.g. `1.5.0 (55)`. */
    appVersion?: string
    /** `ios`, `android` or `web`. */
    platform?: string
}

/**
 * POST /api/feedback — send feedback to the people who run Beacc. Refused
 * with a 429 after a handful in an hour.
 */
export function sendFeedback(
    config: ApiConfig,
    feedback: SendFeedbackRequest
): Promise<void> {
    return request(config, "POST", "/feedback", feedback, {
        auth: true,
        expectJson: false
    })
}

/** Feedback as admins see it. */
export interface AdminFeedback {
    id: string
    kind: FeedbackKind
    message: string
    appVersion?: string | null
    platform?: string | null
    /** ms epoch */
    createdAt: number
    /** Who sent it, as they are now. */
    from: AdminUser
    archivedAt?: number | null
    /** The archiving admin's username, if they still have an account. */
    archivedBy?: string | null
}

/** GET /api/admin/feedback — open feedback newest first, or recently archived. */
export function listFeedback(
    config: ApiConfig,
    archived = false
): Promise<AdminFeedback[]> {
    return request(
        config,
        "GET",
        `/admin/feedback?archived=${archived}`,
        undefined,
        { auth: true }
    )
}

/** PUT or DELETE /api/admin/feedback/{id}/archive — file feedback away, or bring it back. */
export function archiveFeedback(
    config: ApiConfig,
    id: string,
    archived: boolean
): Promise<void> {
    return request(
        config,
        archived ? "PUT" : "DELETE",
        `/admin/feedback/${encodeURIComponent(id)}/archive`,
        undefined,
        { auth: true, expectJson: false }
    )
}
