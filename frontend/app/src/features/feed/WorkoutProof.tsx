// What a workout card shows as proof it happened: a manual workout's photo,
// which opens full screen, or what Apple Health or Health Connect recorded
// alongside an imported one — heart rate, distance, and the device and app.
// An imported one can have a photo too, if its owner adds one from the card.

import { useState } from "react"
import { Image, Modal, Pressable, Text, View } from "react-native"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import {
    removeFeedPostPhoto,
    setFeedPostPhoto,
    useApi,
    type WorkoutProof as Proof,
    workoutPhotoUrl
} from "@shared/index"
import { useColors } from "../../theme"
import { CameraIcon, HeartIcon } from "../../ui/icons"
import { showMenu } from "../../ui/menu"
import { Spinner } from "../../ui/primitives"
import { jpegUpload, pickProofPhoto, showUploadError } from "../common/photo"
import { type DistanceUnit, formatDistance } from "../dashboard/types"
import { reportPhoto } from "./comments"

/**
 * The photo on your own card for a workout Apple Health or Health Connect
 * recorded, which you can add, change or remove from the card. Until the feed
 * reloads, the card shows what was just uploaded; after, whatever it sends.
 */
export function useCardPhoto(postID: string, fromServer: string | null) {
    const api = useApi()
    const [busy, setBusy] = useState(false)
    // Only while the server's still says what it did when this was set.
    const [changed, setChanged] = useState<{
        over: string | null
        photoID: string | null
    } | null>(null)
    const photoID =
        changed && changed.over === fromServer ? changed.photoID : fromServer

    async function upload(source: "camera" | "library") {
        const uri = await pickProofPhoto(source)
        if (!uri) return
        setBusy(true)
        try {
            const { photoID } = await setFeedPostPhoto(
                api,
                postID,
                jpegUpload(uri)
            )
            setChanged({ over: fromServer, photoID })
        } catch (err) {
            showUploadError("Couldn't add the photo", err)
        } finally {
            setBusy(false)
        }
    }

    async function remove() {
        setBusy(true)
        try {
            await removeFeedPostPhoto(api, postID)
            setChanged({ over: fromServer, photoID: null })
        } catch (err) {
            showUploadError("Couldn't remove the photo", err)
        } finally {
            setBusy(false)
        }
    }

    /** Take or choose one; with one already there, change or remove it. */
    function openMenu() {
        if (busy) return
        const pick = [
            { label: "Take photo", run: () => void upload("camera") },
            { label: "Choose photo", run: () => void upload("library") }
        ]
        if (!photoID) showMenu("Add a photo of your workout", pick)
        else
            showMenu("Workout photo", [
                ...pick,
                {
                    label: "Remove photo",
                    destructive: true,
                    run: () => void remove()
                }
            ])
    }

    return { photoID, busy, openMenu }
}

/**
 * On your own recorded workout's card without a photo: a quiet prompt to add
 * one. It's optional, unlike on a workout you log yourself.
 */
export function AddProofPhoto({
    busy,
    onPress
}: {
    busy: boolean
    onPress: () => void
}) {
    const colors = useColors()
    return (
        <Pressable
            accessibilityRole="button"
            accessibilityLabel="Add a photo of your workout"
            accessibilityHint="Optional. Your competitors see it on this update."
            accessibilityState={{ busy }}
            disabled={busy}
            onPress={onPress}
            className="flex-row items-center gap-2.5 rounded-[12px] border border-dashed border-line bg-bg-sunken px-3.5 py-3 active:opacity-70"
        >
            {busy ? (
                <Spinner size={16} />
            ) : (
                <CameraIcon color={colors.ink2} size={18} />
            )}
            <Text className="flex-1 text-[14px] font-medium text-ink-2">
                {busy ? "Adding photo…" : "Add a photo"}
            </Text>
            <Text className="text-[12px] text-ink-3">Optional</Text>
        </Pressable>
    )
}

/**
 * A workout's photo, across the card. Pressing it opens it full screen, where
 * someone else's can be reported; holding it reports it too. With [onEdit]
 * (your own recorded workout's), holding it or Change offers to swap or remove it.
 */
