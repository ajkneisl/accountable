// A workout goal's icon, picked from beside its name in the edit sheet: a
// button showing the icon now, and the grid it opens beneath. "Auto" follows
// the goal's workout types (a runs-only goal shows a runner); any other choice
// sticks whatever types it counts.

import type { ReactNode } from "react"
import type { WorkoutType } from "@shared/index"
import { Pressable, Text, View } from "react-native"
import { IntegrationIcon } from "../../../ui/primitives"
import { WorkoutTypeIcon } from "../../integration/components/WorkoutTypeIcon"
import { WORKOUT_TYPES } from "../../integration/components/workoutTypes"
import { workoutLabel } from "../../integration/components/WorkoutCard"

/** [type]'s icon, or the Workout source's own when there's none. */
function IconFor({ type }: { type: WorkoutType | null }) {
    return type ? (
        <WorkoutTypeIcon type={type} />
    ) : (
        <IntegrationIcon name="apple_fitness" />
    )
}

/** The icon now, as a button the height of the name input that opens the grid. */
export function GoalIconButton({
    shown,
    open,
    onPress
}: {
    /** The icon the card will show; null for the Workout source's own. */
    shown: WorkoutType | null
    open: boolean
    onPress: () => void
}) {
    return (
        <Pressable
            onPress={onPress}
            accessibilityRole="button"
            accessibilityLabel={`Icon: ${shown ? workoutLabel(shown) : "Workout"}`}
            accessibilityHint="Changes the goal's icon"
            accessibilityState={{ expanded: open }}
            className={`h-[52px] w-[52px] items-center justify-center rounded-[14px] border ${
                open ? "border-ink bg-bg-sunken" : "border-line bg-bg-card"
            }`}
        >
            <IconFor type={shown} />
        </Pressable>
    )
}

function Tile({
    label,
    selected,
    onPress,
    children
}: {
    label: string
    selected: boolean
    onPress: () => void
    children: ReactNode
}) {
    return (
        <Pressable
            onPress={onPress}
            accessibilityRole="radio"
            accessibilityLabel={label}
            accessibilityState={{ selected }}
            className="w-[64px] items-center gap-1"
        >
            <View
                className={`h-[52px] w-[52px] items-center justify-center rounded-[14px] border-[1.5px] ${
                    selected
                        ? "border-ink bg-bg-sunken"
                        : "border-line bg-bg-card"
                }`}
            >
                {children}
            </View>
            <Text numberOfLines={1} className="text-[11px] text-ink-3">
                {label}
            </Text>
        </Pressable>
    )
}

/**
 * Every icon a workout goal can take. [value] null is Auto, which shows
 * [auto]: the icon its workout types pick, or null for the Workout source's.
 */
export function GoalIconGrid({
    value,
    auto,
    onChange
}: {
    value: WorkoutType | null
    auto: WorkoutType | null
    onChange: (icon: WorkoutType | null) => void
}) {
    return (
        <View
            accessibilityRole="radiogroup"
            className="mt-3 flex-row flex-wrap gap-x-1 gap-y-3 rounded-[14px] border border-line bg-bg-card p-3"
        >
            <Tile
                label="Auto"
                selected={value === null}
                onPress={() => onChange(null)}
            >
                <IconFor type={auto} />
            </Tile>
            {WORKOUT_TYPES.map((t) => (
                <Tile
                    key={t.value}
                    label={t.label}
                    selected={value === t.value}
                    onPress={() => onChange(t.value)}
                >
                    <WorkoutTypeIcon type={t.value} />
                </Tile>
            ))}
        </View>
    )
}
