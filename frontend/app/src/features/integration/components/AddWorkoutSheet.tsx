// Add workout sheet — logs a workout Apple Health didn't catch. It counts the same
// as an imported one, and shows as manual on the feed and in the day's workouts.
// It needs a photo as proof, which competitors see on its card, along with a
// caption if there is one.

import { useRef, useState } from "react"
import { Pressable, Text, TextInput, View } from "react-native"
import {
    ApiError,
    logWorkout,
    MAX_CAPTION,
    useApi,
    type WorkoutType
} from "@shared/index"
import { useColors } from "../../../theme"
import { Sheet, SheetField } from "../../../ui/Sheet"
import { ChoiceButton, ErrorList } from "../../../ui/primitives"
import { jpegUpload } from "../../common/photo"
import { PhotoField } from "../../feed/PhotoField"
import { CaptionInput } from "../../feed/WorkoutCaption"
import { WorkoutTypePicker } from "./WorkoutTypePicker"

const HOUR_MS = 60 * 60 * 1000

/** Logging it later still puts it on the right day, and in the right order. */
const WHEN: { label: string; ago: number }[] = [
    { label: "Just now", ago: 0 },
    { label: "1 hr ago", ago: HOUR_MS },
    { label: "3 hrs ago", ago: 3 * HOUR_MS },
    { label: "Yesterday", ago: 24 * HOUR_MS }
]

const MINUTES_PER_DAY = 24 * 60

const WHEN_FMT = new Intl.DateTimeFormat(undefined, {
    weekday: "short",
    hour: "numeric",
    minute: "2-digit"
})

const WHOLE = /^\d+$/

/**
 * A number box with its unit after the number, inside the same border. A
 * press anywhere in the box, the unit included, focuses it.
 */
function UnitInput({
    unit,
    label,
    value,
    onChangeText,
    placeholder
}: {
    unit: string
    label: string
    value: string
    onChangeText: (text: string) => void
    placeholder: string
}) {
    const colors = useColors()
    const input = useRef<TextInput>(null)
    return (
        <Pressable
            accessible={false}
            onPress={() => input.current?.focus()}
            style={{ height: 52 }}
            className="flex-row items-center gap-2 rounded-[14px] border border-line bg-bg-card px-4"
        >
            <TextInput
                ref={input}
                keyboardType="number-pad"
                value={value}
                onChangeText={onChangeText}
                placeholder={placeholder}
                placeholderTextColor={colors.ink3}
                accessibilityLabel={label}
                style={{ flex: 1, height: "100%", fontSize: 17 }}
                className="text-ink"
            />
            <Text className="text-[15px] text-ink-3">{unit}</Text>
        </Pressable>
    )
}

export function AddWorkoutSheet({
    onClose,
    onCreated
}: {
    onClose: () => void
    onCreated: () => void
}) {
    const api = useApi()
    const [photo, setPhoto] = useState<string | null>(null)
    const [caption, setCaption] = useState("")
    const [type, setType] = useState<WorkoutType>("WEIGHTLIFTING")
    const [ago, setAgo] = useState(0)
    // Left blank rather than guessed: these feed into goals and what others see.
    const [duration, setDuration] = useState("")
    const [calories, setCalories] = useState("")
    const [submitting, setSubmitting] = useState(false)
    const [errors, setErrors] = useState<string[]>([])

    async function submit() {
        const mins = duration.trim()
        const kcal = calories.trim()
        const issues = [
            !photo && "Add a photo as proof of your workout.",
            (!WHOLE.test(mins) ||
                Number(mins) < 1 ||
                Number(mins) > MINUTES_PER_DAY) &&
                "Enter how many minutes it lasted.",
            kcal !== "" &&
                !WHOLE.test(kcal) &&
                "Calories must be a whole number."
        ].filter((issue): issue is string => !!issue)
        setErrors(issues)
        if (issues.length || !photo) return

        setSubmitting(true)
        try {
            await logWorkout(
                api,
                {
                    type,
                    durationMin: Number(mins),
                    calories: kcal === "" ? 0 : Number(kcal),
                    happenedAt: Date.now() - ago,
                    caption
                },
                jpegUpload(photo)
            )
            onCreated()
            onClose()
        } catch (err) {
            setErrors(
                err instanceof ApiError
                    ? err.messages
                    : ["Check your connection and try again."]
            )
        } finally {
            setSubmitting(false)
        }
    }

    return (
        <Sheet
            title="Log a workout"
            onClose={onClose}
            action={{
                label: "Log workout",
                onPress: () => void submit(),
                busy: submitting
            }}
        >
            <PhotoField
                label="Add proof"
                name="proof photo"
                uri={photo}
                onChange={setPhoto}
                onError={(message) => setErrors([message])}
            />

            <SheetField
                label="Caption"
                hint={
                    caption.length >= MAX_CAPTION - 40
                        ? `${MAX_CAPTION - caption.length} characters left`
                        : undefined
                }
            >
                <CaptionInput value={caption} onChangeText={setCaption} />
            </SheetField>

            <SheetField label="Type">
                <WorkoutTypePicker value={type} onChange={setType} />
            </SheetField>

            <SheetField
                label="When"
                hint={WHEN_FMT.format(new Date(Date.now() - ago))}
            >
                <View className="flex-row flex-wrap gap-2">
                    {WHEN.map((w) => (
                        <ChoiceButton
                            key={w.label}
                            selected={ago === w.ago}
                            onPress={() => setAgo(w.ago)}
                            className="px-3.5 py-2.5"
                        >
                            <Text className="text-[15px] font-semibold text-ink">
                                {w.label}
                            </Text>
                        </ChoiceButton>
                    ))}
                </View>
            </SheetField>

            <View className="flex-row gap-3">
                <View className="flex-1">
                    <SheetField label="Duration">
                        <UnitInput
                            unit="min"
                            label="Duration in minutes"
                            value={duration}
                            onChangeText={setDuration}
                            placeholder="0"
                        />
                    </SheetField>
                </View>
                <View className="flex-1">
                    <SheetField label="Calories">
                        <UnitInput
                            unit="kcal"
                            label="Calories burned, optional"
                            value={calories}
                            onChangeText={setCalories}
                            placeholder="Optional"
                        />
                    </SheetField>
                </View>
            </View>

            <ErrorList errors={errors} />
        </Sheet>
    )
}
