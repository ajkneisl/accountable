// The heart of a competition, as two of the competition screen's pages: the
// standings, answering "who's hitting their goals?", and the shared goals, a
// row each that opens up, showing every member's progress toward it. Both show one
// Monday-anchored week, shared through useCompetitionWeek, named in a heading
// at the top of the page with the prev/next week control. The owner edits and adds shared goals
// from the goals page's edit mode, as on the Goals tab.
//
// Ported from the web board. The scoring is identical; the layout is restacked for
// a phone — each member's progress row puts the name/total above its bar instead
// of laying them out in one wide flex row.

import { type ReactNode, useEffect, useRef, useState } from "react"
import { LayoutAnimation, Pressable, Text, View } from "react-native"
import {
    type CompetitionDetail,
    type CompetitionGoalBoard,
    type CompetitionMemberWeek,
    type CompetitionWeek,
    getCompetitionWeek,
    removeCompetitionGoal,
    reorderCompetitionGoals,
    updateCompetitionGoal,
    useApi,
    type WorkoutType
} from "@shared/index"
import { useColors, useScheme } from "../../../theme"
import { Avatar } from "../../../ui/Avatar"
import { CheckIcon, ChevronIcon, CrossIcon } from "../../../ui/icons"
import { ReorderList } from "../../../ui/ReorderList"
import { WeekHeading } from "../../../ui/WeekHeading"
import {
    AddCard,
    Bar,
    Button,
    Card,
    Dot,
    Mono,
    PaceTick,
    SourceTile
} from "../../../ui/primitives"
import { EditGoalSheet } from "../../dashboard/components/EditGoalSheet"
import { GoalIcon } from "../../dashboard/components/GoalIcon"
import {
    takesMinWorkout,
    takesWorkoutTypes
} from "../../dashboard/components/workoutFilters"
import {
    formatAmount,
    formatWeekRange,
    integrationVisual,
    localWeekday,
    localWeekStart,
    meetsTarget,
    streakLabel,
    unitLabel,
    workoutTypesLabel
} from "../../dashboard/types"
import { FALLBACK_BAR_COLOR, onMemberFill } from "../colors"
import {
    computeStandings,
    type DayState,
    dayStates,
    memberOnPace,
    paceTarget
} from "../standings"
import { openProfile } from "../../profile/open"
import { MemberRow } from "./MemberRow"

/** Where [id] is in [order]; goals it doesn't name (added since) go first, as new goals do. */
function rank(order: string[], id: string): number {
    const at = order.indexOf(id)
    return at < 0 ? -1 : at
}

/** A shared goal's identity: its own ID, since several can share a metric. */
function boardKey(b: {
    id?: string
    integration: string
    metric: string
    period: string
}): string {
    // Without an ID, a server from before goals had them.
    return b.id ?? `${b.integration}:${b.metric}:${b.period}`
}

/** What a shared goal is called: its name, or else its {@link goalRules}. */
function goalLabel(board: CompetitionGoalBoard): string {
    return board.name?.trim() || goalRules(board)
}

/** "5 commits / week" style label for a shared goal: what it takes to hit it. */
function goalRules(board: CompetitionGoalBoard): string {
    const unit = unitLabel(board.integration, board.metric)
    const cadence = board.period === "DAILY" ? "day" : "week"
    const target = formatAmount(board.integration, board.metric, board.target)
    const types = board.workoutTypes?.length
        ? ` · ${workoutTypesLabel(board.workoutTypes)}`
        : ""
    const minimum = board.minWorkoutMin ? ` · ${board.minWorkoutMin}+ min` : ""
    return `${target} ${unit} / ${cadence}${types}${minimum}`
}

const WEEKDAY = ["M", "T", "W", "T", "F", "S", "S"]
const WEEKDAY_NAME = [
    "Monday",
    "Tuesday",
    "Wednesday",
    "Thursday",
    "Friday",
    "Saturday",
    "Sunday"
]
const DAY_MS = 86_400_000

/**
 * M T W T F S S chips that pick one day of the week for every shared goal at
 * once; tapping the picked day again returns to the whole week. Days still to
 * come can't be picked, nor can days from before the competition started.
 */
