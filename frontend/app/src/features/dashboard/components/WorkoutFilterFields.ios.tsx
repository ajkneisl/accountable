// Which workouts count toward a workouts or calories goal, as two rows in one
// grouped box that open native menus: workout types (several can be picked; the
// menu stays open while they are) and, for a workouts goal, the minimum length.
// Elsewhere WorkoutFilterFields.tsx opens them as inline lists.
//
// React Native draws each row, so its label and value line up like the rest
// of the sheet. The SwiftUI menu sits over the whole row with an invisible
// label, there only to open on a tap: SwiftUI content drawn in a Host sized
// to fit lands off-center in a sheet, so none of what's seen comes from it.

import type { ReactNode } from "react"
import { StyleSheet, Text, View } from "react-native"
import {
    Button,
    Divider,
    Host,
    Menu,
    Rectangle,
    Toggle
} from "@expo/ui/swift-ui"
import {
    foregroundStyle,
    frame,
    menuActionDismissBehavior
} from "@expo/ui/swift-ui/modifiers"
import { useColors } from "../../../theme"
import { SheetField } from "../../../ui/Sheet"
import { ChevronIcon } from "../../../ui/icons"
import { WORKOUT_TYPES } from "../../integration/components/workoutTypes"
import {
    MIN_WORKOUT_CHOICES,
    minWorkoutLabel,
    toggleWorkoutType,
    workoutTypesSummary,
    type WorkoutFilterFieldsProps
} from "./workoutFilters"

/**
 * A menu's tap target: fills the row, and all but invisible. Fully clear
 * views don't take taps, so it keeps the faintest alpha.
 */
const TAP_TARGET = (
    <Rectangle
        modifiers={[
            foregroundStyle("#00000002"),
            frame({ maxWidth: Infinity, maxHeight: Infinity })
        ]}
    />
)

function Row({
    label,
    value,
    first = false,
    keepOpen = false,
    children
}: {
    label: string
    value: string
    first?: boolean
    /** Keep the menu open after a pick, for picking several. */
    keepOpen?: boolean
    /** The menu's items. */
    children: ReactNode
}) {
    const colors = useColors()
    return (
        <View
            className={`h-[52px] flex-row items-center justify-between px-4 ${
                first ? "" : "border-t border-line-2"
            }`}
        >
            <Text className="text-[16px] text-ink">{label}</Text>
            <View className="flex-row items-center gap-1">
                <Text className="text-[16px] text-ink-2">{value}</Text>
                <View style={{ transform: [{ rotate: "90deg" }] }}>
                    <ChevronIcon color={colors.ink3} size={16} />
                </View>
            </View>
            {/* A fixed size and no safe area, like SymbolIcon's framed Host:
                SwiftUI would otherwise inset it in the sheet. */}
            <Host style={StyleSheet.absoluteFill} ignoreSafeArea="all">
                <Menu
                    label={TAP_TARGET}
                    modifiers={
                        keepOpen ? [menuActionDismissBehavior("disabled")] : []
                    }
                >
                    {children}
                </Menu>
            </Host>
        </View>
    )
}

export function WorkoutFilterFields({
    types,
    onTypes,
    showMinWorkout,
    minWorkout,
    onMinWorkout
}: WorkoutFilterFieldsProps) {
    return (
        <SheetField label="Counts">
            <View className="overflow-hidden rounded-[14px] border border-line bg-bg-card">
                <Row
                    label="Workout type"
                    value={workoutTypesSummary(types)}
                    first
                    keepOpen
                >
                    <Button
                        label="Any type"
                        systemImage={types === null ? "checkmark" : undefined}
                        onPress={() => onTypes(null)}
                    />
                    <Divider />
                    {WORKOUT_TYPES.map((t) => (
                        <Toggle
                            key={t.value}
                            label={t.label}
                            isOn={types?.includes(t.value) ?? false}
                            onIsOnChange={() =>
                                onTypes(toggleWorkoutType(types, t.value))
                            }
                        />
                    ))}
                </Row>
                {showMinWorkout && (
                    <Row
                        label="Minimum length"
                        value={minWorkoutLabel(minWorkout)}
                    >
                        {MIN_WORKOUT_CHOICES.map((m) => (
                            <Button
                                key={m ?? "any"}
                                label={minWorkoutLabel(m)}
                                systemImage={
                                    minWorkout === m ? "checkmark" : undefined
                                }
                                onPress={() => onMinWorkout(m)}
                            />
                        ))}
                    </Row>
                )}
            </View>
        </SheetField>
    )
}
