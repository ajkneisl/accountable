// The card at the top of Home. In a competition, it's where you stand in each
// one this week and who's just ahead or behind; tapping a row opens it. Three
// or more roll up into one row of your places, which opens out into the list.
// Otherwise it's a ring of what's done today across goals and habits, with the
// goal streak; tapping it opens Goals. Renders nothing with none of either.

import { useMemo, useState } from "react"
import { Pressable, Text, View } from "react-native"
import { router } from "expo-router"
import {
    type CompetitionSummary,
    type Goal,
    type Habit,
    requiredDaysOf
} from "@shared/index"
import { useColors } from "../../../theme"
import { ChevronIcon } from "../../../ui/icons"
import { Card, RingChart, Spinner } from "../../../ui/primitives"
import { CompetitionIcon } from "../../competition/components/CompetitionIcon"
import {
    type CompetitionRank,
    ordinal,
    useCompetitionRanks
} from "../../competition/useCompetitionRanks"
import { isRestDay, localWeekday, onTrackFraction } from "../types"
import { StreakFigure } from "./StreaksCard"

/** From this many competitions, they roll up into one row until opened. */
const ROLL_UP_FROM = 3
/** Rows listed when opened, before the rest are left to the Competitions tab. */
const MAX_ROWS = 8
/** Icons stacked in the rolled-up row. */
const STACKED = 3
const STACK_ICON = 28

function goalsCount(n: number): string {
    return `${n} goal${n === 1 ? "" : "s"}`
}

/** Who's just ahead or behind, by goals on pace this week. */
function gapLine(rank: CompetitionRank | undefined, meID: string): string {
    if (!rank) return "Loading standings…"
    const { standings } = rank
    const at = standings.findIndex((s) => s.userID === meID)
    if (at < 0) return "No shared goals yet"
    if (standings.length === 1) return "Just you so far"
    const me = standings[at]
    if (at === 0) {
        const next = standings[1]
        const lead = me.goalsHit - next.goalsHit
        return lead > 0
            ? `Ahead of ${next.username} by ${goalsCount(lead)}`
            : `Tied with ${next.username}`
    }
    const above = standings[at - 1]
    const gap = above.goalsHit - me.goalsHit
    return gap > 0
        ? `${goalsCount(gap)} behind ${above.username}`
        : `Tied with ${above.username}`
}

function StandingRow({
    competition: c,
    rank,
    meID,
    divider
}: {
    competition: CompetitionSummary
    rank?: CompetitionRank
    meID: string
    divider: boolean
}) {
    const gap = gapLine(rank, meID)
    const place = rank?.rank ?? null
    return (
        <Pressable
            accessibilityRole="button"
            accessibilityLabel={`${c.name}: ${
                place ? `${ordinal(place)} of ${rank?.members}. ` : ""
            }${gap}. Open competition`}
            onPress={() =>
                router.push({
                    pathname: "/competition/[id]",
                    params: { id: c.id }
                })
            }
            className={`flex-row items-center gap-3 px-4 py-3 active:opacity-60 ${
                divider ? "border-t border-line-2" : ""
            }`}
        >
            <CompetitionIcon
                id={c.id}
                name={c.name}
                icon={c.icon}
                pictureVersion={c.pictureVersion}
                size={36}
            />
            <View className="flex-1">
                <Text
                    numberOfLines={1}
                    className="text-[16px] font-semibold text-ink"
                >
                    {c.name}
                </Text>
                <Text numberOfLines={1} className="text-[13px] text-ink-3">
                    {gap}
                </Text>
            </View>
            {!rank ? (
                <Spinner size={16} />
            ) : place ? (
                <View className="items-end">
                    <Text
                        className={`text-[20px] font-bold tracking-tight ${
                            place === 1 ? "text-lime-ink" : "text-ink"
                        }`}
                    >
                        {ordinal(place)}
                    </Text>
                    <Text className="text-[12px] text-ink-3">
                        of {rank.members}
                    </Text>
                </View>
            ) : null}
        </Pressable>
    )
}

/** "1st in 2 · 3rd in 1": the user's places, best first. */
function placesLine(ranks: (CompetitionRank | undefined)[]): string {
    if (ranks.every((r) => !r)) return "Loading standings…"
    const counts = new Map<number, number>()
    for (const r of ranks)
        if (r?.rank) counts.set(r.rank, (counts.get(r.rank) ?? 0) + 1)
    if (counts.size === 0) return "No shared goals yet"
    return [...counts]
        .sort(([a], [b]) => a - b)
        .slice(0, 3)
        .map(([place, n]) => `${ordinal(place)} in ${n}`)
        .join(" · ")
}

