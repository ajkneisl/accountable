// Goals — the goal streak and every goal with its progress for the week, followed by the
// goals of the user's competitions, grouped under a heading per competition. The heading rolls
// its goals up into a one-line summary (remembered across launches; with more than one
// competition they start rolled up), and its link opens it.
// One week heading above the cards picks the week for all of them.
// Data comes from the AppDataProvider mounted above the tabs.
// The pencil in the top right toggles edit mode, which gives each of the user's own goals an
// Edit button and a grip to hold and drag it to another place in the list (the order is saved,
// and is the dashboard's too); the New goal card is always under them. Competition goals are edited from their
// competition, so in edit mode the heading of one the user owns leads there instead.

import { useState } from "react"
import { LayoutAnimation, Pressable, Text, View } from "react-native"
import { router } from "expo-router"
import { useAtomValue } from "jotai"
import type { Goal, GoalCompetition } from "@shared/index"
import { userAtom } from "../../../auth"
import { useAppData } from "../../../features/common/AppData"
import { CompetitionIcon } from "../../../features/competition/components/CompetitionIcon"
import { GoalCard } from "../../../features/dashboard/components/GoalCard"
import { StreakSection } from "../../../features/dashboard/components/StreaksCard"
import { MissingConnectionsCard } from "../../../features/integration/MissingConnections"
import {
    formatWeekRange,
    goalKey,
    localWeekStart,
    meetsTarget
} from "../../../features/dashboard/types"
import { useRolledUp } from "../../../features/dashboard/useRolledUp"
import { EmptyState } from "../../../ui/EmptyState"
import { LoadError } from "../../../ui/LoadError"
import { EditModeButton } from "../../../ui/EditModeButton"
import { ReorderList } from "../../../ui/ReorderList"
import { Screen } from "../../../ui/Screen"
import { AccountButton } from "../../../features/account/AccountButton"
import { WeekHeading } from "../../../ui/WeekHeading"
import { ChevronIcon } from "../../../ui/icons"
import { AddCard, Card, PageTitle, Spinner } from "../../../ui/primitives"
import { useColors } from "../../../theme"

/** Competition goals gathered by competition, in the order they arrive. */
function byCompetition(
    goals: Goal[]
): { competition: GoalCompetition; goals: Goal[] }[] {
    const groups = new Map<
        string,
        { competition: GoalCompetition; goals: Goal[] }
    >()
    for (const goal of goals) {
        if (!goal.competition) continue
        const group = groups.get(goal.competition.id)
        if (group) group.goals.push(goal)
        else
            groups.set(goal.competition.id, {
                competition: goal.competition,
                goals: [goal]
            })
    }
    return [...groups.values()]
}

/**
 * Heading over a competition's goals: a roll-up toggle with the competition's
 * icon and name, and on the right a link that opens it. Rolled up, the heading
 * says how its goals stand instead. With [edit] — edit mode, on a competition
 * the user owns — the link opens the competition's goals ready to edit.
 */
function CompetitionHeading({
    competition,
    goals,
    offset,
    edit,
    rolledUp,
    onToggle
}: {
    competition: GoalCompetition
    goals: Goal[]
    /** The week shown; only this week's standing is in hand for the summary. */
    offset: number
    edit: boolean
    rolledUp: boolean
    onToggle: () => void
}) {
    const colors = useColors()
    const action = edit ? "Edit in Competition" : "Open"
    const met = goals.filter((g) =>
        meetsTarget(g, g.progress, g.target, g.connected)
    )
    const summary =
        offset === 0
            ? `${met.length} of ${goals.length} met`
            : `${goals.length} goal${goals.length === 1 ? "" : "s"}`
    return (
        <View className="flex-row items-center gap-3 px-1">
            <Pressable
                accessibilityRole="button"
                accessibilityState={{ expanded: !rolledUp }}
                accessibilityLabel={`${competition.name} goals, ${summary}`}
                onPress={onToggle}
                hitSlop={8}
                className="flex-1 flex-row items-center gap-2 active:opacity-60"
            >
                <View
                    style={{
                        transform: [{ rotate: rolledUp ? "0deg" : "90deg" }]
                    }}
                >
                    <ChevronIcon color={colors.ink3} size={16} />
                </View>
                <CompetitionIcon
                    id={competition.id}
                    name={competition.name}
                    icon={competition.icon}
                    pictureVersion={competition.pictureVersion}
                    size={24}
                />
                <Text
                    numberOfLines={1}
                    className="flex-shrink text-[17px] font-semibold tracking-tight text-ink"
                >
                    {competition.name}
                </Text>
                {rolledUp && (
                    <Text
                        numberOfLines={1}
                        className="flex-shrink-0 text-[13px] text-ink-3"
                    >
                        {summary}
                    </Text>
                )}
            </Pressable>
            <Pressable
                accessibilityRole="link"
                accessibilityLabel={
                    edit
                        ? `Edit goals in competition ${competition.name}`
                        : `Open competition ${competition.name}`
                }
                onPress={() =>
                    router.push({
                        pathname: "/competition/[id]",
                        params: edit
                            ? { id: competition.id, edit: "1" }
                            : { id: competition.id }
                    })
                }
                hitSlop={8}
                className="flex-row items-center gap-0.5 active:opacity-60"
            >
                <Text
                    className={`text-[13px] font-medium ${
                        edit ? "text-ink" : "text-ink-3"
                    }`}
                >
                    {action}
                </Text>
                <ChevronIcon color={colors.ink3} size={16} />
            </Pressable>
        </View>
    )
}

