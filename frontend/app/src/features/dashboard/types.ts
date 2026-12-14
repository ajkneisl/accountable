// Display helpers for rendering real backend Goal data. Ported from
// web/src/features/dashboard/types.ts — the logic is platform-agnostic, only the
// TileVariant import differs.

import { requiredDaysLabel, requiredDaysOf } from "@shared/index"
import type { Goal, GoalColor, WorkoutType } from "@shared/index"
import type { TileVariant } from "../../ui/primitives"
import { onFill, type Scheme } from "../../theme"
import { HABIT_PALETTES } from "../habits/grid"
import { workoutLabel } from "../integration/components/WorkoutCard"

/** Stable per-integration display badge. */
export const INTEGRATION_VISUAL: Record<
    string,
    { glyph: string; tile: TileVariant; sourceLabel: string }
> = {
    github: { glyph: "GH", tile: "ink", sourceLabel: "GitHub" },
    leetcode: { glyph: "LC", tile: "lime", sourceLabel: "LeetCode" },
    chess_com: { glyph: "CH", tile: "ink", sourceLabel: "Chess.com" },
    apple_fitness: { glyph: "F", tile: "coral", sourceLabel: "Fitness" },
    apple_sleep: { glyph: "Z", tile: "ink", sourceLabel: "Sleep" },
    apple_steps: { glyph: "ST", tile: "lime", sourceLabel: "Steps" },
    apple_distance: { glyph: "KM", tile: "lime", sourceLabel: "Distance" },
    screen_time: { glyph: "SC", tile: "coral", sourceLabel: "Screen Time" }
}

const FALLBACK_VISUAL = {
    glyph: "?",
    tile: "" as TileVariant,
    sourceLabel: "Unknown"
}

export function integrationVisual(integration: string) {
    return INTEGRATION_VISUAL[integration] ?? FALLBACK_VISUAL
}

/** Palette color matching each tile, so a goal without its own color looks as it always has. */
const TILE_COLOR: Record<TileVariant, GoalColor> = {
    ink: "INK",
    lime: "LIME",
    coral: "CORAL",
    "": "LIME"
}

/** The goal's chosen accent, or its integration's default. */
export function goalColor(
    goal: Pick<Goal, "integration" | "color">
): GoalColor {
    return goal.color ?? TILE_COLOR[integrationVisual(goal.integration).tile]
}

/** Fill color for {@link goalColor}, in [scheme]'s palette. */
export function goalFill(goal: Goal, scheme: Scheme = "light"): string {
    return HABIT_PALETTES[scheme][goalColor(goal)].fill
}

/** A color that reads on top of {@link goalFill}, e.g. for a mark drawn over a bar. */
export function goalOnFill(goal: Goal, scheme: Scheme = "light"): string {
    return HABIT_PALETTES[scheme][goalColor(goal)].dark
        ? onFill.dark
        : onFill.light
}

/**
 * The workout a goal's icon is picked from its workout types: the one type it
 * counts, if it counts only one. Null otherwise, or for a goal that isn't on
 * workouts.
 */
export function autoWorkoutIcon(
    goal: Pick<Goal, "integration" | "workoutTypes">
): WorkoutType | null {
    if (goal.integration !== "apple_fitness") return null
    return goal.workoutTypes?.length === 1 ? goal.workoutTypes[0] : null
}

/**
 * The workout a goal's card shows: the icon picked for it, or else
 * {@link autoWorkoutIcon}. Null shows its integration's own icon.
 */
export function goalWorkoutIcon(
    goal: Pick<Goal, "integration" | "workoutTypes" | "icon">
): WorkoutType | null {
    if (goal.integration !== "apple_fitness") return null
    return goal.icon ?? autoWorkoutIcon(goal)
}

