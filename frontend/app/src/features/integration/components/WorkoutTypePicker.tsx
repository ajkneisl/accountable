// The workout type as a wrap of chips. iOS uses a SwiftUI menu picker instead
// (see WorkoutTypePicker.ios.tsx).

import { Text, View } from "react-native"
import { ChoiceButton } from "../../../ui/primitives"
import { WORKOUT_TYPES, type WorkoutTypePickerProps } from "./workoutTypes"

export function WorkoutTypePicker({ value, onChange }: WorkoutTypePickerProps) {
    return (
        <View className="flex-row flex-wrap gap-2">
            {WORKOUT_TYPES.map((t) => (
                <ChoiceButton
                    key={t.value}
                    selected={value === t.value}
                    onPress={() => onChange(t.value)}
                    className="px-3.5 py-2.5"
                >
                    <Text className="text-[15px] font-semibold text-ink">
                        {t.label}
                    </Text>
                </ChoiceButton>
            ))}
        </View>
    )
}
