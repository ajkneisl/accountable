// What a workout's owner adds to it: an optional caption and, on one Apple
// Health or Health Connect recorded, a photo. Both are written in one sheet
// opened from the card. A workout logged by hand keeps its proof photo, so
// there the sheet is only the caption.

import { useState } from "react"
import { Pressable, Text } from "react-native"
import {
    ApiError,
    MAX_CAPTION,
    removeFeedPostPhoto,
    setFeedPostCaption,
    setFeedPostPhoto,
    useApi,
    workoutPhotoUrl
} from "@shared/index"
import { useColors } from "../../theme"
import { Sheet, SheetField } from "../../ui/Sheet"
import { CameraIcon, PencilIcon } from "../../ui/icons"
import { ErrorList, Input } from "../../ui/primitives"
import { jpegUpload } from "../common/photo"
import { reportCaption } from "./comments"
import { PhotoField } from "./PhotoField"
import { ProofPhoto } from "./WorkoutProof"

/**
 * [fromServer], or what was just saved over it: until the feed reloads, your
 * card shows the change; after, whatever the server sends.
 */
function useSaved(fromServer: string | null) {
    const [changed, setChanged] = useState<{
        over: string | null
        value: string | null
    } | null>(null)
    return [
        // Only while the server's still says what it did when this was set.
        changed && changed.over === fromServer ? changed.value : fromServer,
        (value: string | null) => setChanged({ over: fromServer, value })
    ] as const
}

export function CaptionInput({
    value,
    onChangeText,
    autoFocus = false
}: {
    value: string
    onChangeText: (text: string) => void
    autoFocus?: boolean
}) {
    return (
        <Input
            multiline
            autoFocus={autoFocus}
            value={value}
            onChangeText={onChangeText}
            maxLength={MAX_CAPTION}
            placeholder="Optional"
            accessibilityLabel="Caption, optional"
            textAlignVertical="top"
            style={{ height: 96, paddingTop: 14, paddingBottom: 14 }}
        />
    )
}

/**
 * Writing or changing the caption on your own workout, and with [canAddPhoto]
 * its photo. Nothing's sent until Save; saving the caption blank removes it.
 */
function CaptionSheet({
    postID,
    caption,
    photoID,
    canAddPhoto,
    onClose,
    onCaptionSaved,
    onPhotoSaved
}: {
    postID: string
    caption: string | null
    photoID: string | null
    canAddPhoto: boolean
    onClose: () => void
    /** With the caption as the server stored it, or null if it was cleared. */
    onCaptionSaved: (caption: string | null) => void
    /** With the new photo's ID, or null if it was removed. */
    onPhotoSaved: (photoID: string | null) => void
}) {
    const api = useApi()
    const [draft, setDraft] = useState(caption ?? "")
    // A picked photo's file, null to remove the one there, undefined to leave it.
    const [photo, setPhoto] = useState<string | null | undefined>(undefined)
    const [busy, setBusy] = useState(false)
    const [errors, setErrors] = useState<string[]>([])
    const photoUri =
        photo !== undefined
            ? photo
            : photoID
              ? workoutPhotoUrl(api, photoID)
              : null

    async function save() {
        setErrors([])
        setBusy(true)
        try {
            if (photo) {
                const saved = await setFeedPostPhoto(
                    api,
                    postID,
                    jpegUpload(photo)
                )
                onPhotoSaved(saved.photoID)
            } else if (photo === null && photoID) {
                await removeFeedPostPhoto(api, postID)
                onPhotoSaved(null)
            }
            // Done with, so trying again after the caption fails won't resend it.
            setPhoto(undefined)
            if (draft.trim() !== (caption ?? ""))
                onCaptionSaved(await setFeedPostCaption(api, postID, draft))
            onClose()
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
            title={caption ? "Edit caption" : "Add a caption"}
            onClose={onClose}
            action={{ label: "Save", onPress: () => void save(), busy }}
        >
            <SheetField hint={`${MAX_CAPTION - draft.length} characters left`}>
                <CaptionInput autoFocus value={draft} onChangeText={setDraft} />
            </SheetField>
            {canAddPhoto && (
                <PhotoField
                    label="Add a photo"
                    name="workout photo"
                    uri={photoUri}
                    onChange={setPhoto}
                    onError={(message) => setErrors([message])}
                />
            )}
            <ErrorList errors={errors} />
        </Sheet>
    )
}

/** On your own workout's card without a caption: a quiet box to add one. */
function AddCaption({
    canAddPhoto,
    onPress
}: {
    canAddPhoto: boolean
    onPress: () => void
}) {
    const colors = useColors()
    const Icon = canAddPhoto ? CameraIcon : PencilIcon
    return (
        <Pressable
            accessibilityRole="button"
            accessibilityLabel="Add a caption"
            accessibilityHint={`Optional${canAddPhoto ? ", and can have a photo" : ""}. Your competitors see it on this update.`}
            onPress={onPress}
            className="flex-row items-center gap-2.5 rounded-[12px] border border-dashed border-line bg-bg-sunken px-3.5 py-3 active:opacity-70"
        >
            <Icon color={colors.ink2} size={18} />
            <Text className="flex-1 text-[14px] font-medium text-ink-2">
                Add a caption
            </Text>
            <Text className="text-[12px] text-ink-3">Optional</Text>
        </Pressable>
    )
}

/**
 * The photo and caption on a workout's card. On your own, pressing the caption
 * edits both, and without one there's a box to add it; holding someone
 * else's reports it.
 */
export function WorkoutCaption({
    postID,
    caption: serverCaption,
    photoID: serverPhotoID,
    manual,
    username,
    mine
}: {
    postID: string
    caption: string | null
    photoID: string | null
    /** Logged by hand, so its photo is its proof and can't be changed. */
    manual: boolean
    username: string
    mine: boolean
}) {
    const api = useApi()
    const [editing, setEditing] = useState(false)
    const [caption, setCaption] = useSaved(serverCaption)
    const [photoID, setPhotoID] = useSaved(serverPhotoID)
    const canAddPhoto = mine && !manual

    return (
        <>
            {photoID && (
                <ProofPhoto
                    postID={postID}
                    photoID={photoID}
                    username={username}
                    mine={mine}
                    onEdit={canAddPhoto ? () => setEditing(true) : undefined}
                />
            )}
            {mine && !caption ? (
                <AddCaption
                    canAddPhoto={canAddPhoto}
                    onPress={() => setEditing(true)}
                />
            ) : mine ? (
                <Pressable
                    accessibilityRole="button"
                    accessibilityHint={
                        canAddPhoto
                            ? "Edits the caption and photo"
                            : "Edits the caption"
                    }
                    hitSlop={6}
                    onPress={() => setEditing(true)}
                    className="self-start active:opacity-60"
                >
                    <Text className="text-[16px] leading-[22px] text-ink">
                        {caption}
                    </Text>
                </Pressable>
            ) : (
                caption && (
                    <Text
                        onLongPress={() =>
                            void reportCaption(api, postID, username)
                        }
                        className="text-[16px] leading-[22px] text-ink"
                    >
                        {caption}
                    </Text>
                )
            )}
            {editing && (
                <CaptionSheet
                    postID={postID}
                    caption={caption}
                    photoID={photoID}
                    canAddPhoto={canAddPhoto}
                    onClose={() => setEditing(false)}
                    onCaptionSaved={setCaption}
                    onPhotoSaved={setPhotoID}
                />
            )}
        </>
    )
}