function DayPicker({
    selected,
    from,
    selectable,
    onSelect
}: {
    selected: number | null
    /** The first day that can be picked (0 = Monday). */
    from: number
    /** How many days, counted from Monday, have started. */
    selectable: number
    onSelect: (day: number | null) => void
}) {
    return (
        <View className="flex-row gap-1.5">
            {WEEKDAY.map((d, i) => {
                const picked = selected === i
                const future = i >= selectable || i < from
                return (
                    <Pressable
                        key={i}
                        disabled={future}
                        onPress={() => onSelect(picked ? null : i)}
                        accessibilityRole="button"
                        accessibilityState={{
                            selected: picked,
                            disabled: future
                        }}
                        accessibilityLabel={WEEKDAY_NAME[i]}
                        hitSlop={4}
                        className={`h-8 flex-1 items-center justify-center rounded-[9px] ${
                            picked ? "bg-ink" : "bg-bg-sunken"
                        } ${future ? "opacity-40" : ""}`}
                    >
                        <Mono
                            className={`text-[12px] font-semibold ${
                                picked ? "text-bg" : "text-ink-3"
                            }`}
                        >
                            {d}
                        </Mono>
                    </Pressable>
                )
            })}
        </View>
    )
}

/** "Tuesday and Thursday" / "Monday, Tuesday and Friday". */
function listDays(days: number[]): string {
    const names = days.map((d) => WEEKDAY_NAME[d])
    return names.length < 2
        ? names.join("")
        : `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}`
}

/** Diameter of one day's mark on a daily goal. */
const DAY_MARK = 24

/**
 * One day of a member's week on a daily goal, as a mark that says what
 * happened without a key: a tick in their color for a day hit, a coral cross
 * for one missed, a circle filling up in their color for today, a dot for a
 * day still to come, and a dash for a day before they joined.
 */
function DayMark({
    state,
    pct,
    color,
    onColor
}: {
    state: DayState
    /** How far today is toward the target, 0–100. */
    pct: number
    color: string
    onColor: string
}) {
    const colors = useColors()
    const circle = {
        width: DAY_MARK,
        height: DAY_MARK,
        borderRadius: DAY_MARK / 2,
        alignItems: "center" as const,
        justifyContent: "center" as const
    }
    switch (state) {
        case "hit":
            return (
                <View style={[circle, { backgroundColor: color }]}>
                    <CheckIcon color={onColor} size={15} />
                </View>
            )
        case "missed":
            return (
                <View
                    style={[
                        circle,
                        {
                            backgroundColor: colors.coralSoft,
                            borderWidth: 1.5,
                            borderColor: colors.coral
                        }
                    ]}
                >
                    <CrossIcon color={colors.coralInk} size={13} />
                </View>
            )
        case "pending":
            return (
                <View
                    style={[
                        circle,
                        {
                            backgroundColor: colors.bgSunken,
                            borderWidth: 1.5,
                            borderColor: color,
                            overflow: "hidden"
                        }
                    ]}
                >
                    {/* Fills from the bottom, like a glass. */}
                    <View
                        style={{
                            position: "absolute",
                            left: 0,
                            right: 0,
                            bottom: 0,
                            height: `${pct}%`,
                            backgroundColor: color,
                            opacity: 0.55
                        }}
                    />
                </View>
            )
        case "future":
            return (
                <View style={circle}>
                    <View
                        style={{
                            width: 6,
                            height: 6,
                            borderRadius: 3,
                            backgroundColor: colors.line
                        }}
                    />
                </View>
            )
        case "excluded":
            return (
                <View style={circle}>
                    <View
                        style={{
                            width: 9,
                            height: 2,
                            borderRadius: 1,
                            backgroundColor: colors.line
                        }}
                    />
                </View>
            )
    }
}

/**
 * The weekday letters over a daily goal's marks, so each column reads as a
 * day. Today's letter is picked out.
 */
function WeekdayHeader({ today }: { today: number | null }) {
    return (
        <View className="-mb-2 flex-row" importantForAccessibility="no">
            {WEEKDAY.map((d, i) => (
                <View key={i} className="flex-1 items-center">
                    <Mono
                        className={`text-[11px] font-semibold ${
                            i === today ? "text-ink" : "text-ink-3"
                        }`}
                    >
                        {d}
                    </Mono>
                </View>
            ))}
        </View>
    )
}

