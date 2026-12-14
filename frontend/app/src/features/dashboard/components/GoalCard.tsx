// A single goal card — progress and a fixed Mon–Sun week chart, for the week the
// Goals tab's heading picks for every card at once. A weekly goal adds a bar of
// the week's total with a tick where it should be by today, so it's clear
// whether the goal is on pace without reading the percentage. The amount sits top right; while the Goals tab is in edit mode it
// becomes an Edit button that opens the edit sheet (target, color, delete), with
// a grip beside it to hold and drag the goal to another place in the list.
// Competition goals belong to the competition, so they're never editable here; the
// Goals tab groups them under a heading that names and opens it. The web card's
// scroll-into-view/flash behaviour is dropped: it existed to answer sidebar deep links,
// and there's no sidebar on mobile.

import { type ReactNode, useEffect, useMemo, useState } from "react"
import { Text, View } from "react-native"
import {
    type Goal,
    type GoalWeek,
    getGoalWeek,
    requiredDaysOf,
    useApi
} from "@shared/index"
import { useScheme } from "../../../theme"
import {
    Bar,
    Button,
    Card,
    IntegrationIcon,
    Mono,
    PaceTick,
    SourceTile
} from "../../../ui/primitives"
import {
    formatAmount,
    goalFill,
    goalOnFill,
    goalTitle,
    integrationVisual,
    isLimit,
    isRestDay,
    localWeekday,
    localWeekStart,
    meetsTarget,
    unitLabel
} from "../types"
import { WeekChart } from "./WeekChart"

const DAY_MS = 86_400_000

/** "Nov 3, 2026" for the day a goal was created. */
const CREATED_FMT = new Intl.DateTimeFormat(undefined, {
    month: "short",
    day: "numeric",
    year: "numeric"
})

/** "Tue, Nov 3" for a day picked on the chart. */
const DAY_FMT = new Intl.DateTimeFormat(undefined, {
    weekday: "short",
    month: "short",
    day: "numeric"
})

/**
 * Per-day target used for the chart's reference line.
 * - DAILY goals: the full target each day.
 * - WEEKLY goals: target spread evenly across 7 days.
 */
function dailyTargetFor(goal: Goal): number {
    return goal.period === "DAILY" ? goal.target : goal.target / 7
}

/** Weekly-equivalent target: weekly goals as-is, daily goals × 7. */
function weeklyTargetFor(goal: Goal): number {
    return goal.period === "WEEKLY" ? goal.target : goal.target * 7
}