/** Pretty unit name for a (integration, metric) pair. */
export function unitLabel(integration: string, metric: string): string {
    if (integration === "github" && metric === "commits") return "commits"
    if (integration === "leetcode")
        return metric === "any" ? "problems" : `${metric} problems`
    if (integration === "chess_com") return metric === "wins" ? "wins" : "games"
    // A distance goal's metric is the unit it was set in.
    if (integration === "apple_distance") return metric === "mi" ? "mi" : "km"
    if (integration === "apple_fitness" && metric === "workouts")
        return "workouts"
    if (integration === "apple_fitness" && metric === "calories")
        return "calories"
    if (integration === "apple_sleep" && metric === "minutes") return "hours"
    if (integration === "apple_steps" && metric === "steps") return "steps"
    if (integration === "screen_time" && metric === "minutes") return "hours"
    return metric
}

/** The international mile. */
export const METERS_PER_MILE = 1609.344

/** The units a distance goal can be set in; it's also the goal's metric. */
export type DistanceUnit = "km" | "mi"

/**
 * The unit to show a distance in when no goal says which: miles where the
 * device's region measures roads in them, kilometres everywhere else.
 */
export function deviceDistanceUnit(): DistanceUnit {
    const locale = Intl.DateTimeFormat().resolvedOptions().locale
    return /[-_](US|GB|LR|MM)\b/i.test(locale) ? "mi" : "km"
}

/**
 * How many stored units make one displayed unit. Sleep and screen time are
 * stored and summed in minutes but set and shown in hours, and distance is
 * stored in metres but set and shown in kilometres or miles; everything else
 * is shown as stored.
 */
export function unitScale(integration: string, metric: string): number {
    if (integration === "apple_distance")
        return metric === "mi" ? METERS_PER_MILE : 1000
    return (integration === "apple_sleep" || integration === "screen_time") &&
        metric === "minutes"
        ? 60
        : 1
}

/**
 * Whether goals on this metric are limits — met by staying at or under the
 * target rather than reaching it. Mirrors the backend's GoalDirection.AT_MOST.
 */
export function isLimit(integration: string, metric: string): boolean {
    return integration === "screen_time" && metric === "minutes"
}

/**
 * Whether [value] meets [target] for this metric, honoring {@link isLimit}.
 * Without the integration [connected], a limit's value is a stand-in 0 that
 * would pass it, so it's missed instead; a goal that counts up fails on 0 anyway.
 */
export function meetsTarget(
    goal: { integration: string; metric: string },
    value: number,
    target: number,
    connected = true
): boolean {
    return isLimit(goal.integration, goal.metric)
        ? connected && value <= target
        : value >= target
}

/**
 * A stored metric value in display units, as a short string: "7.5" (hours of
 * sleep, to one decimal), otherwise the rounded count.
 */
export function formatAmount(
    integration: string,
    metric: string,
    value: number
): string {
    const scale = unitScale(integration, metric)
    if (scale === 1) return String(Math.round(value))
    return String(Math.round((value / scale) * 10) / 10)
}

/** "5.2 mi": a stored distance in [unit], the device's own by default. */
export function formatDistance(
    meters: number,
    unit: DistanceUnit = deviceDistanceUnit()
): string {
    return `${formatAmount("apple_distance", unit, meters)} ${unit}`
}

/**
 * Stable identity for a goal, used for React keys and to find it again: its
 * own ID, since several goals can share a metric. Without one (a server from
 * before goals had IDs), see {@link legacyGoalKey}.
 */
export function goalKey(goal: {
    id?: string
    integration: string
    metric: string
    period: string
    competition?: { id: string } | null
}): string {
    return goal.id ?? legacyGoalKey(goal)
}

/**
 * A goal's identity from before goals had IDs: its integration, metric and
 * period, prefixed with its competition so it can't collide with a personal
 * goal on the same metric. Two goals on one metric share it.
 */
export function legacyGoalKey(goal: {
    integration: string
    metric: string
    period: string
    competition?: { id: string } | null
}): string {
    const key = `${goal.integration}:${goal.metric}:${goal.period}`
    return goal.competition ? `${goal.competition.id}:${key}` : key
}

/**
 * The workout types a goal counts. [full] names every one ("Run, Walk and
 * Hike"); otherwise more than two are only counted ("3 types"), to fit a title.
 */
