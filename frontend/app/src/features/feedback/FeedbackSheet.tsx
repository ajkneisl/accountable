// Sending feedback from Settings: whether it's a bug, an idea or something
// else, and what they want to say. The app's version and platform go with it,
// so a bug report says what it happened on without being asked.

import { useState } from "react"
import { Alert, Platform, Pressable, Text, TextInput, View } from "react-native"
import Constants from "expo-constants"
import {
    ApiError,
    type FeedbackKind,
    MAX_FEEDBACK,
    sendFeedback,
    useApi
} from "@shared/index"
import { useColors } from "../../theme"
import { Sheet, SheetField } from "../../ui/Sheet"
import { ErrorList } from "../../ui/primitives"

const KINDS: { kind: FeedbackKind; label: string; placeholder: string }[] = [
    {
        kind: "BUG",
        label: "Something's broken",
        placeholder: "What happened, and what did you expect?"
    },
    {
        kind: "IDEA",
        label: "An idea",
        placeholder: "What would make Beacc better for you?"
    },
    {
        kind: "OTHER",
        label: "Something else",
        placeholder: "What's on your mind?"
    }
]

/** The counter shows once this close to the limit. */
const COUNT_FROM = MAX_FEEDBACK - 200

function appVersion(): string | undefined {
    const version = Constants.expoConfig?.version
    const build = Constants.nativeBuildVersion
    if (!version) return undefined
    return build ? `${version} (${build})` : version
}

export function FeedbackSheet({ onClose }: { onClose: () => void }) {
    const api = useApi()
    const colors = useColors()
    const [kind, setKind] = useState<FeedbackKind>("BUG")
    const [message, setMessage] = useState("")
    const [busy, setBusy] = useState(false)
    const [errors, setErrors] = useState<string[]>([])
    const chosen = KINDS.find((k) => k.kind === kind) ?? KINDS[0]

    async function send() {
        if (!message.trim()) {
            setErrors(["Write something first."])
            return
        }
        setErrors([])
        setBusy(true)
        try {
            await sendFeedback(api, {
                kind,
                message,
                appVersion: appVersion(),
                platform: Platform.OS
            })
            onClose()
            Alert.alert("Thanks!", "We read every message.")
        } catch (err) {
            setErrors(
                err instanceof ApiError
                    ? err.messages
                    : ["Check your connection and try again."]
            )
        } finally {
            setBusy(false)
        }
    }

    return (
        <Sheet
            title="Send feedback"
            description="Found a bug, or have an idea? It goes straight to the people who make Beacc."
            onClose={onClose}
            action={{ label: "Send", onPress: () => void send(), busy }}
        >
            <SheetField label="What's it about?">
                <View className="gap-2">
                    {KINDS.map((k) => {
                        const selected = k.kind === kind
                        return (
                            <Pressable
                                key={k.kind}
                                accessibilityRole="radio"
                                accessibilityState={{ selected }}
                                onPress={() => setKind(k.kind)}
                                className={`flex-row items-center gap-3 rounded-[14px] border px-4 py-3.5 ${
                                    selected
                                        ? "border-ink bg-bg-card"
                                        : "border-line bg-bg-card"
                                }`}
                            >
                                <View
                                    className={`h-5 w-5 items-center justify-center rounded-full border-2 ${
                                        selected ? "border-ink" : "border-line"
                                    }`}
                                >
                                    {selected && (
                                        <View className="h-2.5 w-2.5 rounded-full bg-ink" />
                                    )}
                                </View>
                                <Text className="text-[16px] text-ink">
                                    {k.label}
                                </Text>
                            </Pressable>
                        )
                    })}
                </View>
            </SheetField>

            <SheetField
                label="Your message"
                hint={
                    message.length >= COUNT_FROM
                        ? `${MAX_FEEDBACK - message.length} characters left`
                        : undefined
                }
            >
                <TextInput
                    value={message}
                    onChangeText={setMessage}
                    placeholder={chosen.placeholder}
                    placeholderTextColor={colors.ink3}
                    multiline
                    maxLength={MAX_FEEDBACK}
                    textAlignVertical="top"
                    accessibilityLabel="Your message"
                    style={{ minHeight: 160, fontSize: 17 }}
                    className="rounded-[14px] border border-line bg-bg-card px-4 pb-3.5 pt-3.5 text-ink"
                />
            </SheetField>

            <ErrorList errors={errors} />
        </Sheet>
    )
}