/** The rolled-up row: stacked icons, your places, your best, and a chevron. */
function RollUpRow({
    competitions,
    ranks,
    open,
    onPress
}: {
    competitions: CompetitionSummary[]
    ranks: Record<string, CompetitionRank>
    open: boolean
    onPress: () => void
}) {
    const colors = useColors()
    const known = competitions.map((c) => ranks[c.id])
    const places = known.flatMap((r) => (r?.rank ? [r.rank] : []))
    const best = places.length ? Math.min(...places) : null
    const line = placesLine(known)
    return (
        <Pressable
            accessibilityRole="button"
            accessibilityState={{ expanded: open }}
            accessibilityLabel={`${competitions.length} competitions: ${line}. ${
                open ? "Hide" : "Show"
            } each one`}
            onPress={onPress}
            className="flex-row items-center gap-3 px-4 py-3 active:opacity-60"
        >
            <View className="flex-row">
                {competitions.slice(0, STACKED).map((c, i) => (
                    <View
                        key={c.id}
                        style={{
                            marginLeft: i === 0 ? 0 : -STACK_ICON / 2.5,
                            borderRadius: STACK_ICON / 4 + 2,
                            zIndex: STACKED - i
                        }}
                        className="border-2 border-bg-card"
                    >
                        <CompetitionIcon
                            id={c.id}
                            name={c.name}
                            icon={c.icon}
                            pictureVersion={c.pictureVersion}
                            size={STACK_ICON}
                        />
                    </View>
                ))}
            </View>
            <View className="flex-1">
                <Text
                    numberOfLines={1}
                    className="text-[16px] font-semibold text-ink"
                >
                    {competitions.length} competitions
                </Text>
                <Text numberOfLines={1} className="text-[13px] text-ink-3">
                    {line}
                </Text>
            </View>
            {best !== null && !open && (
                <View className="items-end">
                    <Text
                        className={`text-[20px] font-bold tracking-tight ${
                            best === 1 ? "text-lime-ink" : "text-ink"
                        }`}
                    >
                        {ordinal(best)}
                    </Text>
                    <Text className="text-[12px] text-ink-3">best</Text>
                </View>
            )}
            <View
                style={{ transform: [{ rotate: open ? "-90deg" : "90deg" }] }}
            >
                <ChevronIcon color={colors.ink3} size={18} />
            </View>
        </Pressable>
    )
}

function Standings({
    competitions,
    meID
}: {
    competitions: CompetitionSummary[]
    meID: string
}) {
    const [open, setOpen] = useState(false)
    // Kept stable between renders: a new list would load the standings again.
    const listed = useMemo(
        () => competitions.slice(0, MAX_ROWS),
        [competitions]
    )
    const ranks = useCompetitionRanks(listed, meID)
    const rolled = competitions.length >= ROLL_UP_FROM
    const more = competitions.length - listed.length
    return (
        <Card className="overflow-hidden">
            {rolled && (
                <RollUpRow
                    competitions={listed}
                    ranks={ranks}
                    open={open}
                    onPress={() => setOpen((o) => !o)}
                />
            )}
            {(!rolled || open) &&
                listed.map((c, i) => (
                    <StandingRow
                        key={c.id}
                        competition={c}
                        rank={ranks[c.id]}
                        meID={meID}
                        divider={rolled || i > 0}
                    />
                ))}
            {(!rolled || open) && more > 0 && (
                <Pressable
                    accessibilityRole="button"
                    onPress={() => router.push("/competitions")}
                    className="border-t border-line-2 px-4 py-2.5 active:opacity-60"
                >
                    <Text className="text-[13px] text-ink-3">
                        {more} more competition{more === 1 ? "" : "s"}
                    </Text>
                </Pressable>
            )}
        </Card>
    )
}

/**
 * Today's ring: each goal and habit due today counts once, and is done when
 * it's met (a weekly goal, kept on pace through today; a limit, still under).
 */
function TodayRing({
    goals,
    habits,
    streak
}: {
    goals: Goal[]
    habits: Habit[]
    streak: number
}) {
    const today = localWeekday()
    const dueGoals = goals.filter((g) => !isRestDay(g))
    const dueHabits = habits.filter((h) =>
        requiredDaysOf({
            period: "DAILY",
            requiredDays: h.requiredDays
        }).includes(today)
    )
    const goalsLeft = dueGoals.filter((g) => onTrackFraction(g) < 1).length
    const habitsLeft = dueHabits.filter(
        (h) => !h.done[h.done.length - 1]
    ).length
    const due = dueGoals.length + dueHabits.length
    const done = due - goalsLeft - habitsLeft
    const pct = due === 0 ? 100 : Math.round((done / due) * 100)

    const left = [
        goalsLeft > 0 && goalsCount(goalsLeft),
        habitsLeft > 0 && `${habitsLeft} habit${habitsLeft === 1 ? "" : "s"}`
    ].filter(Boolean)
    const headline =
        due === 0 ? "Nothing due today" : `${done} of ${due} done today`
    const sub =
        due === 0
            ? "Enjoy the day off."
            : left.length
              ? `${left.join(" and ")} to go`
              : "Everything's done."

    return (
        <Pressable
            onPress={() => router.push("/goals")}
            accessibilityRole="button"
            accessibilityLabel={`${headline}. ${sub} Open Goals`}
            className="active:opacity-80"
        >
            <Card className="flex-row items-center gap-3.5 p-4">
                <RingChart pct={pct} label="" size={56} />
                <View className="flex-1">
                    <Text className="text-[17px] font-semibold tracking-tight text-ink">
                        {headline}
                    </Text>
                    <Text className="text-[13px] text-ink-3">{sub}</Text>
                </View>
                <StreakFigure streak={streak} />
            </Card>
        </Pressable>
    )
}

export function TodayCard({
    goals,
    habits,
    streak,
    competitions,
    meID
}: {
    goals: Goal[]
    habits: Habit[]
    streak: number
    competitions: CompetitionSummary[]
    meID: string | undefined
}) {
    if (competitions.length > 0 && meID)
        return <Standings competitions={competitions} meID={meID} />
    // Hidden with nothing to track; Home shows onboarding instead.
    if (goals.length === 0 && habits.length === 0) return null
    return <TodayRing goals={goals} habits={habits} streak={streak} />
}