export function workoutTypesLabel(types: WorkoutType[], full = false): string {
    const names = types.map(workoutLabel)
    if (!full && names.length > 2) return `${names.length} types`
    if (names.length <= 1) return names.join("")
    return `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}`
}

/** What a goal is called: the name it was given, or else its {@link goalDescription}. */
export function goalTitle(
    goal: Pick<Goal, "integration" | "metric" | "period" | "target"> &
        Partial<
            Pick<
                Goal,
                "minWorkoutMin" | "requiredDays" | "workoutTypes" | "name"
            >
        >
): string {
    return goal.name?.trim() || goalDescription(goal)
}

/**
 * "Ship 5 commits / week" style label, with "· Weightlifting" for a goal that
 * only counts some workout types, "· 30+ min" for a minimum workout length and
 * "· Mon, Wed, Fri" for a daily goal that's only due some days.
 */
export function goalDescription(
    goal: Pick<Goal, "integration" | "metric" | "period" | "target"> &
        Partial<Pick<Goal, "minWorkoutMin" | "requiredDays" | "workoutTypes">>
): string {
    const unit = unitLabel(goal.integration, goal.metric)
    const cadence = goal.period === "DAILY" ? "day" : "week"
    const target = formatAmount(goal.integration, goal.metric, goal.target)
    const limit = isLimit(goal.integration, goal.metric) ? "≤ " : ""
    const types = goal.workoutTypes?.length
        ? ` · ${workoutTypesLabel(goal.workoutTypes)}`
        : ""
    const minimum = goal.minWorkoutMin ? ` · ${goal.minWorkoutMin}+ min` : ""
    const days = requiredDaysOf(goal)
    const schedule = days.length < 7 ? ` · ${requiredDaysLabel(days)}` : ""
    return `${limit}${target} ${unit} / ${cadence}${types}${minimum}${schedule}`
}

/** Compact "Jun 3, 2:14 PM" style stamp for when an integration last refreshed. */
export function formatRefreshed(ms: number): string {
    return new Date(ms).toLocaleString(undefined, {
        month: "short",
        day: "numeric",
        hour: "numeric",
        minute: "2-digit"
    })
}

/** "Jun 16 – 22" / "Jun 30 – Jul 6" label for the Monday-anchored week starting at [weekStart]. */
export function formatWeekRange(weekStart: number): string {
    const start = new Date(weekStart)
    const end = new Date(weekStart + 6 * 86_400_000)
    const startStr = start.toLocaleDateString(undefined, {
        month: "short",
        day: "numeric"
    })
    const endStr = end.toLocaleDateString(
        undefined,
        start.getMonth() === end.getMonth()
            ? { day: "numeric" }
            : { month: "short", day: "numeric" }
    )
    return `${startStr} – ${endStr}`
}

/** "12-day streak", or "No streak" for none: one wording wherever a streak is a caption. */
export function streakLabel(days: number): string {
    return days > 0 ? `${days}-day streak` : "No streak"
}

/** Weekday (0 = Monday … 6 = Sunday) of [now] in the device's time zone. */
export function localWeekday(now = Date.now()): number {
    return (new Date(now).getDay() + 6) % 7
}

/**
 * Monday 00:00 (ms epoch, device time zone) of the week [weeksAgo] weeks before
 * the one containing [now]. Stepped by calendar days, so a DST change in
 * between can't land it an hour off.
 */
export function localWeekStart(weeksAgo = 0, now = Date.now()): number {
    const date = new Date(now)
    date.setHours(0, 0, 0, 0)
    date.setDate(date.getDate() - localWeekday(now) - 7 * weeksAgo)
    return date.getTime()
}

/** Whether [goal] has nothing due on the day of [now]. */
export function isRestDay(goal: Goal, now = Date.now()): boolean {
    return !requiredDaysOf(goal).includes(localWeekday(now))
}

export type PaceStatus = "onTrack" | "atRisk" | "behind"

/**
 * What a weekly total must have reached to be on track: the target spread
 * evenly over the days already over. Today doesn't count against you until it
 * ends, so Monday's bar is 0.
 */
