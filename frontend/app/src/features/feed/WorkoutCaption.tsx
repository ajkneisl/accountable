// A workout's optional caption: the box it's written in, how it shows on the
// card, and changing it there on your own, whether you logged the workout or
// Apple Health or Health Connect recorded it.

import { useState } from "react"
import { Pressable, Text } from "react-native"
import {
    ApiError,
    MAX_CAPTION,
    setFeedPostCaption,
    useApi
} from "@shared/index"
import { Sheet, SheetField } from "../../ui/Sheet"
import { ErrorList, Input } from "../../ui/primitives"
import { reportCaption } from "./comments"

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

/** Writing or changing the caption on your own workout; saving it blank removes it. */
function CaptionSheet({
    postID,
    initial,
    onClose,
    onSaved
}: {
    postID: string
    initial: string
    onClose: () => void
    /** With the caption as the server stored it, or null if it was cleared. */
    onSaved: (caption: string | null) => void
}) {
    const api = useApi()
    const [draft, setDraft] = useState(initial)
    const [busy, setBusy] = useState(false)
    const [errors, setErrors] = useState<string[]>([])

    async function save() {
        setErrors([])
        setBusy(true)
        try {
            onSaved(await setFeedPostCaption(api, postID, draft))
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
            title={initial ? "Edit caption" : "Add a caption"}
            onClose={onClose}
            action={{ label: "Save", onPress: () => void save(), busy }}
        >
            <SheetField hint={`${MAX_CAPTION - draft.length} characters left`}>
                <CaptionInput autoFocus value={draft} onChangeText={setDraft} />
            </SheetField>
            <ErrorList errors={errors} />
        </Sheet>
    )
}

/**
 * The caption on a workout's card. On your own, pressing it edits it, and
 * without one there's a quiet prompt to write it; holding someone else's
 * reports it. Until the feed reloads, your card shows what was just saved.
 */
export function WorkoutCaption({
    postID,
    caption: fromServer,
    username,
    mine
}: {
    postID: string
    caption: string | null
    username: string
    mine: boolean
}) {
    const api = useApi()
    const [editing, setEditing] = useState(false)
    // Only while the server's still says what it did when this was set.
    const [changed, setChanged] = useState<{
        over: string | null
        caption: string | null
    } | null>(null)
    const caption =
        changed && changed.over === fromServer ? changed.caption : fromServer

    if (!mine) {
        if (!caption) return null
        return (
            <Text
                onLongPress={() => void reportCaption(api, postID, username)}
                className="text-[16px] leading-[22px] text-ink"
            >
                {caption}
            </Text>
        )
    }

    return (
        <>
            <Pressable
                accessibilityRole="button"
                accessibilityLabel={caption ?? "Add a caption"}
                accessibilityHint={
                    caption
                        ? "Edits the caption"
                        : "Optional. Your competitors see it on this update."
                }
                hitSlop={6}
                onPress={() => setEditing(true)}
                className="self-start active:opacity-60"
            >
                <Text
                    className={
                        caption
                            ? "text-[16px] leading-[22px] text-ink"
                            : "text-[14px] font-medium text-ink-3"
                    }
                >
                    {caption ?? "Add a caption"}
                </Text>
            </Pressable>
            {editing && (
                <CaptionSheet
                    postID={postID}
                    initial={caption ?? ""}
                    onClose={() => setEditing(false)}
                    onSaved={(saved) =>
                        setChanged({ over: fromServer, caption: saved })
                    }
                />
            )}
        </>
    )
}
