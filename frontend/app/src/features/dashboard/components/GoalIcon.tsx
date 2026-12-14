// The icon a goal's tile shows: its workout's for a workout goal that has one
// (picked, or the one type it counts), else its integration's.

import type { Goal } from "@shared/index"
import { IntegrationIcon } from "../../../ui/primitives"
import { WorkoutTypeIcon } from "../../integration/components/WorkoutTypeIcon"
import { goalWorkoutIcon } from "../types"

export function GoalIcon({
    goal,
    size
}: {
    goal: Pick<Goal, "integration" | "workoutTypes" | "icon">
    size?: number
}) {
    const workout = goalWorkoutIcon(goal)
    return workout ? (
        <WorkoutTypeIcon type={workout} size={size} />
    ) : (
        <IntegrationIcon name={goal.integration} size={size} />
    )
}
