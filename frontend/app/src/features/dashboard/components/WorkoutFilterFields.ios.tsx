// Which workouts count toward a workouts or calories goal, as two SwiftUI menus
// in one grouped box: workout types (several can be picked; the menu stays open
// while they are) and, for a workouts goal, the minimum length. Elsewhere
// WorkoutFilterFields.tsx opens them as inline lists.

import type { ReactNode } from "react"
import { View } from "react-native"
import {
    Button,
    Divider,
    HStack,
    Host,
    Image,
    Menu,
    Picker,
    Spacer,
    Text as SwiftText,
    Toggle
} from "@expo/ui/swift-ui"
import {
    font,
    foregroundStyle,
    labelsHidden,
    padding,
    menuActionDismissBehavior,
    pickerStyle,
    tag,
    tint
} from "@expo/ui/swift-ui/modifiers"
import { useColors } from "../../../theme"
import { SheetField } from "../../../ui/Sheet"
import { WORKOUT_TYPES } from "../../integration/components/workoutTypes"
import {
    MIN_WORKOUT_CHOICES,
    minWorkoutLabel,
    toggleWorkoutType,
    workoutTypesSummary,
    type WorkoutFilterFieldsProps
} from "./workoutFilters"

function Row({
    label,
    first = false,
    children
}: {
    label: string
    first?: boolean
    children: ReactNode
}) {
    const colors = useColors()
    // The label and control share one SwiftUI HStack so they sit on one line,
    // and the row centers the Host the way WorkoutTypePicker does: a Host
    // sized only to its content's height, in a fixed-height row. A SwiftUI
    // frame for the height draws its content high in the row instead.
    return (
        <View
            className={`h-[52px] justify-center ${
                first ? "" : "border-t border-line-2"
            }`}
        >
            <Host matchContents={{ vertical: true }}>
                <HStack modifiers={[padding({ leading: 16, trailing: 12 })]}>
                    <SwiftText
                        modifiers={[
                            font({ size: 16 }),
                            foregroundStyle(colors.ink)
                        ]}
                    >
                        {label}
                    </SwiftText>
                    <Spacer />
                    {children}
                </HStack>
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
    const colors = useColors()
    return (
        <SheetField label="Counts">
            <View className="rounded-[14px] border border-line bg-bg-card">
                <Row label="Workout type" first>
                    <Menu
                        label={
                            <HStack spacing={4}>
                                <SwiftText>
                                    {workoutTypesSummary(types)}
                                </SwiftText>
                                <Image
                                    systemName="chevron.up.chevron.down"
                                    size={12}
                                />
                            </HStack>
                        }
                        modifiers={[
                            tint(colors.ink2),
                            menuActionDismissBehavior("disabled")
                        ]}
                    >
                        <Button
                            label="Any type"
                            systemImage={
                                types === null ? "checkmark" : undefined
                            }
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
                    </Menu>
                </Row>
                {showMinWorkout && (
                    <Row label="Minimum length">
                        <Picker
                            label="Minimum length"
                            // SwiftUI tags can't be null, so 0 stands for any length.
                            selection={minWorkout ?? 0}
                            onSelectionChange={(m) =>
                                onMinWorkout(m ? Number(m) : null)
                            }
                            modifiers={[
                                pickerStyle("menu"),
                                labelsHidden(),
                                tint(colors.ink2)
                            ]}
                        >
                            {MIN_WORKOUT_CHOICES.map((m) => (
                                <SwiftText
                                    key={m ?? 0}
                                    modifiers={[tag(m ?? 0)]}
                                >
                                    {minWorkoutLabel(m)}
                                </SwiftText>
                            ))}
                        </Picker>
                    </Row>
                )}
            </View>
        </SheetField>
    )
}
