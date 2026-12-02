// Shared by both WorkoutTypePicker variants. It lives apart from them because on
// iOS "./WorkoutTypePicker" resolves to WorkoutTypePicker.ios.tsx itself.

import type { WorkoutType } from "@shared/index"
import { WORKOUT_LABEL } from "./WorkoutCard"

export const WORKOUT_TYPES = Object.entries(WORKOUT_LABEL).map(
    ([value, label]) => ({ value: value as WorkoutType, label })
)

export type WorkoutTypePickerProps = {
    value: WorkoutType
    onChange: (type: WorkoutType) => void
}
