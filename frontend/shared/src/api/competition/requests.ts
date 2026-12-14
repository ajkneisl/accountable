import type { GoalPeriod } from "../goals/requests"
import type { HabitColor } from "../habits/requests"
import { request, type ApiConfig } from "../http"
import type { WorkoutType } from "../integrations/requests"
import type { UploadFile } from "../user/requests"

/** Summary returned by list/create/join. */
export interface CompetitionSummary {
    id: string
    name: string
    ownerID: string
    joinCode: string
    createdAt: number
    /** An emoji standing for it; absent or null for its first letter. */
    icon?: string | null
    /** For its picture's URL ({@link competitionPictureUrl}), shown in place of `icon`. */
    pictureVersion?: number | null
}

export interface CompetitionMember {
    userID: string
    username: string
    joinedAt: number
    /** Member's current streak inside this competition. */
    streak: number
    /** The color the member picked to stand for them (or their default), the same in every competition. */
    color: HabitColor
    /** For their profile picture's URL ({@link avatarUrl}); absent if they have none. */
    avatarVersion?: number | null
}

export interface CompetitionGoal {
    /** The goal's own identity: several can share an integration, metric and period. */
    id: string
    /** What the owner calls it; absent or null shows it by its target and metric. */
    name?: string | null
    integration: string
    metric: string
    period: GoalPeriod
    target: number
    createdAt: number
    /** Shortest workout (minutes) that counts, for a workouts goal; null counts every one. */
    minWorkoutMin?: number | null
    /** The only workout types that count, for a workouts or calories goal; null counts every type. */
    workoutTypes?: WorkoutType[] | null
    /** The workout its card shows; absent or null picks one from {@link workoutTypes}. */
    icon?: WorkoutType | null
}

export interface CompetitionDetail {
    id: string
    name: string
    ownerID: string
    joinCode: string
    createdAt: number
    members: CompetitionMember[]
    goals: CompetitionGoal[]
    /** An emoji standing for it; absent or null for its first letter. */
    icon?: string | null
    /** For its picture's URL ({@link competitionPictureUrl}), shown in place of `icon`. */
    pictureVersion?: number | null
}

/** One member's Monday-first daily values for a single competition goal over a week. */
export interface CompetitionMemberWeek {
    userID: string
    username: string
    /** Per-day metric values for the seven days of the week, Monday first. */
    vals: number[]
    total: number
    /**
     * The first day (0 = Monday) that counts toward a daily goal: the day the
     * member joined, or the competition began, if that's this week. 0 if absent.
     */
    firstDay?: number
    /**
     * Whether the member has connected the goal's integration; absent means
     * yes. Without it a limit's values are stand-in zeros, and it's missed.
     */
    connected?: boolean
}

/** A competition goal, as it stood that week, with every member's week of progress against it. */
export interface CompetitionGoalBoard {
    /** The goal's own identity: several can share an integration, metric and period. */
    id: string
    /** What the owner calls it; absent or null shows it by its target and metric. */
    name?: string | null
    integration: string
    metric: string
    period: GoalPeriod
    target: number
    members: CompetitionMemberWeek[]
    /** Shortest workout (minutes) that counts, for a workouts goal; null counts every one. */
    minWorkoutMin?: number | null
    /** The only workout types that count, for a workouts or calories goal; null counts every type. */
    workoutTypes?: WorkoutType[] | null
    /** The workout its card shows; absent or null picks one from {@link workoutTypes}. */
    icon?: WorkoutType | null
}

/** The competition goals dashboard for one Monday-anchored week. */
export interface CompetitionWeek {
    /** Monday 00:00 (ms epoch) of the week, in the requester's timezone. */
    weekStart: number
    /** The following Monday 00:00 (ms epoch), exclusive. */
    weekEnd: number
    offset: number
    goals: CompetitionGoalBoard[]
}

/** One member's tally on a competition's leaderboard. */
export interface CompetitionLeader {
    userID: string
    username: string
    /** Completed weeks they finished first in the standings; a tie at the top counts for each. */
    weeksWon: number
    /** For their profile picture's URL ({@link avatarUrl}); absent if they have none. */
    avatarVersion?: number | null
}