/**
 * A member's week on a daily goal, one {@link DayMark} per day, Monday first,
 * in columns under the {@link WeekdayHeader}.
 */
function DayStrip({
    states,
    vals,
    target,
    color
}: {
    states: DayState[]
    vals: number[]
    target: number
    color: string
}) {
    const scheme = useScheme()
    const onColor = onMemberFill(color, scheme)
    const counted = states.filter((s) => s !== "excluded").length
    const hit = states.filter((s) => s === "hit").length
    const missed = states.flatMap((s, i) => (s === "missed" ? [i] : []))
    const label =
        `Hit ${hit} of ${counted} days` +
        (missed.length ? `, missed ${listDays(missed)}` : "")

    return (
        <View className="flex-row" accessible accessibilityLabel={label}>
            {states.map((s, i) => (
                <View key={i} className="flex-1 items-center">
                    <DayMark
                        state={s}
                        pct={Math.min(
                            100,
                            ((vals[i] ?? 0) / Math.max(1, target)) * 100
                        )}
                        color={color}
                        onColor={onColor}
                    />
                </View>
            ))}
        </View>
    )
}

/** Most avatars a goal's summary row shows before "+n". */
const STACK_MAX = 3

/**
 * The people a goal's summary is about — those on pace, or a picked day's
 * leader — as small overlapping avatars, each ringed in the card's color.
 */
function AvatarStack({
    members,
    avatars,
    colorMap
}: {
    members: CompetitionMemberWeek[]
    /** Member id → avatar version, from the competition's members. */
    avatars: Record<string, number | null | undefined>
    colorMap: Record<string, string>
}) {
    const scheme = useScheme()
    const colors = useColors()
    if (members.length === 0) return null
    const shown = members.slice(0, STACK_MAX)
    const extra = members.length - shown.length
    return (
        <View
            className="flex-row items-center"
            importantForAccessibility="no-hide-descendants"
        >
            {shown.map((m, i) => {
                const fill = colorMap[m.userID] ?? FALLBACK_BAR_COLOR
                return (
                    <View
                        key={m.userID}
                        style={{
                            marginLeft: i > 0 ? -8 : 0,
                            borderRadius: 14,
                            borderWidth: 2,
                            borderColor: colors.bgCard
                        }}
                    >
                        <Avatar
                            userID={m.userID}
                            username={m.username}
                            avatarVersion={avatars[m.userID]}
                            fill={fill}
                            onFill={onMemberFill(fill, scheme)}
                            size={24}
                        />
                    </View>
                )
            })}
            {extra > 0 && (
                <Mono className="ml-1 text-[12px] text-ink-3">+{extra}</Mono>
            )}
        </View>
    )
}

/**
 * One shared goal as a row of the goals list: its source, its target, and a
 * line saying how everyone's doing, with the avatars of those it's about.
 * Pressing it opens the detail underneath — each member's bar or days.
 */
