import type { GoalPeriod } from "../goals/requests"
import type { HabitColor } from "../habits/requests"
import { request, type ApiConfig } from "../http"
import type { WorkoutProof, WorkoutType } from "../integrations/requests"
import type { UploadFile } from "../user/requests"

/** What a feed card says. `type` is the card's source. */
export type FeedDetail =
    | {
          type: "github"
          commits: number
          /** The busiest public repos. Empty if the person has turned details off. */
          repos: { repo: string; commits: number }[]
          /** Commits not named in `repos` or counted in `privateCommits`. */
          otherCommits: number
          /**
           * Private work, known only as a count from the person's GitHub
           * contribution graph. 0 or absent if there's none, or details are off.
           */
          privateCommits?: number
      }
    | {
          type: "leetcode"
          solved: number
          /** The first few problems. Empty if the person has turned details off. */
          solves: { title: string; difficulty: string }[]
          /** Problems not named in `solves`. */
          otherSolved: number
      }
    | {
          type: "apple_fitness"
          /** All three are null if the person has turned details off. */
          workoutType: WorkoutType | null
          durationMin: number | null
          calories: number | null
          /** Logged by hand rather than imported from Apple Health. Always present. */
          manual: boolean
          /**
           * Its photo, for {@link workoutPhotoUrl}: a manual workout's proof, or
           * one its owner added to a recorded workout ({@link setFeedPostPhoto}).
           * Shown even with details off.
           */
          photoID?: string | null
          /** What a recorded workout carries as proof. Shown even with details off. */
          proof?: WorkoutProof | null
          /** What its owner wrote about it ({@link setFeedPostCaption}). Shown even with details off. */
          caption?: string | null
      }
    | { type: "apple_steps"; steps: number }
    | { type: "apple_distance"; meters: number }
    | { type: "apple_sleep"; minutes: number }
    | { type: "screen_time"; minutes: number }
    | {
          type: "chess_com"
          games: number
          wins: number
          draws: number
          losses: number
      }
    | {
          /** An update the person wrote themselves ({@link postStatus}). */
          type: "status"
          /** Empty if it's only photos. */
          text: string
          /** Its photos, for {@link statusPhotoUrl}, in order; absent or empty if none. */
          photoIDs?: string[]
      }

/**
 * Every source this client can draw a card for: each `type` of {@link FeedDetail}.
 * It's sent with the feed request so the server leaves out cards from sources
 * added since, which an older app has no way to show.
 */
export const FEED_SOURCES: FeedDetail["type"][] = [
    "github",
    "leetcode",
    "chess_com",
    "apple_fitness",
    "apple_steps",
    "apple_distance",
    "apple_sleep",
    "screen_time",
    "status"
]

/** Longest written update the server accepts, in characters. */
export const MAX_STATUS = 500

/** Most photos one update can carry. */
export const MAX_STATUS_PHOTOS = 4

/** A goal's standing on a card. */
export interface FeedGoalChip {
    /** The competition it's from; both are null for your own personal goal. */
    competitionID: string | null
    competitionName: string | null
    metric: string
    period: GoalPeriod
    target: number
    value: number
    met: boolean
    /** The competition's emoji; absent or null for its first letter. */
    competitionIcon?: string | null
    /** For the competition's picture's URL, shown in place of its emoji. */
    competitionPictureVersion?: number | null
}

/** Longest comment the server accepts, in characters. */
export const MAX_COMMENT = 280

/** Most photos one comment can carry. */
export const MAX_COMMENT_PHOTOS = 4

/** A comment on a card, as the requesting user sees it. */
export interface FeedComment {
    id: string
    author: FeedPost["actor"]
    /** Empty if it's only photos. */
    text: string
    /** Its photos, for {@link statusPhotoUrl}, in order; absent from older servers. */
    photoIDs?: string[]
    /** ms epoch */
    createdAt: number
    /** Whether they may delete it: it's theirs, or it's on their card. */
    canDelete: boolean
    /**
     * Who its `@username`s name, of those the user can see; absent from older
     * servers. Any other `@` in the text is just text.
     */
    mentions?: FeedPost["actor"][]
    /** Hearts on it; absent from older servers. */
    likeCount?: number
    likedByMe?: boolean
}

