import type { GoalPeriod } from "../goals/requests"
import { request, type ApiConfig } from "../http"

export type DayStatus = "ON" | "MISS" | "TODAY" | "NONE"

/**
 * How one goal stood on a {@link StreakDay}: a daily goal's value for that day,
 * or a weekly goal's total for the finished week the day is in.
 */
export interface StreakDayGoal {
    integration: string
    metric: string
    period: GoalPeriod
    value: number
    target: number
    met: boolean
    /** The competition the goal is from; absent or null for a personal goal. */
    competition?: string | null
    /** What the goal is called; absent or null shows it by its metric. */
    name?: string | null
}

/**
 * One day of streak history and the goals that decided it: the daily goals
 * due that day and, once its week is over, the weekly goals it was checked
 * against.
 */
export interface StreakDay {
    /** Start of the day, ms epoch, in the user's timezone. */
    date: number
    status: DayStatus
    goals: StreakDayGoal[]
}

export interface StreakResponse {
    streak: number
}

export interface StreakHistoryResponse {
    /** Per-day status for the last N UTC days, oldest first. The final entry is today. */
    days: DayStatus[]
    /** The same days with the goals that decided each, oldest first. */
    detail?: StreakDay[]
}

/** GET /api/streak — the user's current streak. */
export function getStreak(config: ApiConfig): Promise<StreakResponse> {
    return request(config, "GET", "/streak", undefined, { auth: true })
}

/** GET /api/streak/recent — per-day status for the last [days] days (default 14). */
export function getStreakHistory(
    config: ApiConfig,
    days?: number
): Promise<StreakHistoryResponse> {
    const path = days ? `/streak/recent?days=${days}` : "/streak/recent"
    return request(config, "GET", path, undefined, { auth: true })
}
