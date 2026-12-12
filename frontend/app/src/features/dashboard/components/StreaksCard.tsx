// Goal streak: the headline figure for the dashboard's Goals card, and the full
// card for the Goals tab: the count, the recent-days strip, and why a day
// counted or broke the streak.

import { useState } from "react"
import { Alert, Pressable, Text, View } from "react-native"
import type { DayStatus, StreakDay, StreakDayGoal } from "@shared/index"
import { Palette, useColors } from "../../../theme"
import { CheckIcon, CrossIcon, InfoIcon } from "../../../ui/icons"
import { Mono } from "../../../ui/primitives"
import { formatAmount, integrationVisual, isLimit, unitLabel } from "../types"
import { CardFigure } from "./CardFigure"

const STREAK_EXPLANATION =
    "A day counts when you hit every daily goal due that day, your own and your " +
    "competitions'. Days with nothing due don't break it. Weekly goals are " +
    "checked once the week ends."

/** Streak count with an info button that explains how days are counted. */
export function StreakFigure({ streak }: { streak: number }) {
    const colors = useColors()
    return (
        <Pressable
            accessibilityRole="button"
            accessibilityLabel={`${streak} day streak. How streaks work`}
            hitSlop={8}
            onPress={() => Alert.alert("Streaks", STREAK_EXPLANATION)}
        >
            <CardFigure
                value={String(streak)}
                caption="day streak"
                icon={<InfoIcon color={colors.ink3} size={12} />}
            />
        </Pressable>
    )
}

/**
 * Fill + outline for one day in the strip. Mirrors web's `.streak-dot` modifiers.
 * Today is reported as MISS until its goals are met, but the day isn't over — so it
 * renders as an empty outline instead of a miss.
 */
function dotStyle(colors: Palette, s: DayStatus, isToday: boolean) {
    if (isToday && s === "MISS") {
        return { borderWidth: 1.5, borderColor: colors.ink }
    }
    switch (s) {
        case "TODAY":
            return {
                backgroundColor: colors.lime,
                borderWidth: 1.5,
                borderColor: colors.ink
            }
        case "ON":
            return { backgroundColor: colors.lime }
        case "MISS":
            return { backgroundColor: colors.coral, opacity: 0.6 }
        default:
            return { backgroundColor: colors.line }
    }
}

/** Default day to explain: why the streak broke if it's at 0, else the last day that counted. */
function defaultDay(streak: number, days: { status: DayStatus }[]): number {
    const today = days.length - 1
    for (let i = today - 1; i >= 0; i--) {
        const s = days[i].status
        if (streak === 0 ? s === "MISS" : s !== "NONE") return i
    }
    return today
}

/** "Missed", "Every goal hit", "In progress"…: what [day] came to. */
function verdict(status: DayStatus, isToday: boolean): string {
    if (status === "NONE") return "Nothing due"
    if (status === "MISS") return isToday ? "In progress" : "Missed"
    return "Every goal hit"
}

function dayLabel(date: number, isToday: boolean): string {
    if (isToday) return "Today"
    return new Date(date).toLocaleDateString(undefined, {
        weekday: "short",
        month: "short",
        day: "numeric"
    })
}

/**
 * One goal's result on the explained day: "GitHub commits    2 / 5  ✕", with
 * the competition it's from under it.
 */