export default function Goals() {
    const {
        data,
        loading,
        error,
        reload,
        openNewGoal,
        openEditGoal,
        setGoalOrder
    } = useAppData()
    const goals = data.goals
    const competitionGoals = data.competitionGoals
    const allGoals = [...goals, ...competitionGoals]
    const user = useAtomValue(userAtom)
    const groups = byCompetition(competitionGoals)
    // Competitions whose goals the user can change, from their own goals page.
    const owned = new Set(
        data.competitions
            .filter((c) => c.ownerID === user?.userID)
            .map((c) => c.id)
    )
    const canEdit =
        goals.length > 0 || groups.some((g) => owned.has(g.competition.id))
    const [editing, setEditing] = useState(false)
    // Nothing left to edit (e.g. the last goal was just deleted): leave edit mode.
    const editMode = editing && canEdit
    // The week every card shows: 0 = this week, 1 = last week, …
    const [offset, setOffset] = useState(0)
    // Competitions whose goals are rolled up under their heading. With more
    // than one, they start rolled up so the page isn't a wall of cards.
    const [isRolledUp, toggleRolledUp] = useRolledUp(groups.length > 1)

    return (
        <Screen
            refreshing={loading}
            onRefresh={reload}
            topRight={
                <View className="flex-row gap-2.5">
                    {canEdit && (
                        <EditModeButton
                            editing={editMode}
                            noun="goals"
                            onChange={setEditing}
                        />
                    )}
                    <AccountButton />
                </View>
            }
        >
            <PageTitle>Goals</PageTitle>

            {error !== null && (
                <LoadError message={error} onRetry={reload} busy={loading} />
            )}

            <MissingConnectionsCard goals={allGoals} />

            {allGoals.length === 0 && loading && (
                <View className="items-center py-10">
                    <Spinner size={32} />
                </View>
            )}

            {allGoals.length === 0 && !loading && error === null && (
                <EmptyState
                    framed
                    title="No goals yet"
                    action={{ label: "New goal", onPress: openNewGoal }}
                />
            )}

            {/* The streak counts competition goals too, so it's here with only those. */}
            {allGoals.length > 0 && (
                <Card className="p-4">
                    <StreakSection
                        streak={data.streak}
                        history={data.history}
                        detail={data.historyDetail}
                        goals={allGoals}
                    />
                </Card>
            )}

            {allGoals.length > 0 && (
                <WeekHeading
                    current={offset === 0}
                    range={formatWeekRange(localWeekStart(offset))}
                    onBack={() => setOffset((o) => o + 1)}
                    onForward={() => setOffset((o) => Math.max(0, o - 1))}
                />
            )}

            {/* Same spacing as the screen's other cards. */}
            {goals.length > 0 && (
                <ReorderList
                    items={goals}
                    keyOf={goalKey}
                    gap={20}
                    enabled={editMode && goals.length > 1}
                    onReorder={setGoalOrder}
                    renderItem={(g, _index, handle) => (
                        <GoalCard
                            goal={g}
                            offset={offset}
                            onEdit={
                                editMode
                                    ? () => openEditGoal(goalKey(g))
                                    : undefined
                            }
                            handle={handle}
                        />
                    )}
                />
            )}

            {/* An empty page has its own New goal button. */}
            {allGoals.length > 0 && (
                <AddCard label="New goal" onPress={openNewGoal} />
            )}

            {groups.map(({ competition, goals }) => (
                <View key={competition.id} className="mt-2 gap-3">
                    <CompetitionHeading
                        competition={competition}
                        goals={goals}
                        offset={offset}
                        edit={editMode && owned.has(competition.id)}
                        rolledUp={isRolledUp(competition.id)}
                        onToggle={() => {
                            LayoutAnimation.configureNext(
                                LayoutAnimation.Presets.easeInEaseOut
                            )
                            toggleRolledUp(competition.id)
                        }}
                    />
                    {!isRolledUp(competition.id) && (
                        <View className="gap-5">
                            {goals.map((g) => (
                                <GoalCard
                                    key={goalKey(g)}
                                    goal={g}
                                    offset={offset}
                                />
                            ))}
                        </View>
                    )}
                </View>
            ))}
        </Screen>
    )
}
