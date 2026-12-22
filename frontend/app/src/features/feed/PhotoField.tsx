// The photo slot in a workout's forms: its proof when logging one by hand, or
// the photo that goes with a caption.

import { useState } from "react"
import { Image, Pressable, Text, View } from "react-native"
import { useColors } from "../../theme"
import { CameraIcon, CrossIcon } from "../../ui/icons"
import { showMenu } from "../../ui/menu"
import { Spinner } from "../../ui/primitives"
import { pickProofPhoto } from "../common/photo"

/**
 * One photo, as one area: empty, a press takes or chooses one; filled,
 * it shows the photo, which a press replaces and the cross removes.
 */
export function PhotoField({
    uri,
    label,
    name,
    onChange,
    onError
}: {
    /** On the device or already uploaded; null for none. */
    uri: string | null
    /** Shown while it's empty, e.g. "Add proof". */
    label: string
    /** What the photo is, for screen readers, e.g. "proof photo". */
    name: string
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
                    uri ? `Replace ${name}` : `Add a ${name}`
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
                        accessibilityLabel={`Your ${name}`}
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
                            {label}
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
