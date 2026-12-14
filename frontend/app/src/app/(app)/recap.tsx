// Last week's recap sheet, opened from Monday's competition recap notification:
// where the user finished in each competition, with everyone's ranking under it.
// A native form sheet over whatever tab was open (see the (app) layout).
//
// Ranked the way the notification was: by goals met last week, then streak, and
// only competitions with a shared goal and someone to compete against. Tapping a
// competition closes the sheet and opens it on the stack underneath.

import { router } from "expo-router"
import { useAtomValue } from "jotai"
import { Pressable, ScrollView, Text, View } from "react-native"
import type { CompetitionSummary } from "@shared/index"
import { userAtom } from "../../auth"
import { useAppData } from "../../features/common/AppData"
import { onMemberFill } from "../../features/competition/colors"
import { CompetitionIcon } from "../../features/competition/components/CompetitionIcon"
import type { MemberStanding } from "../../features/competition/standings"
import {
    type CompetitionRank,
    ordinal,
    useCompetitionRanks
} from "../../features/competition/useCompetitionRanks"
import {
    formatWeekRange,
    localWeekStart
} from "../../features/dashboard/types"
import { useScheme } from "../../theme"
import { Avatar } from "../../ui/Avatar"
import { Card, Display, Mono } from "../../ui/primitives"

/** Weeks back the recap covers: last week. */
const LAST_WEEK = 1

/** A member's place, shared with anyone they tie: 1 + how many beat them. */
function placeOf(standings: MemberStanding[], s: MemberStanding): number {
    return (
        1 +
        standings.filter(
            (o) =>
                o.goalsHit > s.goalsHit ||
                (o.goalsHit === s.goalsHit && o.streak > s.streak)
        ).length
    )
}

/** "You won", "You tied for 1st", "You finished 3rd of 5". */
function result(standings: MemberStanding[], meID: string): string {
    const me = standings.find((s) => s.userID === meID)
    if (!me) return `${standings.length} members`
    const place = placeOf(standings, me)
    if (place > 1)
        return `You finished ${ordinal(place)} of ${standings.length}`
    const tied = standings.some(
        (s) => s.userID !== meID && placeOf(standings, s) === 1
    )
    return tied ? "You tied for 1st" : "You won"
}

export default function Recap() {
    const { data, loading } = useAppData()
    const user = useAtomValue(userAtom)
    const scheme = useScheme()
    const meID = user?.userID
    const ranks = useCompetitionRanks(
        data.competitions,
        meID,
        LAST_WEEK,
        scheme
    )

    // Only what the notification counted: a shared goal and a rival.
    const ranked = data.competitions.flatMap((c) => {
        const rank = ranks[c.id]
        if (!rank || rank.standings.length < 2) return []
        return [{ competition: c, rank }]
    })
    const pending = loading || data.competitions.some((c) => !ranks[c.id])

    function open(id: string) {
        router.back()
        router.push({ pathname: "/competition/[id]", params: { id } })
    }

    return (
        <ScrollView
            contentContainerClassName="gap-4 px-5 pb-10 pt-8"
            showsVerticalScrollIndicator={false}
        >
            <View className="gap-1">
                <Display size={28}>Last week</Display>
                <Text className="text-[14px] text-ink-3">
                    {formatWeekRange(localWeekStart(LAST_WEEK))}
                </Text>
            </View>

            {ranked.map(({ competition, rank }) => (
                <CompetitionRecap
                    key={competition.id}
                    competition={competition}
                    rank={rank}
                    meID={meID ?? ""}
                    onOpen={() => open(competition.id)}
                />
            ))}

            {ranked.length === 0 && (
                <Card className="p-5">
                    <Text className="text-[13px] text-ink-3">
                        {pending
                            ? "Loading…"
                            : "None of your competitions had anyone to rank against last week."}
                    </Text>
                </Card>
            )}
        </ScrollView>
    )
}

function CompetitionRecap({
    competition: c,
    rank,
    meID,
    onOpen
}: {
    competition: CompetitionSummary
    rank: CompetitionRank
    meID: string
    onOpen: () => void
}) {
    const { standings } = rank
    const goalCount = standings[0]?.hits.length ?? 0
    return (
        <Card className="overflow-hidden">
            <Pressable
                accessibilityRole="button"
                accessibilityHint="Opens the competition"
                onPress={onOpen}
                className="flex-row items-center gap-3 p-4 active:opacity-70"
            >
                <CompetitionIcon
                    id={c.id}
                    name={c.name}
                    icon={c.icon}
                    pictureVersion={c.pictureVersion}
                />
                <View className="flex-1">
                    <Text
                        numberOfLines={1}
                        className="text-[16px] font-semibold tracking-tight text-ink"
                    >
                        {c.name}
                    </Text>
                    <Text className="text-[13px] text-ink-3">
                        {result(standings, meID)}
                    </Text>
                </View>
                <Text className="text-base text-ink-3">›</Text>
            </Pressable>

            {standings.map((s) => (
                <RankRow
                    key={s.userID}
                    place={placeOf(standings, s)}
                    standing={s}
                    isMe={s.userID === meID}
                    goalCount={goalCount}
                />
            ))}
        </Card>
    )
}

/** One member: their place, picture, name and goals met. */
function RankRow({
    place,
    standing: s,
    isMe,
    goalCount
}: {
    place: number
    standing: MemberStanding
    isMe: boolean
    goalCount: number
}) {
    const scheme = useScheme()
    return (
        <View
            className={`flex-row items-center gap-3 border-t border-line-2 px-4 py-2.5 ${
                isMe ? "bg-bg-sunken" : ""
            }`}
        >
            <Mono className="w-5 text-center text-[13px] font-bold text-ink-2">
                {place}
            </Mono>
            <Avatar
                userID={s.userID}
                username={s.username}
                avatarVersion={s.avatarVersion}
                fill={s.color}
                onFill={onMemberFill(s.color, scheme)}
                size={26}
                ring={2}
            />
            <View className="flex-1 flex-row items-center gap-2">
                <Text
                    numberOfLines={1}
                    className="flex-shrink text-[15px] font-semibold text-ink"
                >
                    {s.username}
                </Text>
                {isMe && <Text className="text-[11px] text-ink-3">you</Text>}
            </View>
            <Mono className="text-[13px] text-ink-3">
                <Text className="font-bold text-ink">{s.goalsHit}</Text>
                /{goalCount}
            </Mono>
        </View>
    )
}