/** Most people one comment can mention; any more stay plain text. */
export const MAX_MENTIONS = 10

/** One card, as the requesting user is allowed to see it. */
export interface FeedPost {
    id: string
    actor: {
        userID: string
        username: string
        color: HabitColor
        /** For their profile picture's URL ({@link avatarUrl}); absent if they have none. */
        avatarVersion?: number | null
    }
    integration: string
    /** The person's local date, `YYYY-MM-DD`. */
    day: string
    lastActivityAt: number
    detail: FeedDetail
    goals: FeedGoalChip[]
    likeCount: number
    likedByMe: boolean
    /** How many comments they can see on it; absent from older servers. */
    commentCount?: number
    /** The latest few of them, oldest first. */
    comments?: FeedComment[]
    /**
     * For a written update posted to one competition, that competition; absent
     * or null for one posted to the person's own feed, and for every other card.
     */
    competition?: {
        id: string
        name: string
        icon?: string | null
        pictureVersion?: number | null
    } | null
    /**
     * Who a written update's `@username`s name, of those the user can see;
     * absent from older servers. Any other `@` in the text is just text.
     */
    mentions?: FeedPost["actor"][]
}

export interface FeedResponse {
    posts: FeedPost[]
    /** Pass as `before` for the next page; null when there's nothing older. */
    nextCursor: string | null
}

export interface FeedLikeResponse {
    likeCount: number
    likedByMe: boolean
}

/**
 * GET /api/feed — the user's feed, newest activity first. With [actor], only
 * that person's updates, for their profile: what the feed shows of them, plus
 * what their personal goals earned if they show those on their profile.
 */
export function getFeed(
    config: ApiConfig,
    before?: string,
    actor?: string
): Promise<FeedResponse> {
    const query =
        `?sources=${FEED_SOURCES.join(",")}` +
        (before ? `&before=${encodeURIComponent(before)}` : "") +
        (actor ? `&actor=${encodeURIComponent(actor)}` : "")
    return request(config, "GET", `/feed${query}`, undefined, { auth: true })
}

/**
 * POST /api/feed — post an update: some text, up to {@link MAX_STATUS_PHOTOS}
 * photos (Blobs on the web, {@link UploadFile}s in the app), or both. With
 * [competitionID], only that competition's members see it; without, everyone
 * the user shares a competition with. Resolves to the card as stored.
 */
export function postStatus(
    config: ApiConfig,
    text: string,
    competitionID?: string | null,
    photos: (Blob | UploadFile)[] = []
): Promise<FeedPost> {
    const status = { text, competitionID: competitionID ?? null }
    if (photos.length === 0)
        return request(config, "POST", "/feed", status, { auth: true })
    const form = new FormData()
    form.append("status", JSON.stringify(status))
    for (const photo of photos) form.append("photo", photo as Blob)
    return request(config, "POST", "/feed", form, { auth: true })
}

/**
 * GET /api/feed/mentionable — who the user may @ in an update to
 * [competitionID]: its other members. Without one, to their own feed:
 * everyone they share a competition with.
 */
export function getStatusMentionable(
    config: ApiConfig,
    competitionID?: string | null
): Promise<MentionableResponse> {
    const query = competitionID
        ? `?competitionID=${encodeURIComponent(competitionID)}`
        : ""
    return request(config, "GET", `/feed/mentionable${query}`, undefined, {
        auth: true
    })
}

/** The URL of a photo on a written update or a comment. Each has its own ID, so it's cached for good. */
export function statusPhotoUrl(config: ApiConfig, photoID: string): string {
    const baseUrl = config.baseUrl.replace(/\/$/, "")
    return `${baseUrl}/images/posts/${encodeURIComponent(photoID)}`
}

