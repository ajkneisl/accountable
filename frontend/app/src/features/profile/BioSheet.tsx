// Editing your bio, from your own profile. Everyone you share a competition
// with sees it there, so it's kept short; saving it blank removes it.

import { useState } from "react"
import { Text } from "react-native"
import { ApiError, MAX_BIO, updateBio, useApi } from "@shared/index"
import { Sheet, SheetField } from "../../ui/Sheet"
import { ErrorList, Input } from "../../ui/primitives"

export function BioSheet({
    initial,
    onClose,
    onSaved
}: {
    /** The bio as it is now; empty if there isn't one. */
    initial: string
    onClose: () => void
    /** With the bio as the server stored it, or null if it was cleared. */
    onSaved: (bio: string | null) => void
}) {
    const api = useApi()
    const [draft, setDraft] = useState(initial)
    const [busy, setBusy] = useState(false)
    const [errors, setErrors] = useState<string[]>([])
    const left = MAX_BIO - draft.length

    async function save() {
        setErrors([])
        setBusy(true)
        try {
            onSaved(await updateBio(api, draft))
            onClose()
        } catch (err) {
            if (err instanceof ApiError) setErrors(err.messages)
            else if (err instanceof Error) setErrors([err.message])
            else setErrors(["Something went wrong"])
        } finally {
            setBusy(false)
        }
    }

    return (
        <Sheet
            title={initial ? "Edit bio" : "Add a bio"}
            description="Shown on your profile to everyone you share a competition with."
            onClose={onClose}
            action={{
                label: busy ? "Saving…" : "Save",
                onPress: save,
                busy
            }}
        >
            <SheetField label="Bio">
                <Input
                    multiline
                    autoFocus
                    value={draft}
                    onChangeText={setDraft}
                    maxLength={MAX_BIO}
                    placeholder="A line or two about you and what you're working on"
                    textAlignVertical="top"
                    style={{ height: 128, paddingTop: 14, paddingBottom: 14 }}
                />
                <Text
                    className={`self-end text-[13px] ${left <= 20 ? "text-coral-ink" : "text-ink-3"}`}
                >
                    {left}
                </Text>
            </SheetField>

            {errors.length > 0 && <ErrorList errors={errors} />}
        </Sheet>
    )
}