export function paceBar(weeklyTarget: number, now = Date.now()): number {
    return (weeklyTarget * localWeekday(now)) / 7
}

/**
 * Pace of a weekly [total] toward [weeklyTarget]:
 * - onTrack: at or above the [paceBar] (a past week: the full target is met)
 * - atRisk: under the bar, but what's left still fits in the days left,
 *   including today, at the daily share rounded up to a whole unit
 * - behind: what's left no longer fits (a past week: the target was missed)
 */
export function paceStatus(
    total: number,
    weeklyTarget: number,
    currentWeek = true,
    now = Date.now()
): PaceStatus {
    if (!currentWeek) return total >= weeklyTarget ? "onTrack" : "behind"
    if (total >= paceBar(weeklyTarget, now)) return "onTrack"
    const daysLeft = 7 - localWeekday(now)
    const perDay = Math.max(1, Math.ceil(weeklyTarget / 7))
    return weeklyTarget - total <= perDay * daysLeft ? "atRisk" : "behind"
}

/**
 * Pace of a weekly [total] against a [weeklyLimit] ({@link isLimit}), the
 * mirror of [paceStatus]:
 * - onTrack: within the limit's share for the days through today (a past
 *   week: within the full limit)
 * - atRisk: past today's share, but still under the weekly limit
 * - behind: over the weekly limit, which no later day can undo
 */
export function limitPaceStatus(
    total: number,
    weeklyLimit: number,
    currentWeek = true,
    now = Date.now()
): PaceStatus {
    if (total > weeklyLimit) return "behind"
    if (!currentWeek) return "onTrack"
    return total <= (weeklyLimit * (localWeekday(now) + 1)) / 7
        ? "onTrack"
        : "atRisk"
}

/**
 * [paceStatus] or [limitPaceStatus], whichever fits the goal's metric. A limit
 * without its integration connected is behind: see {@link meetsTarget}.
 */
export function paceStatusFor(goal: {
    integration: string
    metric: string
    connected?: boolean
}): typeof paceStatus {
    if (!isLimit(goal.integration, goal.metric)) return paceStatus
    return goal.connected === false ? () => "behind" : limitPaceStatus
}

/**
 * Pace of [goal.progress]. Weekly goals follow [paceStatusFor]; a daily goal is
 * on track once met and only at risk until then, since the day is still
 * running. A daily limit is on track until it's broken, and then can't recover.
 * With nothing due today, a daily goal is simply on track.
 */
export function goalPace(goal: Goal, now = Date.now()): PaceStatus {
    if (goal.period === "DAILY") {
        if (isRestDay(goal, now)) return "onTrack"
        if (isLimit(goal.integration, goal.metric))
            return meetsTarget(goal, goal.progress, goal.target, goal.connected)
                ? "onTrack"
                : "behind"
        return goal.progress >= goal.target ? "onTrack" : "atRisk"
    }
    return paceStatusFor(goal)(goal.progress, goal.target, true, now)
}

export function isOnTrack(goal: Goal, now = Date.now()): boolean {
    return goalPace(goal, now) === "onTrack"
}

/**
 * Value the user should reach by the *end of today* to stay on track:
 * - DAILY: the full target
 * - WEEKLY: target × (days through today / 7)
 */
export function targetByNow(goal: Goal, now = Date.now()): number {
    if (goal.period === "DAILY") return goal.target
    return (goal.target * (localWeekday(now) + 1)) / 7
}

/**
 * Fraction of target hit *so far in the current window*, clamped to [0, 1]. A
 * limit is fully on track while within its share, then shrinks as it goes over.
 */
export function onTrackFraction(goal: Goal, now = Date.now()): number {
    if (isRestDay(goal, now)) return 1
    const target = targetByNow(goal, now)
    if (isLimit(goal.integration, goal.metric)) {
        if (goal.connected === false) return 0
        return goal.progress <= target ? 1 : target / goal.progress
    }
    if (target <= 0) return 1
    return Math.min(1, goal.progress / target)
}