/** POST /api/feed/{id}/report — report someone's written update to the moderators. */
export function reportStatus(
    config: ApiConfig,
    postID: string,
    details?: string
): Promise<void> {
    return request(
        config,
        "POST",
        `/feed/${encodeURIComponent(postID)}/report`,
        { details },
        { auth: true, expectJson: false }
    )
}

/** DELETE /api/feed/{id} — delete one of your own written updates. */
export function deleteStatus(config: ApiConfig, id: string): Promise<void> {
    return request(
        config,
        "DELETE",
        `/feed/${encodeURIComponent(id)}`,
        undefined,
        { auth: true, expectJson: false }
    )
}

/** PUT /api/feed/{id}/like — heart a card, your own included. Idempotent. */
export function likeFeedPost(
    config: ApiConfig,
    id: string
): Promise<FeedLikeResponse> {
    return request(config, "PUT", `/feed/${id}/like`, undefined, { auth: true })
}

/**
 * PUT /api/feed/{id}/photo — put a photo on your own card for a workout Apple
 * Health or Health Connect recorded, or replace the one it has: a Blob on the
 * web, an {@link UploadFile} in the app. It's optional there; a manual workout
 * keeps the photo it was logged with. Resolves to the new photo's ID.
 */
export function setFeedPostPhoto(
    config: ApiConfig,
    id: string,
    photo: Blob | UploadFile
): Promise<{ photoID: string }> {
    const form = new FormData()
    form.append("photo", photo as Blob)
    return request(config, "PUT", `/feed/${id}/photo`, form, { auth: true })
}

/** DELETE /api/feed/{id}/photo — take the photo off your own recorded workout's card. */
export function removeFeedPostPhoto(
    config: ApiConfig,
    id: string
): Promise<void> {
    return request(config, "DELETE", `/feed/${id}/photo`, undefined, {
        auth: true,
        expectJson: false
    })
}

/**
 * PUT /api/feed/{id}/caption — write or change the caption on your own
 * workout's card, or clear it with blank text. Resolves to it as stored.
 */
export async function setFeedPostCaption(
    config: ApiConfig,
    id: string,
    caption: string
): Promise<string | null> {
    const stored = await request<{ caption: string | null }>(
        config,
        "PUT",
        `/feed/${encodeURIComponent(id)}/caption`,
        { caption },
        { auth: true }
    )
    return stored.caption
}

/** DELETE /api/feed/{id}/like — take back a heart. Idempotent. */
export function unlikeFeedPost(
    config: ApiConfig,
    id: string
): Promise<FeedLikeResponse> {
    return request(config, "DELETE", `/feed/${id}/like`, undefined, {
        auth: true
    })
}

/** A card with every comment on it the user can see, oldest first. */
export interface FeedCommentsResponse {
    post: FeedPost
    comments: FeedComment[]
    /**
     * The latest few people to like the card, of those the user can see;
     * absent from older servers. {@link getPostLikers} has them all.
     */
    likers?: FeedPost["actor"][]
}

/** Who likes a card or a comment, newest first. */
export interface LikersResponse {
    /** Only those the user can see, so there can be fewer than [likeCount]. */
    people: FeedPost["actor"][]
    likeCount: number
}

/** GET /api/feed/{id}/likes — who likes a card. */
export function getPostLikers(
    config: ApiConfig,
    postID: string
): Promise<LikersResponse> {
    return request(
        config,
        "GET",
        `/feed/${encodeURIComponent(postID)}/likes`,
        undefined,
        { auth: true }
    )
}

/** GET /api/feed/{id}/comments/{commentID}/likes — who likes a comment. */
export function getCommentLikers(
    config: ApiConfig,
    postID: string,
    commentID: string
): Promise<LikersResponse> {
    return request(
        config,
        "GET",
        `/feed/${encodeURIComponent(postID)}/comments/${encodeURIComponent(commentID)}/likes`,
        undefined,
        { auth: true }
    )
}

