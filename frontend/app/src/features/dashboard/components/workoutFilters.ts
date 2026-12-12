// Shared by both WorkoutFilterFields variants. It lives apart from them because
// on iOS "./WorkoutFilterFields" resolves to WorkoutFilterFields.ios.tsx itself.

import type { WorkoutType } from "@shared/index"
import { WORKOUT_TYPES } from "../../integration/components/workoutTypes"
import { workoutTypesLabel } from "../types"

/** Whether a goal on this metric can be limited to some workout types. */
export function takesWorkoutTypes(
    integration: string,
    metric: string
): boolean {
    return (
        integration === "apple_fitness" &&
        (metric === "workouts" || metric === "calories")
    )
}

/** Whether a goal on this metric can have a minimum workout length. */
export function takesMinWorkout(integration: string, metric: string): boolean {
    return integration === "apple_fitness" && metric === "workouts"
}

/** Minimum workout lengths offered, in minutes; null is any length. */
export const MIN_WORKOUT_CHOICES: (number | null)[] = [null, 15, 20, 30, 45, 60]

export function minWorkoutLabel(minutes: number | null): string {
    return minutes === null ? "Any length" : `${minutes}+ min`
}

/** "Any type", "Weightlifting", "Run and Walk" or "3 types". */
export function workoutTypesSummary(types: WorkoutType[] | null): string {
    return types === null ? "Any type" : workoutTypesLabel(types)
}

/**
 * [types] with [type] switched on or off, in list order. Nothing picked, or
 * everything, is the same as no limit: null.
 */
export function toggleWorkoutType(
    types: WorkoutType[] | null,
    type: WorkoutType
): WorkoutType[] | null {
    const current = types ?? []
    const next = current.includes(type)
        ? current.filter((t) => t !== type)
        : [...current, type]
    if (next.length === 0 || next.length === WORKOUT_TYPES.length) return null
    return WORKOUT_TYPES.map((t) => t.value).filter((t) => next.includes(t))
}

export type WorkoutFilterFieldsProps = {
    /** The types that count; null counts every type. */
    types: WorkoutType[] | null
    onTypes: (types: WorkoutType[] | null) => void
    /** Offer a minimum length too: workouts goals only, not calories. */
    showMinWorkout: boolean
    minWorkout: number | null
    onMinWorkout: (minutes: number | null) => void
}