function GoalProgress({
    board,
    currentWeek,
    day,
    meID,
    colorMap,
    avatars,
    expanded,
    onToggle,
    onEdit,
    handle
}: {
    board: CompetitionGoalBoard
    currentWeek: boolean
    /** The day picked for the whole page (0 = Monday), or null for the week. */
    day: number | null
    meID?: string
    colorMap: Record<string, string>
    /** Member id → avatar version, from the competition's members. */
    avatars: Record<string, number | null | undefined>
    /** Whether the detail is showing under the summary. */
    expanded: boolean
    onToggle: () => void
    /** Opens the edit sheet. Passed only while the page is in edit mode. */
    onEdit?: () => void
    /** The grip to drag it to another place, for every member, shown beside [onEdit]. */
    handle?: ReactNode
}) {
    const scheme = useScheme()
    const colors = useColors()
    const visual = integrationVisual(board.integration)
    const named = Boolean(board.name?.trim())
    const pace = paceTarget(board, currentWeek)
    const pacePct = Math.min(100, (pace / Math.max(1, board.target)) * 100)
    const daily = board.period === "DAILY"
    // A daily goal has to be hit every day, so its whole week shows each
    // member's days. A picked day shows that day's amount against the target.
    const dayView = daily && day === null
    const shown = (m: CompetitionMemberWeek) =>
        day !== null ? (m.vals[day] ?? 0) : m.total
    const rows = board.members.map((m) => {
        const states = dayView ? dayStates(board, m, currentWeek) : null
        return {
            m,
            states,
            onPace: memberOnPace(board, m, currentWeek),
            daysHit: states?.filter((s) => s === "hit").length ?? 0,
            counted: states?.filter((s) => s !== "excluded").length ?? 0
        }
    })
    // Days: on pace first, then most days hit, then furthest along today.
    const today = currentWeek ? localWeekday() : 6
    if (dayView)
        rows.sort(
            (a, b) =>
                Number(b.onPace) - Number(a.onPace) ||
                b.daysHit - a.daysHit ||
                (b.m.vals[today] ?? 0) - (a.m.vals[today] ?? 0)
        )
    else rows.sort((a, b) => shown(b.m) - shown(a.m))
    const amount = (v: number) =>
        formatAmount(board.integration, board.metric, v)
    // One day of a weekly goal has no target of its own, so rather than bars
    // measured against nothing, it's a plain ranking of that day's amounts.
    const rankedDay = day !== null && !daily
    const barScale = Math.max(1, board.target)

    // The summary: who's on pace for the week, or for a picked day who hit a
    // daily target, or who led a weekly goal's day.
    const dayName = day !== null ? WEEKDAY_NAME[day] : ""
    let summary: string
    let featured: CompetitionMemberWeek[]
    if (rankedDay) {
        const leader = rows[0]?.m
        featured = leader && shown(leader) > 0 ? [leader] : []
        summary = featured.length
            ? `${leader.username} led on ${dayName} with ${amount(shown(leader))}`
            : `Nothing on ${dayName} yet`
    } else if (day !== null) {
        featured = rows
            .filter((r) =>
                meetsTarget(
                    board,
                    r.m.vals[day] ?? 0,
                    board.target,
                    r.m.connected
                )
            )
            .map((r) => r.m)
        summary = `${featured.length} of ${rows.length} hit it on ${dayName}`
    } else {
        featured = rows.filter((r) => r.onPace).map((r) => r.m)
        summary = `${featured.length} of ${rows.length} ${currentWeek ? "on pace" : "hit it"}`
    }

    return (
        <View>
            <Pressable
                onPress={onToggle}
                accessibilityRole="button"
                accessibilityState={{ expanded }}
                accessibilityLabel={`${goalLabel(board)}, ${named && expanded ? `${goalRules(board)}, ` : ""}${visual.sourceLabel}. ${summary}`}
                className="flex-row items-center gap-3 px-5 py-4 active:opacity-70"
            >
                <SourceTile
                    label={visual.glyph}
                    variant={visual.tile}
                    icon={<GoalIcon goal={board} />}
                />
                <View className="flex-1 gap-0.5">
                    <Text
                        numberOfLines={1}
                        className="text-base font-semibold tracking-tight text-ink"
                    >
                        {goalLabel(board)}
                    </Text>
                    <Text numberOfLines={1} className="text-[13px] text-ink-3">
                        {summary}
                    </Text>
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
                ) : (
                    <AvatarStack
                        members={featured}
                        avatars={avatars}
                        colorMap={colorMap}
                    />
                )}
                <View
                    style={{
                        transform: [{ rotate: expanded ? "90deg" : "0deg" }]
                    }}
                >
                    <ChevronIcon color={colors.ink3} size={18} />
                </View>
            </Pressable>

            {expanded && (
                <View className="px-5 pb-5 pt-1">
                    {/* A named goal still says what it takes, for members
                        who didn't set it; unnamed, its title already does. */}
                    {named && (
                        <Text className="mb-3 text-[12px] text-ink-3">
                            {goalRules(board)}
                        </Text>
                    )}
                    {rankedDay ? (
                        <View className="gap-3">
                            {rows.map(({ m }, i) => {
                                const isMe = m.userID === meID
                                return (
                                    <Pressable
                                        key={m.userID}
                                        onPress={() => openProfile(m.userID)}
                                        accessibilityRole="button"
                                        accessibilityHint="Opens their profile"
                                        className="flex-row items-center gap-3 active:opacity-70"
                                    >
                                        <Mono className="w-4 text-[13px] text-ink-3">
                                            {i + 1}
                                        </Mono>
                                        <Dot
                                            color={
                                                colorMap[m.userID] ??
                                                FALLBACK_BAR_COLOR
                                            }
                                            size={10}
                                        />
                                        <Text
                                            numberOfLines={1}
                                            className="flex-shrink text-[14px] font-medium text-ink"
                                        >
                                            {m.username}
                                        </Text>
                                        {isMe && (
                                            <Text className="text-[11px] text-ink-3">
                                                you
                                            </Text>
                                        )}
                                        <View className="flex-1" />
                                        <Mono className="text-[14px] font-bold text-ink">
                                            {amount(shown(m))}
                                        </Mono>
                                    </Pressable>
                                )
                            })}
                        </View>
                    ) : (
                        <View className="gap-4">
                            {dayView && (
                                <WeekdayHeader
                                    today={currentWeek ? today : null}
                                />
                            )}
                            {rows.map(({ m, states, daysHit, counted }) => {
                                const isMe = m.userID === meID
                                const color =
                                    colorMap[m.userID] ?? FALLBACK_BAR_COLOR
                                const pct = Math.min(
                                    100,
                                    (shown(m) / barScale) * 100
                                )
                                return (
                                    <View key={m.userID} className="gap-2">
                                        <Pressable
                                            onPress={() =>
                                                openProfile(m.userID)
                                            }
                                            accessibilityRole="button"
                                            accessibilityHint="Opens their profile"
                                            className="flex-row items-center gap-2 active:opacity-70"
                                        >
                                            <Text
                                                numberOfLines={1}
                                                className="flex-shrink text-[14px] font-medium text-ink"
                                            >
                                                {m.username}
                                            </Text>
                                            {isMe && (
                                                <Text className="text-[11px] text-ink-3">
                                                    you
                                                </Text>
                                            )}
                                            <View className="flex-1" />
                                            <Mono className="text-[13px] text-ink-3">
                                                {states ? (
                                                    <>
                                                        <Text className="font-bold text-ink">
                                                            {daysHit}
                                                        </Text>
                                                        {`/${counted} days`}
                                                    </>
                                                ) : (
                                                    <>
                                                        <Text className="font-bold text-ink">
                                                            {amount(shown(m))}
                                                        </Text>
                                                        {`/${amount(board.target)}`}
                                                    </>
                                                )}
                                            </Mono>
                                        </Pressable>

                                        {states ? (
                                            <DayStrip
                                                states={states}
                                                vals={m.vals}
                                                target={board.target}
                                                color={color}
                                            />
                                        ) : (
                                            // Progress toward the target; weekly goals add a pace marker.
                                            <Bar
                                                pct={pct}
                                                color={color}
                                                height={10}
                                            >
                                                {!daily && day === null && (
                                                    <PaceTick
                                                        at={pacePct}
                                                        filled={pct >= pacePct}
                                                        onFillColor={onMemberFill(
                                                            color,
                                                            scheme
                                                        )}
                                                    />
                                                )}
                                            </Bar>
                                        )}
                                    </View>
                                )
                            })}
                        </View>
                    )}
                </View>
            )}
        </View>
    )
}

