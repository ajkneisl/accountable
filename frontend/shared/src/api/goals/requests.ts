import type { HabitColor } from "../habits/requests"
import { request, type ApiConfig } from "../http"
import type { WorkoutType } from "../integrations/requests"

export type GoalPeriod = "DAILY" | "WEEKLY"

/** Goals share the habit palette. */
export type GoalColor = HabitColor

/**
 * A goal returned by the backend, with current-period progress and a 7-day value strip.
 */
export interface Goal {
    integration: string
    metric: string
    period: GoalPeriod
    target: number
    progress: number
    /** Per-day raw metric values for the last 7 UTC days, oldest first. */
    vals: number[]
    createdAt: number
    /** Monday 00:00 (ms epoch) of the current week, in the user's timezone. */
    weekStart: number
    /** Current Monday-anchored week's per-day values, Monday first — lets the card skip a fetch. */
    weekVals: number[]
    /** Sum of {@link weekVals}. */
    weekTotal: number
    /** Card accent; null (or absent) means the integration's default. */
    color?: GoalColor | null
    /** The competition this goal belongs to; null (or absent) for a personal goal. */
    competition?: GoalCompetition | null
    /** For a workouts goal, the fewest minutes a workout must last to count; null counts every one. */
    minWorkoutMin?: number | null
    /** Weekdays the goal is due, 0 = Monday … 6 = Sunday. Absent means every day. */
    requiredDays?: number[] | null
    /** For a workouts or calories goal, the only workout types that count; null counts every type. */
    workoutTypes?: WorkoutType[] | null
    /**
     * Whether the user has connected the goal's integration; absent means yes.
     * Without it a limit's values are stand-in zeros, and it counts as missed.
     */
    connected?: boolean
}

/** The competition a {@link Goal} comes from. */
export interface GoalCompetition {
    id: string
    name: string
    /** An emoji standing for it; absent or null for its first letter. */
    icon?: string | null
    /** For its picture's URL ({@link competitionPictureUrl}), shown in place of `icon`. */
    pictureVersion?: number | null
}

export interface CreateGoalRequest {
    integration: string
    metric: string
    period: GoalPeriod
    target: number
    /** Only for an `apple_fitness` workouts goal: the shortest workout, in minutes, that counts. */
    minWorkoutMin?: number
    /** Only for a daily goal: the weekdays it's due, 0 = Monday. Omit for every day. */
    requiredDays?: number[]
    /** Only for an `apple_fitness` workouts or calories goal: the workout types that count. Omit for every type. */
    workoutTypes?: WorkoutType[]
}

/** Fields to change on a goal; omitted ones are left as they are. */
export interface UpdateGoalRequest {
    target?: number
    color?: GoalColor
    /** Shortest workout, in minutes, that counts toward a workouts goal; 0 removes the minimum. */
    minWorkoutMin?: number
    /** Weekdays a daily goal is due, 0 = Monday. */
    requiredDays?: number[]
    /** Workout types that count toward a workouts or calories goal; empty counts every type again. */
    workoutTypes?: WorkoutType[]
}

/**
 * One Monday-anchored week of a goal's metric, returned by {@link getGoalWeek}. The goal is as it
 * stood that week: an edit only applies from the week it was made in, so a past week keeps the
 * target, days and workout filters it was held to.
 */
export interface GoalWeek {
    /** Monday 00:00 (ms epoch) of the week, in the user's timezone. */
    weekStart: number
    /** The following Monday 00:00 (ms epoch), exclusive. */
    weekEnd: number
    /** Per-day metric values for the seven days of the week, Monday first. */
    vals: number[]
    /** Sum of {@link vals} — the goal's progress for that week. */
    total: number
    /** The goal's target that week. */
    target: number
    period: GoalPeriod
    /** Shortest workout that counted that week; null counted every one. */
    minWorkoutMin?: number | null
    /** Weekdays the goal was due that week, 0 = Monday. */
    requiredDays?: number[] | null
    /** Workout types that counted that week; null counted every type. */
    workoutTypes?: WorkoutType[] | null
}

export const EVERY_DAY = [0, 1, 2, 3, 4, 5, 6]

const DAY_NAMES = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]

/** The weekdays [goal] is due, 0 = Monday. A weekly goal isn't tied to particular days. */
export function requiredDaysOf(goal: {
    period: string
    requiredDays?: number[] | null
}): number[] {
    return goal.period === "DAILY"
        ? (goal.requiredDays ?? EVERY_DAY)
        : EVERY_DAY
}

/** "Every day", "Weekdays" or "Mon, Wed, Fri" for sorted [days]. */
export function requiredDaysLabel(days: number[]): string {
    if (days.length === 7) return "Every day"
    if (days.join() === "0,1,2,3,4") return "Weekdays"
    return days.map((d) => DAY_NAMES[d]).join(", ")
}

/** GET /api/goals — list the authenticated user's goals. */
export function listGoals(config: ApiConfig): Promise<Goal[]> {
    return request(config, "GET", "/goals", undefined, { auth: true })
}

/**
 * GET /api/goals/{integration}/{metric}/{period}/week?offset=N — a goal's Monday-anchored week,
 * `offset` weeks before the current week (0 = this week, 1 = last week, …). Pass
 * `competitionID` for a competition goal rather than one of the caller's own.
 */
export function getGoalWeek(
    config: ApiConfig,
    integration: string,
    metric: string,
    period: GoalPeriod,
    offset = 0,
    competitionID?: string
): Promise<GoalWeek> {
    const competition = competitionID
        ? `&competition=${encodeURIComponent(competitionID)}`
        : ""
    return request(
        config,
        "GET",
        `/goals/${encodeURIComponent(integration)}/${encodeURIComponent(metric)}/${period}/week?offset=${offset}${competition}`,
        undefined,
        { auth: true }
    )
}

/** POST /api/goals — create or replace a goal. */
export function createGoal(
    config: ApiConfig,
    body: CreateGoalRequest
): Promise<Goal> {
    return request(config, "POST", "/goals", body, { auth: true })
}

/** PATCH /api/goals/{integration}/{metric}/{period} — change a goal's target and/or color. */
export function updateGoal(
    config: ApiConfig,
    integration: string,
    metric: string,
    period: GoalPeriod,
    body: UpdateGoalRequest
): Promise<Goal> {
    return request(
        config,
        "PATCH",
        `/goals/${encodeURIComponent(integration)}/${encodeURIComponent(metric)}/${period}`,
        body,
        { auth: true }
    )
}

/** DELETE /api/goals/{integration}/{metric}/{period} — remove a goal. */
export function deleteGoal(
    config: ApiConfig,
    integration: string,
    metric: string,
    period: GoalPeriod
): Promise<void> {
    return request(
        config,
        "DELETE",
        `/goals/${encodeURIComponent(integration)}/${encodeURIComponent(metric)}/${period}`,
        undefined,
        { auth: true, expectJson: false }
    )
}
