// Add workout sheet — logs a workout Apple Health didn't catch. It counts the same
// as an imported one, and shows as manual on the feed and in the day's workouts.
// It needs a photo as proof, which competitors see on its card, along with a
// caption if there is one.

import { useRef, useState } from "react"
import { Image, Pressable, Text, TextInput, View } from "react-native"
import {
    ApiError,
    logWorkout,
    MAX_CAPTION,
    useApi,
    type WorkoutType
} from "@shared/index"
import { useColors } from "../../../theme"
import { Sheet, SheetField } from "../../../ui/Sheet"
import { CameraIcon, CrossIcon } from "../../../ui/icons"
import { showMenu } from "../../../ui/menu"
import { ChoiceButton, ErrorList, Spinner } from "../../../ui/primitives"
import { jpegUpload, pickProofPhoto } from "../../common/photo"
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
 * The proof photo, as one area: empty, a press takes or chooses one; filled,
 * it shows the photo, which a press replaces and the cross removes.
 */
function ProofPhoto({
    uri,
    onChange,
    onError
}: {
    uri: string | null
    onChange: (uri: string | null) => void
    onError: (message: string) => void
}) {
    const colors = useColors()
    const [busy, setBusy] = useState(false)

    async function pick(source: "camera" | "library") {
        setBusy(true)
        try {
            const picked = await pickProofPhoto(source)
            if (picked) onChange(picked)
        } catch (err) {
            onError(
                err instanceof Error
                    ? `Couldn't add that photo: ${err.message}`
                    : "Couldn't add that photo."
            )
        } finally {
            setBusy(false)
        }
    }

    function choose() {
        showMenu(uri ? "Replace photo" : "Add a photo", [
            { label: "Take photo", run: () => void pick("camera") },
            { label: "Choose from library", run: () => void pick("library") }
        ])
    }

    return (
        <View>
            <Pressable
                accessibilityRole="button"
                accessibilityLabel={
                    uri ? "Replace proof photo" : "Add a proof photo"
                }
                accessibilityState={{ busy }}
                disabled={busy}
                onPress={choose}
                style={{ height: uri ? 220 : 148 }}
                className={`items-center justify-center overflow-hidden rounded-[16px] active:opacity-80 ${
                    uri
                        ? "bg-bg-sunken"
                        : "border border-dashed border-line bg-bg-card"
                }`}
            >
                {uri ? (
                    <Image
                        source={{ uri }}
                        accessibilityIgnoresInvertColors
                        accessibilityLabel="Your proof photo"
                        style={{
                            position: "absolute",
                            width: "100%",
                            height: "100%"
                        }}
                    />
                ) : busy ? (
                    <Spinner size={22} />
                ) : (
                    <View className="items-center gap-1.5">
                        <CameraIcon color={colors.ink2} size={26} />
                        <Text className="text-[15px] font-semibold text-ink">
                            Add proof
                        </Text>
                    </View>
                )}
                {uri && busy && (
                    <View className="absolute inset-0 items-center justify-center bg-black/40">
                        <Spinner size={22} />
                    </View>
                )}
            </Pressable>
            {uri && !busy && (
                <Pressable
                    accessibilityRole="button"
                    accessibilityLabel="Remove photo"
                    hitSlop={8}
                    onPress={() => onChange(null)}
                    className="absolute right-2.5 top-2.5 h-7 w-7 items-center justify-center rounded-full bg-black/60 active:opacity-70"
                >
                    <CrossIcon color="#fff" size={13} />
                </Pressable>
            )}
        </View>
    )
}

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
            <ProofPhoto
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