/**
 * The pages' week heading. Anything else that picks what a page shows — the
 * goals' day picker — goes under it as [children].
 */
function WeekBar({
    view,
    children
}: {
    view: CompetitionWeekView
    children?: ReactNode
}) {
    const { week, offset } = view
    return (
        <WeekHeading
            current={view.currentWeek}
            // The loaded week trails the one picked while it's being fetched.
            range={
                week && week.offset === offset
                    ? formatWeekRange(week.weekStart)
                    : null
            }
            canGoBack={view.canGoBack}
            onBack={view.back}
            onForward={view.forward}
        >
            {children}
        </WeekHeading>
    )
}

/** Whole weeks from the one containing [since] to the current one. */
function weeksSince(since: number, now = Date.now()): number {
    // Rounded, since a week with a DST change isn't exactly seven days long.
    return Math.max(
        0,
        Math.round(
            (localWeekStart(0, now) - localWeekStart(0, since)) / (7 * DAY_MS)
        )
    )
}

/**
 * The week a competition's pages show, and the controls that change it. Held by
 * the screen so the standings and the shared goals stay on the same week.
 *
 * [startedAt] is when the competition was created: the week it falls in is as
 * far back as the pages go. Until it's known, only the current week is shown.
 */
export function useCompetitionWeek(
    competitionId: string,
    refreshKey = 0,
    startedAt?: number
) {
    const api = useApi()
    const [offset, setOffset] = useState(0)
    const earliest = startedAt === undefined ? 0 : weeksSince(startedAt)
    const [week, setWeek] = useState<CompetitionWeek | null>(null)
    const [loading, setLoading] = useState(true)

    useEffect(() => {
        if (!competitionId) return
        let cancelled = false
        setLoading(true)
        getCompetitionWeek(api, competitionId, offset)
            .then((w) => {
                if (!cancelled) setWeek(w)
            })
            .catch(() => {
                if (!cancelled) setWeek(null)
            })
            .finally(() => {
                if (!cancelled) setLoading(false)
            })
        return () => {
            cancelled = true
        }
    }, [api, competitionId, offset, refreshKey])

    return {
        /** Weeks before the current one; 0 is this week. */
        offset,
        week,
        loading,
        currentWeek: offset === 0,
        /** False on the week the competition started in. */
        canGoBack: offset < earliest,
        back: () => setOffset((o) => Math.min(earliest, o + 1)),
        forward: () => setOffset((o) => Math.max(0, o - 1))
    }
}