export function GoalCard({
    goal,
    offset,
    onEdit,
    handle
}: {
    goal: Goal
    /** The week shown: 0 = the current week, 1 = last week, … */
    offset: number
    /** Opens the edit sheet. Passed only while the Goals tab is in edit mode, and never for competition goals. */
    onEdit?: () => void
    /** The grip to drag it to another place in the list, shown beside [onEdit]. */
    handle?: ReactNode
}) {
    const api = useApi()
    const scheme = useScheme()
    const visual = integrationVisual(goal.integration)
    const unit = unitLabel(goal.integration, goal.metric)

    // A day picked on the chart (0 = Monday), shown in the headline instead of
    // the usual figure. It belongs to the week it was picked in, so changing
    // week returns to the usual figure.
    const [picked, setPicked] = useState<{
        offset: number
        day: number
    } | null>(null)
    const day = picked?.offset === offset ? picked.day : null
    // Past weeks are fetched on demand; the current week ships inside the goal payload.
    const [fetchedWeek, setFetchedWeek] = useState<GoalWeek | null>(null)

    // The current Monday-anchored week, already in the dashboard payload — no request needed.
    const seedWeek: GoalWeek = useMemo(
        () => ({
            weekStart: goal.weekStart,
            weekEnd: goal.weekStart + 7 * 86_400_000,
            vals: goal.weekVals,
            total: goal.weekTotal,
            target: goal.target,
            period: goal.period
        }),
        [
            goal.weekStart,
            goal.weekVals,
            goal.weekTotal,
            goal.target,
            goal.period
        ]
    )

    useEffect(() => {
        if (offset === 0) return // current week comes from the payload — skip the request
        let cancelled = false
        getGoalWeek(api, goal.id, offset)
            .then((w) => {
                if (!cancelled) setFetchedWeek(w)
            })
            .catch(() => {
                if (!cancelled) setFetchedWeek(null)
            })
        return () => {
            cancelled = true
        }
    }, [api, goal.id, offset])

    const week = offset === 0 ? seedWeek : fetchedWeek

    // The goal as it stood in the week shown: an edit only applies from the
    // week it was made in, so a past week keeps the target, days and workout
    // filters it was held to. Missing fields are the server's defaults.
    const shown: Goal = useMemo(
        () =>
            offset === 0 || !fetchedWeek
                ? goal
                : {
                      ...goal,
                      target: fetchedWeek.target,
                      minWorkoutMin: fetchedWeek.minWorkoutMin ?? null,
                      requiredDays: fetchedWeek.requiredDays ?? null,
                      workoutTypes: fetchedWeek.workoutTypes ?? null
                  },
        [goal, offset, fetchedWeek]
    )

    // Only days since the goal was created are its to show. A week before the
    // one it was created in has nothing; that week counts from the day it was.
    const shownStart = localWeekStart(offset)
    const createdStart = localWeekStart(0, goal.createdAt)
    const notYet = createdStart > shownStart
    const firstDay =
        createdStart === shownStart ? localWeekday(goal.createdAt) : 0

    // Fall back to the dashboard payload until the week request resolves.
    const vals = week?.vals ?? goal.vals
    const total =
        firstDay > 0
            ? vals.slice(firstDay).reduce((sum, v) => sum + v, 0)
            : (week?.total ?? goal.progress)
    const weeklyTarget = weeklyTargetFor(shown)

    // Daily goals read per day, not as a ×7 weekly sum: the headline is today's
    // value (a past week's daily average) against the daily target, and the
    // week label counts the days the target was hit. Only days the goal was due
    // are scored.
    const daily = goal.period === "DAILY"
    const daysCounted = offset === 0 ? localWeekday() + 1 : 7
    const dueDays = requiredDaysOf(shown).filter(
        (d) => d >= firstDay && d < daysCounted
    )
    const dueVals = dueDays.map((d) => vals[d] ?? 0)
    const daysHit = dueVals.filter((v) =>
        meetsTarget(shown, v, shown.target, goal.connected)
    ).length
    const headline =
        day !== null
            ? (vals[day] ?? 0)
            : daily
              ? offset === 0
                  ? (vals[localWeekday()] ?? 0)
                  : dueVals.reduce((sum, v) => sum + v, 0) /
                    Math.max(1, dueVals.length)
              : total
    // Where a weekly total should be by now: the target spread over the days
    // already over, or for a limit its share through today. In the week the
    // goal was created, only over the days since then. A past week is simply
    // held to the whole target.
    const limit = isLimit(goal.integration, goal.metric)
    const daysOver = localWeekday() - firstDay + (limit ? 1 : 0)
    const pace =
        offset !== 0 ? weeklyTarget : (weeklyTarget * daysOver) / (7 - firstDay)
    const weekPct = Math.round((total / Math.max(1, weeklyTarget)) * 100)
    const onPace = meetsTarget(shown, total, pace, goal.connected)

    // Noon, so a DST change can't tip the label onto the neighbouring day.
    const dayLabel =
        day !== null && week
            ? DAY_FMT.format(
                  new Date(week.weekStart + day * DAY_MS + DAY_MS / 2)
              )
            : null

    return (
        <Card className="gap-4 p-5">
            <View className="flex-row items-center gap-3">
                <SourceTile
                    label={visual.glyph}
                    variant={visual.tile}
                    icon={<IntegrationIcon name={goal.integration} />}
                />
                <View className="flex-1">
                    <Text className="text-base font-semibold tracking-tight text-ink">
                        {goalTitle(shown)}
                    </Text>
                    {/* How the week (or a picked day) is going. The title and
                        icon already say the source, and the page's heading
                        names the week. */}
                    {!notYet && (
                        <Text numberOfLines={1} className="text-xs text-ink-3">
                            {dayLabel ??
                                (daily
                                    ? `${daysHit} of ${dueDays.length} days`
                                    : `${weekPct}% of ${limit ? "limit" : "target"}`)}
                        </Text>
                    )}
                </View>
                {onEdit ? (
                    <View className="flex-row items-center gap-2">
                        {handle}
                        <Button
                            label="Edit"
                            variant="line"
                            size="sm"
                            onPress={onEdit}
                        />
                    </View>
                ) : notYet ? null : (
                    <View className="items-end">
                        <Mono
                            style={{
                                fontSize: 28,
                                lineHeight: 30,
                                letterSpacing: -0.8
                            }}
                            className="font-bold text-ink"
                        >
                            {formatAmount(
                                goal.integration,
                                goal.metric,
                                headline
                            )}
                        </Mono>
                        {dayLabel ? (
                            // A picked day: its own target for a daily goal (a
                            // weekly target means nothing for one day). The
                            // line under the title names the day.
                            <Text className="text-[11px] text-ink-3">
                                {daily
                                    ? `/ ${formatAmount(goal.integration, goal.metric, shown.target)} ${unit}`
                                    : unit}
                            </Text>
                        ) : (
                            <Text className="text-[11px] text-ink-3">
                                /{" "}
                                {formatAmount(
                                    goal.integration,
                                    goal.metric,
                                    daily ? shown.target : weeklyTarget
                                )}{" "}
                                {unit}
                                {/* Today's figure goes unsaid; only a figure that
                                    isn't today's, or a day off, is named. */}
                                {daily &&
                                    (offset !== 0
                                        ? " · daily avg"
                                        : isRestDay(goal)
                                          ? " · rest day"
                                          : "")}
                            </Text>
                        )}
                    </View>
                )}
            </View>

            {notYet ? (
                <View className="items-center gap-1 rounded-[12px] bg-bg-sunken px-4 py-6">
                    <Text className="text-[14px] font-semibold text-ink-2">
                        Not created yet
                    </Text>
                    <Text className="text-[12px] text-ink-3">
                        {`This goal started on ${CREATED_FMT.format(new Date(goal.createdAt))}.`}
                    </Text>
                </View>
            ) : (
                <>
                    <WeekChart
                        vals={vals}
                        target={dailyTargetFor(shown)}
                        limit={limit}
                        requiredDays={requiredDaysOf(shown)}
                        color={goalFill(goal, scheme)}
                        selected={day}
                        onSelect={(d) =>
                            setPicked(d === null ? null : { offset, day: d })
                        }
                        selectableDays={offset === 0 ? localWeekday() + 1 : 7}
                        fromDay={firstDay}
                    />

                    {/* The week's total against a weekly target. The tick is the pace:
                the fill reaching it means on track (for a limit, staying short
                of it). A past week has no tick — its mark is the bar's end. */}
                    {!daily && (
                        <View
                            accessible
                            accessibilityLabel={`${weekPct}% of the weekly ${
                                limit ? "limit" : "target"
                            }, ${
                                offset !== 0
                                    ? onPace
                                        ? "met"
                                        : "missed"
                                    : onPace
                                      ? "on pace"
                                      : limit
                                        ? "over pace"
                                        : "behind pace"
                            }`}
                        >
                            <Bar
                                pct={weekPct}
                                color={goalFill(goal, scheme)}
                                height={8}
                            >
                                {offset === 0 && (
                                    <PaceTick
                                        at={
                                            (pace / Math.max(1, weeklyTarget)) *
                                            100
                                        }
                                        filled={total >= pace}
                                        onFillColor={goalOnFill(goal, scheme)}
                                    />
                                )}
                            </Bar>
                        </View>
                    )}
                </>
            )}
        </Card>
    )
}