/** How often each member has finished a week first in the standings. */
export interface CompetitionLeaderboard {
    /** Completed weeks counted, since the competition began. */
    weeks: number
    /** Every member, most weeks won first. */
    members: CompetitionLeader[]
}

export interface CreateCompetitionRequest {
    name: string
}

export interface CreateCompetitionGoalRequest {
    integration: string
    metric: string
    period: GoalPeriod
    target: number
    /** Only for an `apple_fitness` workouts goal: the shortest workout, in minutes, that counts. */
    minWorkoutMin?: number
    /** Only for an `apple_fitness` workouts or calories goal: the workout types that count. Omit for every type. */
    workoutTypes?: WorkoutType[]
    /** What to call it, up to 40 characters. Omit to show it by its target and metric. */
    name?: string
}

/** Fields to change on a competition goal; omitted ones are left as they are. */
export interface UpdateCompetitionGoalRequest {
    target?: number
    /** Shortest workout, in minutes, that counts toward a workouts goal; 0 removes the minimum. */
    minWorkoutMin?: number
    /** Workout types that count toward a workouts or calories goal; empty counts every type again. */
    workoutTypes?: WorkoutType[]
    /** New name, up to 40 characters; empty goes back to its target and metric. */
    name?: string
    /** For a workout goal, the workout its card shows; empty goes back to one picked from its workout types. */
    icon?: WorkoutType | ""
}

/** GET /api/competitions — list competitions the caller is a member of. */
export function listCompetitions(config: ApiConfig): Promise<CompetitionSummary[]> {
    return request(config, "GET", "/competitions", undefined, { auth: true })
}

/** POST /api/competitions — create a competition, caller becomes owner. */
export function createCompetition(
    config: ApiConfig,
    body: CreateCompetitionRequest
): Promise<CompetitionSummary> {
    return request(config, "POST", "/competitions", body, { auth: true })
}

/** GET /api/competitions/{id} — detail with members + shared goals. */
export function getCompetition(
    config: ApiConfig,
    id: string
): Promise<CompetitionDetail> {
    return request(config, "GET", `/competitions/${id}`, undefined, { auth: true })
}

/** GET /api/competitions/{id}/week?offset=N — goals dashboard for one Monday-anchored week. */
export function getCompetitionWeek(
    config: ApiConfig,
    id: string,
    offset = 0
): Promise<CompetitionWeek> {
    return request(
        config,
        "GET",
        `/competitions/${id}/week?offset=${offset}`,
        undefined,
        { auth: true }
    )
}

/** GET /api/competitions/{id}/leaderboard — weeks each member has finished first. */
export function getCompetitionLeaderboard(
    config: ApiConfig,
    id: string
): Promise<CompetitionLeaderboard> {
    return request(
        config,
        "GET",
        `/competitions/${id}/leaderboard`,
        undefined,
        { auth: true }
    )
}

/** DELETE /api/competitions/{id} — owner deletes the competition. */
export function deleteCompetition(config: ApiConfig, id: string): Promise<void> {
    return request(config, "DELETE", `/competitions/${id}`, undefined, {
        auth: true,
        expectJson: false
    })
}

/** POST /api/competitions/join — join via a join code. */
export function joinCompetition(
    config: ApiConfig,
    joinCode: string
): Promise<CompetitionSummary> {
    return request(
        config,
        "POST",
        "/competitions/join",
        { joinCode },
        { auth: true }
    )
}

/** POST /api/competitions/{id}/leave — leave a competition (non-owner). */
export function leaveCompetition(config: ApiConfig, id: string): Promise<void> {
    return request(config, "POST", `/competitions/${id}/leave`, undefined, {
        auth: true,
        expectJson: false
    })
}

/**
 * POST /api/competitions/{id}/goals — owner adds a shared goal. Goals on the
 * same metric are left alone: there can be several.
 */
export function addCompetitionGoal(
    config: ApiConfig,
    id: string,
    body: CreateCompetitionGoalRequest
): Promise<CompetitionGoal> {
    // Without it the server replaces a goal on the same metric, as older apps expect.
    return request(
        config,
        "POST",
        `/competitions/${id}/goals`,
        { ...body, replace: false },
        { auth: true }
    )
}