export type CompetitionWeekView = ReturnType<typeof useCompetitionWeek>

/** "Hit" or "Not yet", for a goal's mark in the standings. */
function hitLabel(board: CompetitionGoalBoard, hit: boolean): string {
    return `${goalLabel(board)}: ${hit ? "on pace" : "not on pace"}`
}

/**
 * One shared goal on a standings row: its source's icon, the same one as on
 * the goal's card, with a tick in the member's color once they're on pace.
 * Until then it's faded.
 */
function GoalChip({
    board,
    hit,
    color,
    ring
}: {
    board: CompetitionGoalBoard
    hit: boolean
    color: string
    /** The row's background, round the tick so it sits apart. */
    ring: string
}) {
    const colors = useColors()
    const scheme = useScheme()
    return (
        <View
            accessible
            accessibilityLabel={hitLabel(board, hit)}
            style={{
                width: 28,
                height: 28,
                borderRadius: 9,
                backgroundColor: hit ? colors.bgSunken : "transparent",
                borderWidth: hit ? 0 : 1.5,
                borderColor: colors.line
            }}
            className="items-center justify-center"
        >
            <View style={{ opacity: hit ? 1 : 0.35 }}>
                <GoalIcon goal={board} size={16} />
            </View>
            {hit && (
                <View
                    style={{
                        position: "absolute",
                        right: -5,
                        bottom: -5,
                        width: 16,
                        height: 16,
                        borderRadius: 8,
                        borderWidth: 2,
                        borderColor: ring,
                        backgroundColor: color
                    }}
                    className="items-center justify-center"
                >
                    <CheckIcon color={onMemberFill(color, scheme)} size={9} />
                </View>
            )}
        </View>
    )
}

