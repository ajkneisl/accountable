// Which workouts count toward a workouts or calories goal, as two dropdowns in
// one grouped box: workout types (several can be picked) and, for a workouts
// goal, the minimum length. Each opens as a list beneath its row. iOS uses
// SwiftUI menus instead (see WorkoutFilterFields.ios.tsx).

import { useState, type ReactNode } from "react"
import { LayoutAnimation, Pressable, Text, View } from "react-native"
import { useColors } from "../../../theme"
import { SheetField } from "../../../ui/Sheet"
import { CheckIcon, ChevronIcon } from "../../../ui/icons"
import { WORKOUT_TYPES } from "../../integration/components/workoutTypes"
import {
    MIN_WORKOUT_CHOICES,
    minWorkoutLabel,
    toggleWorkoutType,
    workoutTypesSummary,
    type WorkoutFilterFieldsProps
} from "./workoutFilters"

type Open = "types" | "length" | null

function Dropdown({
    label,
    value,
    open,
    first = false,
    onToggle,
    children
}: {
    label: string
    value: string
    open: boolean
    first?: boolean
    onToggle: () => void
    children: ReactNode
}) {
    const colors = useColors()
    return (
        <View className={first ? "" : "border-t border-line-2"}>
            <Pressable
                onPress={onToggle}
                accessibilityRole="button"
                accessibilityState={{ expanded: open }}
                accessibilityLabel={`${label}: ${value}`}
                className="h-[52px] flex-row items-center justify-between px-4"
            >
                <Text className="text-[16px] text-ink">{label}</Text>
                <View className="flex-row items-center gap-1">
                    <Text className="text-[16px] text-ink-2">{value}</Text>
                    <View
                        style={{
                            transform: [{ rotate: open ? "270deg" : "90deg" }]
                        }}
                    >
                        <ChevronIcon color={colors.ink3} size={16} />
                    </View>
                </View>
            </Pressable>
            {open && <View className="pb-1.5">{children}</View>}
        </View>
    )
}

function Option({
    label,
    selected,
    onPress
}: {
    label: string
    selected: boolean
    onPress: () => void
}) {
    const colors = useColors()
    return (
        <Pressable
            onPress={onPress}
            accessibilityRole="checkbox"
            accessibilityState={{ checked: selected }}
            className="h-11 flex-row items-center justify-between pl-6 pr-4"
        >
            <Text className="text-[15px] text-ink">{label}</Text>
            {selected && <CheckIcon color={colors.ink} size={18} />}
        </Pressable>
    )
}

export function WorkoutFilterFields({
    types,
    onTypes,
    showMinWorkout,
    minWorkout,
    onMinWorkout
}: WorkoutFilterFieldsProps) {
    const [open, setOpen] = useState<Open>(null)
    function toggle(which: Open) {
        LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut)
        setOpen((prev) => (prev === which ? null : which))
    }
    function pickLength(minutes: number | null) {
        onMinWorkout(minutes)
        toggle("length")
    }

    return (
        <SheetField label="Counts">
            <View className="overflow-hidden rounded-[14px] border border-line bg-bg-card">
                <Dropdown
                    label="Workout type"
                    value={workoutTypesSummary(types)}
                    open={open === "types"}
                    first
                    onToggle={() => toggle("types")}
                >
                    <Option
                        label="Any type"
                        selected={types === null}
                        onPress={() => onTypes(null)}
                    />
                    {WORKOUT_TYPES.map((t) => (
                        <Option
                            key={t.value}
                            label={t.label}
                            selected={types?.includes(t.value) ?? false}
                            onPress={() =>
                                onTypes(toggleWorkoutType(types, t.value))
                            }
                        />
                    ))}
                </Dropdown>
                {showMinWorkout && (
                    <Dropdown
                        label="Minimum length"
                        value={minWorkoutLabel(minWorkout)}
                        open={open === "length"}
                        onToggle={() => toggle("length")}
                    >
                        {MIN_WORKOUT_CHOICES.map((m) => (
                            <Option
                                key={m ?? "any"}
                                label={minWorkoutLabel(m)}
                                selected={minWorkout === m}
                                onPress={() => pickLength(m)}
                            />
                        ))}
                    </Dropdown>
                )}
            </View>
        </SheetField>
    )
}