/**
 * PATCH /api/competitions/{id}/goals/{goalID} — owner changes a shared goal's
 * target or workout filters, from this week on.
 */
export function updateCompetitionGoal(
    config: ApiConfig,
    id: string,
    goalID: string,
    body: UpdateCompetitionGoalRequest
): Promise<CompetitionGoal> {
    return request(
        config,
        "PATCH",
        `/competitions/${id}/goals/${encodeURIComponent(goalID)}`,
        body,
        { auth: true }
    )
}

/**
 * PUT /api/competitions/{id}/goals/order — owner lists the shared goals in the
 * order of [goalIDs], for every member. It must name each of them once.
 */
export function reorderCompetitionGoals(
    config: ApiConfig,
    id: string,
    goalIDs: string[]
): Promise<void> {
    return request(
        config,
        "PUT",
        `/competitions/${id}/goals/order`,
        { ids: goalIDs },
        { auth: true, expectJson: false }
    )
}

/** DELETE /api/competitions/{id}/goals/{goalID} — owner removes a shared goal. */
export function removeCompetitionGoal(
    config: ApiConfig,
    id: string,
    goalID: string
): Promise<void> {
    return request(
        config,
        "DELETE",
        `/competitions/${id}/goals/${encodeURIComponent(goalID)}`,
        undefined,
        { auth: true, expectJson: false }
    )
}

/** Changes to a competition; omitted fields are left alone. */
export interface UpdateCompetitionRequest {
    name?: string
    /** A member to hand ownership to. The current owner stays a member. */
    ownerID?: string
    /** A single emoji to stand for it, or `""` to go back to its first letter. */
    icon?: string
}

/** PATCH /api/competitions/{id} — owner renames the competition or hands it to another member. */
export function updateCompetition(
    config: ApiConfig,
    id: string,
    body: UpdateCompetitionRequest
): Promise<CompetitionSummary> {
    return request(config, "PATCH", `/competitions/${id}`, body, {
        auth: true
    })
}

/** POST /api/competitions/{id}/join-code — owner replaces the join code; the old one stops working. */
export function resetCompetitionJoinCode(
    config: ApiConfig,
    id: string
): Promise<CompetitionSummary> {
    return request(config, "POST", `/competitions/${id}/join-code`, undefined, {
        auth: true
    })
}

/** DELETE /api/competitions/{id}/members/{userID} — owner removes a member. */
export function removeCompetitionMember(
    config: ApiConfig,
    id: string,
    userID: string
): Promise<void> {
    return request(
        config,
        "DELETE",
        `/competitions/${id}/members/${userID}`,
        undefined,
        { auth: true, expectJson: false }
    )
}

/**
 * The URL of competition [id]'s picture at [pictureVersion], or null if it has
 * none. The version changes with every upload, so it's cached for good.
 */
export function competitionPictureUrl(
    config: ApiConfig,
    id: string,
    pictureVersion: number | null | undefined
): string | null {
    if (pictureVersion == null) return null
    const baseUrl = config.baseUrl.replace(/\/$/, "")
    return `${baseUrl}/images/competitions/${id}?v=${pictureVersion}`
}

/**
 * PUT /api/competitions/{id}/picture — owner sets the competition's picture.
 * Takes the same file as {@link uploadAvatar}; the server crops and shrinks it.
 */
export function uploadCompetitionPicture(
    config: ApiConfig,
    id: string,
    picture: Blob | UploadFile
): Promise<{ pictureVersion: number }> {
    const form = new FormData()
    form.append("picture", picture as Blob)
    return request(config, "PUT", `/competitions/${id}/picture`, form, {
        auth: true
    })
}

/** DELETE /api/competitions/{id}/picture — owner removes the competition's picture. */
export function removeCompetitionPicture(
    config: ApiConfig,
    id: string
): Promise<void> {
    return request(config, "DELETE", `/competitions/${id}/picture`, undefined, {
        auth: true,
        expectJson: false
    })
}
