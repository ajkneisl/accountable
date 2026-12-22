// What a workout card shows as proof it happened: a manual workout's photo,
// which opens full screen, or what Apple Health or Health Connect recorded
// alongside an imported one — heart rate, distance, and the device and app.
// An imported one can have a photo too, if its owner adds one with its caption.

import { useState } from "react"
import { Image, Modal, Pressable, Text, View } from "react-native"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import {
    useApi,
    type WorkoutProof as Proof,
    workoutPhotoUrl
} from "@shared/index"
import { useColors } from "../../theme"
import { HeartIcon } from "../../ui/icons"
import { type DistanceUnit, formatDistance } from "../dashboard/types"
import { reportPhoto } from "./comments"

/**
 * A workout's photo, across the card. Pressing it opens it full screen, where
 * someone else's can be reported; holding it reports it too. With [onEdit]
 * (your own recorded workout's), holding it edits it along with its caption.
 */
export function ProofPhoto({
    postID,
    photoID,
    username,
    mine,
    onEdit
}: {
    postID: string
    photoID: string
    username: string
    mine: boolean
    onEdit?: () => void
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
                onPress={() => setOpen(true)}
                onLongPress={onEdit ?? report}
                className="active:opacity-80"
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