export function ProofPhoto({
    postID,
    photoID,
    username,
    mine,
    onEdit,
    busy = false
}: {
    postID: string
    photoID: string
    username: string
    mine: boolean
    onEdit?: () => void
    busy?: boolean
}) {
    const api = useApi()
    const insets = useSafeAreaInsets()
    const [open, setOpen] = useState(false)
    const uri = workoutPhotoUrl(api, photoID)
    const report = mine
        ? undefined
        : () => void reportPhoto(api, postID, username)

    return (
        <>
            <Pressable
                accessibilityRole="imagebutton"
                accessibilityLabel={`${mine ? "Your" : `${username}'s`} workout photo`}
                accessibilityHint="Opens it full screen"
                accessibilityActions={
                    onEdit
                        ? [{ name: "longpress", label: "Change photo" }]
                        : undefined
                }
                onAccessibilityAction={onEdit}
                accessibilityState={{ busy }}
                onPress={() => setOpen(true)}
                onLongPress={onEdit ?? report}
                className="active:opacity-80"
                style={{ opacity: busy ? 0.5 : 1 }}
            >
                <Image
                    source={{ uri }}
                    accessibilityIgnoresInvertColors
                    resizeMode="cover"
                    style={{
                        width: "100%",
                        aspectRatio: 4 / 3,
                        borderRadius: 12
                    }}
                    className="bg-bg-sunken"
                />
            </Pressable>
            {open && (
                <Modal
                    visible
                    animationType="fade"
                    presentationStyle="fullScreen"
                    onRequestClose={() => setOpen(false)}
                >
                    <View className="flex-1 bg-black">
                        <Image
                            source={{ uri }}
                            accessibilityIgnoresInvertColors
                            resizeMode="contain"
                            style={{ flex: 1 }}
                        />
                        <View
                            style={{
                                position: "absolute",
                                top: insets.top + 8,
                                left: 0,
                                right: 0
                            }}
                            className="flex-row items-center justify-between px-5"
                        >
                            <Pressable
                                accessibilityRole="button"
                                onPress={() => setOpen(false)}
                                hitSlop={12}
                                className="active:opacity-60"
                            >
                                <Text className="text-[17px] font-semibold text-white">
                                    Done
                                </Text>
                            </Pressable>
                            {onEdit && (
                                <Pressable
                                    accessibilityRole="button"
                                    onPress={() => {
                                        setOpen(false)
                                        onEdit()
                                    }}
                                    hitSlop={12}
                                    className="active:opacity-60"
                                >
                                    <Text className="text-[17px] text-white">
                                        Change
                                    </Text>
                                </Pressable>
                            )}
                            {report && (
                                <Pressable
                                    accessibilityRole="button"
                                    onPress={report}
                                    hitSlop={12}
                                    className="active:opacity-60"
                                >
                                    <Text className="text-[17px] text-white">
                                        Report
                                    </Text>
                                </Pressable>
                            )}
                        </View>
                    </View>
                </Modal>
            )}
        </>
    )
}

/** One fact in the proof row, on a sunken pill. */
function Fact({
    children,
    icon
}: {
    children: string
    icon?: React.ReactNode
}) {
    return (
        <View className="shrink flex-row items-center gap-1.5 rounded-full bg-bg-sunken px-2.5 py-1">
            {icon}
            <Text
                numberOfLines={1}
                className="shrink text-[12px] font-medium text-ink-2"
            >
                {children}
            </Text>
        </View>
    )
}

/**
 * What an imported workout's recording says: heart rate, distance (in
 * [distanceUnit]) and what recorded it. Nothing if it recorded none of them.
 */
export function ProofFacts({
    proof,
    distanceUnit
}: {
    proof: Proof
    distanceUnit: DistanceUnit
}) {
    const colors = useColors()
    const heart =
        proof.heartRateAvg != null && proof.heartRateMax != null
            ? `${proof.heartRateAvg} avg · ${proof.heartRateMax} max bpm`
            : proof.heartRateAvg != null
              ? `${proof.heartRateAvg} avg bpm`
              : proof.heartRateMax != null
                ? `${proof.heartRateMax} max bpm`
                : null
    // "Apple Watch · Workout", or one of them; the same name only once.
    const source = [proof.device, proof.sourceApp]
        .filter((s): s is string => Boolean(s))
        .filter((s, i, all) => all.indexOf(s) === i)
        .join(" · ")
    if (!heart && !proof.distanceMeters && !source) return null

    return (
        <View
            accessible
            accessibilityLabel={[
                heart && `Heart rate ${heart}`,
                proof.distanceMeters &&
                    formatDistance(proof.distanceMeters, distanceUnit),
                source && `Recorded by ${source}`
            ]
                .filter(Boolean)
                .join(", ")}
            className="gap-1.5"
        >
            {/* Heart rate and what recorded it share a line, shrinking to fit
                rather than wrapping apart. */}
            {(heart || source) && (
                <View className="flex-row gap-1.5">
                    {heart && (
                        <Fact
                            icon={
                                <HeartIcon
                                    color={colors.coral}
                                    size={13}
                                    filled
                                />
                            }
                        >
                            {heart}
                        </Fact>
                    )}
                    {source ? <Fact>{source}</Fact> : null}
                </View>
            )}
            {proof.distanceMeters ? (
                <View className="flex-row">
                    <Fact>
                        {formatDistance(proof.distanceMeters, distanceUnit)}
                    </Fact>
                </View>
            ) : null}
        </View>
    )
}
