// Photos picked for something being written, an update or a comment: taking or
// choosing them, and their thumbnails, each with a button to take it off.

import { useState } from "react"
import { Image, Pressable, View } from "react-native"
import { CrossIcon } from "../../ui/icons"
import { showMenu } from "../../ui/menu"
import { pickLibraryPhotos, pickProofPhoto } from "../common/photo"

/**
 * Up to [max] photos, as shrunk JPEGs on the device in the order they'll show.
 * [onError] hears why one couldn't be added.
 */
export function usePhotoDrafts(
    max: number,
    onError: (message: string) => void
) {
    const [photos, setPhotos] = useState<string[]>([])
    const [picking, setPicking] = useState(false)
    const room = max - photos.length

    async function add(pick: () => Promise<string[]>) {
        setPicking(true)
        try {
            const picked = await pick()
            setPhotos((prev) => [...prev, ...picked].slice(0, max))
        } catch (err) {
            onError(
                err instanceof Error
                    ? `Couldn't add that photo: ${err.message}`
                    : "Couldn't add that photo."
            )
        } finally {
            setPicking(false)
        }
    }

    /** Ask where from, then add. */
    function choose() {
        showMenu("Add a photo", [
            {
                label: "Take photo",
                run: () =>
                    void add(async () => {
                        const uri = await pickProofPhoto("camera")
                        return uri ? [uri] : []
                    })
            },
            {
                label: "Choose from library",
                run: () => void add(() => pickLibraryPhotos(room))
            }
        ])
    }

    return {
        photos,
        picking,
        room,
        choose,
        remove: (uri: string) =>
            setPhotos((prev) => prev.filter((p) => p !== uri)),
        clear: () => setPhotos([])
    }
}

/** The photos picked so far; nothing if there are none. */
export function PhotoDrafts({
    photos,
    onRemove,
    disabled = false
}: {
    photos: string[]
    onRemove: (uri: string) => void
    disabled?: boolean
}) {
    if (photos.length === 0) return null
    return (
        <View className="flex-row flex-wrap gap-2">
            {photos.map((uri, i) => (
                <View key={uri}>
                    <Image
                        source={{ uri }}
                        accessibilityIgnoresInvertColors
                        accessibilityLabel={`Photo ${i + 1}`}
                        style={{ width: 64, height: 64, borderRadius: 10 }}
                        className="bg-bg-sunken"
                    />
                    <Pressable
                        accessibilityRole="button"
                        accessibilityLabel={`Remove photo ${i + 1}`}
                        disabled={disabled}
                        hitSlop={8}
                        onPress={() => onRemove(uri)}
                        className="absolute right-1 top-1 h-5 w-5 items-center justify-center rounded-full bg-black/60 active:opacity-70"
                    >
                        <CrossIcon color="#fff" size={10} />
                    </Pressable>
                </View>
            ))}
        </View>
    )
}
