// The heading over a competition's goals, on the Goals tab and on a profile:
// the competition's icon and name, and the whole row opens it.

import { Pressable, Text } from "react-native"
import { router } from "expo-router"
import type { Goal, GoalCompetition } from "@shared/index"
import { useColors } from "../../../theme"
import { ChevronIcon } from "../../../ui/icons"
import { CompetitionIcon } from "../../competition/components/CompetitionIcon"

/** Competition goals gathered by competition, in the order they arrive. */
export function byCompetition(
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
 * Heading over a competition's goals: the competition's icon and name, and
 * the whole row opens it. With [edit] — edit mode, on a competition the user
 * owns — it opens the competition's goals ready to edit.
 */
export function CompetitionHeading({
    competition,
    edit = false
}: {
    competition: GoalCompetition
    edit?: boolean
}) {
    const colors = useColors()
    const action = edit ? "Edit in Competition" : "Open"
    return (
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
            className="flex-row items-center gap-2 px-1 active:opacity-60"
        >
            <CompetitionIcon
                id={competition.id}
                name={competition.name}
                icon={competition.icon}
                pictureVersion={competition.pictureVersion}
                size={24}
            />
            <Text
                numberOfLines={1}
                className="flex-1 text-[17px] font-semibold tracking-tight text-ink"
            >
                {competition.name}
            </Text>
            <Text
                className={`text-[13px] font-medium ${
                    edit ? "text-ink" : "text-ink-3"
                }`}
            >
                {action}
            </Text>
            <ChevronIcon color={colors.ink3} size={16} />
        </Pressable>
    )
}