/** The standings page: the week's ranking, one roomy row per member. */
export function StandingsPage({
    competition,
    view,
    isOwner,
    meID,
    colors: colorMap
}: {
    competition: CompetitionDetail
    view: CompetitionWeekView
    isOwner: boolean
    meID?: string
    colors: Record<string, string>
}) {
    const colors = useColors()
    const { week, loading, currentWeek } = view
    const goalCount = week?.goals.length ?? 0
    const standings =
        week && week.goals.length > 0
            ? computeStandings(competition, week, currentWeek, colorMap)
            : null

    return (
        <>
            {(goalCount > 0 || !currentWeek) && <WeekBar view={view} />}

            {standings && week ? (
                <Card className="overflow-hidden">
                    {standings.map((s, i) => (
                        <MemberRow
                            key={s.userID}
                            rank={i + 1}
                            color={s.color}
                            userID={s.userID}
                            username={s.username}
                            avatarVersion={s.avatarVersion}
                            isMe={s.userID === meID}
                            divided={i > 0}
                            value={
                                <Mono className="text-[14px] text-ink-3">
                                    <Text className="font-bold text-ink">
                                        {s.goalsHit}
                                    </Text>
                                    /{goalCount}{" "}
                                    {goalCount === 1 ? "goal" : "goals"}
                                </Mono>
                            }
                        >
                            <View className="flex-row items-center justify-between">
                                <Text className="text-[12px] text-ink-3">
                                    {streakLabel(s.streak)}
                                </Text>
                                {/* Each shared goal as its icon, in the
                                        Goals page's order. */}
                                <View className="flex-row gap-2">
                                    {week.goals.map((g, gi) => (
                                        <GoalChip
                                            key={boardKey(g)}
                                            board={g}
                                            hit={s.hits[gi]}
                                            color={s.color}
                                            ring={
                                                s.userID === meID
                                                    ? colors.bgSunken
                                                    : colors.bgCard
                                            }
                                        />
                                    ))}
                                </View>
                            </View>
                        </MemberRow>
                    ))}
                </Card>
            ) : (
                <Card className="p-5">
                    <Text className="text-[13px] text-ink-3">
                        {loading
                            ? "Loading…"
                            : isOwner
                              ? "Add a shared goal on the Goals page to start ranking members."
                              : "No shared goals yet."}
                    </Text>
                </Card>
            )}
        </>
    )
}

/**
 * The goals page: one list with a row per shared goal, each opening to show
 * every member's progress. In [editMode] — the owner's pencil, top right — each
 * row gets an Edit button and a New shared goal card follows
 * them, like the Goals tab.
 */