/** GET /api/feed/{id}/comments — a card and its comments. */
export function getComments(
    config: ApiConfig,
    postID: string
): Promise<FeedCommentsResponse> {
    return request(
        config,
        "GET",
        `/feed/${encodeURIComponent(postID)}/comments`,
        undefined,
        { auth: true }
    )
}

/** Everyone the user may mention in a comment on a card, by username. */
export interface MentionableResponse {
    people: FeedPost["actor"][]
}

/** GET /api/feed/{id}/mentionable — who the user may @ in a comment on a card. */
export function getMentionable(
    config: ApiConfig,
    postID: string
): Promise<MentionableResponse> {
    return request(
        config,
        "GET",
        `/feed/${encodeURIComponent(postID)}/mentionable`,
        undefined,
        { auth: true }
    )
}

/**
 * POST /api/feed/{id}/comments — comment on a card: some text, up to
 * {@link MAX_COMMENT_PHOTOS} photos (as for {@link postStatus}), or both.
 * Resolves to the comment as stored.
 */
export function addComment(
    config: ApiConfig,
    postID: string,
    text: string,
    photos: (Blob | UploadFile)[] = []
): Promise<FeedComment> {
    const path = `/feed/${encodeURIComponent(postID)}/comments`
    if (photos.length === 0)
        return request(config, "POST", path, { text }, { auth: true })
    const form = new FormData()
    form.append("comment", JSON.stringify({ text }))
    for (const photo of photos) form.append("photo", photo as Blob)
    return request(config, "POST", path, form, { auth: true })
}

/** DELETE /api/feed/{id}/comments/{commentID} — delete your comment, or one on your card. */
export function deleteComment(
    config: ApiConfig,
    postID: string,
    commentID: string
): Promise<void> {
    return request(
        config,
        "DELETE",
        `/feed/${encodeURIComponent(postID)}/comments/${encodeURIComponent(commentID)}`,
        undefined,
        { auth: true, expectJson: false }
    )
}

/** PUT /api/feed/{id}/comments/{commentID}/like — heart a comment, your own included. Idempotent. */
export function likeComment(
    config: ApiConfig,
    postID: string,
    commentID: string
): Promise<FeedLikeResponse> {
    return request(
        config,
        "PUT",
        `/feed/${encodeURIComponent(postID)}/comments/${encodeURIComponent(commentID)}/like`,
        undefined,
        { auth: true }
    )
}

/** DELETE /api/feed/{id}/comments/{commentID}/like — take back a heart on a comment. Idempotent. */
export function unlikeComment(
    config: ApiConfig,
    postID: string,
    commentID: string
): Promise<FeedLikeResponse> {
    return request(
        config,
        "DELETE",
        `/feed/${encodeURIComponent(postID)}/comments/${encodeURIComponent(commentID)}/like`,
        undefined,
        { auth: true }
    )
}

/** POST /api/feed/{id}/comments/{commentID}/report — report a comment to the moderators. */
export function reportComment(
    config: ApiConfig,
    postID: string,
    commentID: string,
    details?: string
): Promise<void> {
    return request(
        config,
        "POST",
        `/feed/${encodeURIComponent(postID)}/comments/${encodeURIComponent(commentID)}/report`,
        { details },
        { auth: true, expectJson: false }
    )
}

/** POST /api/feed/{id}/caption/report — report a workout card's caption to the moderators. */
export function reportWorkoutCaption(
    config: ApiConfig,
    postID: string,
    details?: string
): Promise<void> {
    return request(
        config,
        "POST",
        `/feed/${encodeURIComponent(postID)}/caption/report`,
        { details },
        { auth: true, expectJson: false }
    )
}

/** POST /api/feed/{id}/photo/report — report a workout card's proof photo to the moderators. */
export function reportWorkoutPhoto(
    config: ApiConfig,
    postID: string,
    details?: string
): Promise<void> {
    return request(
        config,
        "POST",
        `/feed/${encodeURIComponent(postID)}/photo/report`,
        { details },
        { auth: true, expectJson: false }
    )
}