function GoalResult({ goal }: { goal: StreakDayGoal }) {
    const colors = useColors()
    const source = integrationVisual(goal.integration).sourceLabel
    const unit = unitLabel(goal.integration, goal.metric)
    const amount = (v: number) => formatAmount(goal.integration, goal.metric, v)
    const limit = isLimit(goal.integration, goal.metric) ? "≤ " : ""
    return (
        <View className="flex-row items-center gap-3">
            <View className="flex-1">
                <Text numberOfLines={1} className="text-[14px] text-ink-2">
                    {source} {unit}
                    {goal.period === "WEEKLY" && (
                        <Text className="text-ink-3"> · that week</Text>
                    )}
                </Text>
                {goal.competition && (
                    <Text numberOfLines={1} className="text-[12px] text-ink-3">
                        {goal.competition}
                    </Text>
                )}
            </View>
            <Mono
                className={`text-[14px] ${goal.met ? "text-ink-3" : "text-ink"}`}
            >
                {amount(goal.value)} / {limit}
                {amount(goal.target)}
            </Mono>
            {goal.met ? (
                <CheckIcon color={colors.ink3} size={14} />
            ) : (
                <CrossIcon color={colors.coral} size={14} />
            )}
        </View>
    )
}

/**
 * The Goals tab's streak: the current run and a strip of the recent days.
 * Below the strip, one day is explained by the goals that decided it, missed
 * ones first; tapping a day picks it. It starts on why the streak broke if
 * it's at 0, or the last day that counted otherwise.
 */
export function StreakSection({
    streak,
    history,
    detail
}: {
    streak: number
    history: DayStatus[]
    /** [history] with each day's goals; absent from older servers. */
    detail?: StreakDay[]
}) {
    const colors = useColors()
    const days = detail?.length === history.length ? detail : undefined
    const [picked, setPicked] = useState<number | null>(null)
    const selected = days
        ? Math.min(picked ?? defaultDay(streak, days), days.length - 1)
        : null
    const day = selected !== null && days ? days[selected] : null
    const isToday = selected === history.length - 1
    const goals = day
        ? [...day.goals].sort((a, b) => Number(a.met) - Number(b.met))
        : []

    return (
        <View className="gap-4">
            <View className="flex-row items-center justify-between">
                <View className="flex-row items-baseline gap-1.5">
                    <Mono className="text-[28px] font-bold text-ink">
                        {streak}
                    </Mono>
                    <Text className="text-[15px] text-ink-3">day streak</Text>
                </View>
                <Pressable
                    accessibilityRole="button"
                    accessibilityLabel="How streaks work"
                    hitSlop={10}
                    onPress={() => Alert.alert("Streaks", STREAK_EXPLANATION)}
                >
                    <InfoIcon color={colors.ink3} size={16} />
                </Pressable>
            </View>

            {/* Each day's whole column is its tap target, gaps included: the
                bars are narrow. The picked one is ringed. */}
            <View className="flex-row">
                {history.map((s, i) => (
                    <Pressable
                        key={i}
                        disabled={!days}
                        onPress={() => setPicked(i)}
                        accessibilityRole="button"
                        accessibilityState={{ selected: i === selected }}
                        accessibilityLabel={
                            days
                                ? `${dayLabel(days[i].date, i === history.length - 1)}: ${verdict(s, i === history.length - 1)}`
                                : undefined
                        }
                        hitSlop={{ top: 6, bottom: 6 }}
                        className="flex-1 px-[1.5px] py-1.5 active:opacity-60"
                    >
                        <View
                            style={{
                                padding: 2,
                                borderRadius: 7,
                                borderWidth: 1.5,
                                borderColor:
                                    i === selected ? colors.ink : "transparent"
                            }}
                        >
                            <View
                                style={[
                                    { height: 22, borderRadius: 4 },
                                    dotStyle(
                                        colors,
                                        s,
                                        i === history.length - 1
                                    )
                                ]}
                            />
                        </View>
                    </Pressable>
                ))}
            </View>

            {day && (
                <View className="gap-2">
                    <Text className="text-[13px] text-ink-3">
                        <Text className="font-semibold text-ink-2">
                            {dayLabel(day.date, isToday)}
                        </Text>
                        {" · "}
                        {verdict(day.status, isToday)}
                    </Text>
                    {goals.map((g) => (
                        <GoalResult
                            key={`${g.competition ?? ""}:${g.integration}:${g.metric}:${g.period}`}
                            goal={g}
                        />
                    ))}
                </View>
            )}
        </View>
    )
}