export function GoalsPage({
    competition,
    view,
    editMode,
    onAdd,
    meID,
    colors: colorMap,
    onChanged
}: {
    competition: CompetitionDetail
    view: CompetitionWeekView
    editMode: boolean
    /** Opens the new shared goal sheet; owner-only. */
    onAdd?: () => void
    meID?: string
    colors: Record<string, string>
    /** Called after the owner edits or removes a shared goal. */
    onChanged: () => void
}) {
    const api = useApi()
    const { week, loading, currentWeek, offset } = view
    // A day picked for every goal at once (0 = Monday). It belongs to the week
    // it was picked in, so changing week returns to the whole week.
    const [picked, setPicked] = useState<{
        offset: number
        day: number
    } | null>(null)
    const day = picked?.offset === offset ? picked.day : null
    const [editing, setEditing] = useState<CompetitionGoalBoard | null>(null)

    // Changes only this goal, even with others on its metric, from this week on.
    async function save(
        board: CompetitionGoalBoard,
        target: number,
        minWorkoutMin: number | null,
        workoutTypes: WorkoutType[] | null,
        name: string,
        icon: WorkoutType | null
    ) {
        await updateCompetitionGoal(api, competition.id, board.id, {
            target,
            // Empty goes back to showing it by its target and metric.
            name,
            // 0 removes a minimum; other goals don't have one to change.
            ...(takesMinWorkout(board.integration, board.metric)
                ? { minWorkoutMin: minWorkoutMin ?? 0 }
                : {}),
            // Empty counts every type again, and picks the icon from them.
            ...(takesWorkoutTypes(board.integration, board.metric)
                ? { workoutTypes: workoutTypes ?? [], icon: icon ?? "" }
                : {})
        })
        onChanged()
    }

    // The owner's order, shown straight away and saved for every member behind
    // it; null until they move something. Saves go one after another.
    const [order, setOrder] = useState<string[] | null>(null)
    const savingOrder = useRef<Promise<void>>(Promise.resolve())
    const boards = week
        ? order
            ? [...week.goals].sort(
                  (a, b) => rank(order, a.id) - rank(order, b.id)
              )
            : week.goals
        : []
    function reorder(ids: string[]) {
        setOrder(ids)
        savingOrder.current = savingOrder.current
            .then(() => reorderCompetitionGoals(api, competition.id, ids))
            .then(onChanged)
            // Out of step with the server: show its order again.
            .catch(() => {
                setOrder(null)
                onChanged()
            })
    }

    async function remove(board: CompetitionGoalBoard) {
        await removeCompetitionGoal(api, competition.id, board.id)
        onChanged()
    }

    const hasGoals = week !== null && week.goals.length > 0
    // The goals that are open. Until one is pressed, the first is, so there's
    // detail to see straight away.
    const [opened, setOpened] = useState<Set<string> | null>(null)
    // Editing starts with every goal shut, so rows are short to drag. That's
    // a choice of what's open, so no goal opens by itself after, either, as
    // the first one otherwise would once another is moved to the top.
    useEffect(() => {
        if (!editMode) return
        LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut)
        setOpened(new Set())
    }, [editMode])
    const firstKey = boards[0] ? boardKey(boards[0]) : null
    const isOpen = (key: string) =>
        opened ? opened.has(key) : key === firstKey
    function toggle(key: string) {
        LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut)
        setOpened((prev) => {
            const next = new Set(prev ?? (firstKey ? [firstKey] : []))
            if (next.has(key)) next.delete(key)
            else next.add(key)
            return next
        })
    }
    const avatars: Record<string, number | null | undefined> = {}
    for (const m of competition.members) avatars[m.userID] = m.avatarVersion
    // The day the competition started, if this is the week it started in.
    const startedAt = competition.createdAt
    const firstDay =
        week && startedAt >= week.weekStart && startedAt < week.weekEnd
            ? Math.min(6, Math.floor((startedAt - week.weekStart) / DAY_MS))
            : 0

    return (
        <>
            {(hasGoals || !currentWeek) && (
                <WeekBar view={view}>
                    {hasGoals && (
                        <DayPicker
                            selected={day}
                            from={firstDay}
                            selectable={currentWeek ? localWeekday() + 1 : 7}
                            onSelect={(d) =>
                                setPicked(
                                    d === null ? null : { offset, day: d }
                                )
                            }
                        />
                    )}
                </WeekBar>
            )}

            {hasGoals ? (
                // One list, a row per goal, ruled off from each other.
                <Card className="overflow-hidden">
                    <ReorderList
                        items={boards}
                        keyOf={boardKey}
                        // Only this week lists every goal: a past one leaves
                        // out goals added since.
                        enabled={editMode && currentWeek && boards.length > 1}
                        onReorder={reorder}
                        renderItem={(board, i, handle) => {
                            const key = boardKey(board)
                            return (
                                // Filled, so a row dragged over another hides it.
                                <View
                                    className={`bg-bg-card ${
                                        i > 0 ? "border-t border-line-2" : ""
                                    }`}
                                >
                                    <GoalProgress
                                        board={board}
                                        currentWeek={currentWeek}
                                        day={day}
                                        meID={meID}
                                        colorMap={colorMap}
                                        avatars={avatars}
                                        expanded={isOpen(key)}
                                        onToggle={() => toggle(key)}
                                        onEdit={
                                            editMode
                                                ? () => setEditing(board)
                                                : undefined
                                        }
                                        handle={handle}
                                    />
                                </View>
                            )
                        }}
                    />
                </Card>
            ) : (
                <Card className="p-5">
                    <Text className="text-[13px] text-ink-3">
                        {loading ? "Loading…" : "No shared goals yet."}
                    </Text>
                </Card>
            )}

            {onAdd && <AddCard label="New shared goal" onPress={onAdd} />}

            {editing && (
                <EditGoalSheet
                    key={boardKey(editing)}
                    goal={editing}
                    shared
                    onClose={() => setEditing(null)}
                    onSave={(
                        target,
                        _color,
                        minWorkoutMin,
                        _days,
                        workoutTypes,
                        name,
                        icon
                    ) =>
                        save(
                            editing,
                            target,
                            minWorkoutMin,
                            workoutTypes,
                            name,
                            icon
                        )
                    }
                    onDelete={() => remove(editing)}
                />
            )}
        </>
    )
}
