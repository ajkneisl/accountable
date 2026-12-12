// Writing an update for the feed, from home: what to say, any photos, and
// who it's for. Your own feed reaches everyone you share a competition with; a
// competition reaches only its members. Typing @ offers whoever it reaches.

import { useEffect, useState } from "react"
import { Image, Pressable, Text, TextInput, View } from "react-native"
import {
    ApiError,
    type CompetitionSummary,
    type FeedPost,
    MAX_STATUS,
    MAX_STATUS_PHOTOS,
    type MentionableResponse,
    getStatusMentionable,
    postStatus,
    useApi
} from "@shared/index"
import { useColors } from "../../theme"
import { CameraIcon, CrossIcon } from "../../ui/icons"
import { showMenu } from "../../ui/menu"
import { Sheet, SheetField } from "../../ui/Sheet"
import { ErrorList, Spinner } from "../../ui/primitives"
import { jpegUpload, pickLibraryPhotos, pickProofPhoto } from "../common/photo"
import { CompetitionIcon } from "../competition/components/CompetitionIcon"
import {
    insertMention,
    MentionSuggestions,
    mentionAt,
    suggestionsFor
} from "./mentions"

/** The counter shows once this close to the limit. */
const COUNT_FROM = MAX_STATUS - 100

export function PostUpdateSheet({
    competitions,
    onClose,
    onPosted
}: {
    /** The competitions the user is in, any of which they can post to. */
    competitions: CompetitionSummary[]
    onClose: () => void
    /** With the card as the server stored it. */
    onPosted: (post: FeedPost) => void
}) {
    const api = useApi()
    const colors = useColors()
    const [text, setText] = useState("")
    // Null is their own feed.
    const [audience, setAudience] = useState<string | null>(null)
    // Shrunk JPEGs on the device, in the order they'll show.
    const [photos, setPhotos] = useState<string[]>([])
    const [picking, setPicking] = useState(false)
    const [busy, setBusy] = useState(false)
    const [errors, setErrors] = useState<string[]>([])
    const room = MAX_STATUS_PHOTOS - photos.length
    const [people, setPeople] = useState<MentionableResponse["people"]>([])
    const [selection, setSelection] = useState({ start: 0, end: 0 })
    // Where the cursor goes after picking someone, for the one render that
    // puts it there.
    const [placeCursor, setPlaceCursor] = useState<
        { start: number; end: number } | undefined
    >()

    // Who could be mentioned: whoever it's going to. Without them, an @ is
    // just typed as text.
    useEffect(() => {
        let live = true
        setPeople([])
        getStatusMentionable(api, audience)
            .then((res) => live && setPeople(res.people))
            .catch(() => {})
        return () => {
            live = false
        }
    }, [api, audience])

    const mention =
        selection.start === selection.end
            ? mentionAt(text, selection.start)
            : null
    const suggestions = mention
        ? suggestionsFor(people, mention.query).slice(0, 8)
        : []

    function pickMention(username: string) {
        if (!mention) return
        const next = insertMention(text, mention, username)
        const cursor = { start: next.cursor, end: next.cursor }
        setText(next.text.slice(0, MAX_STATUS))
        setSelection(cursor)
        setPlaceCursor(cursor)
    }

    async function add(pick: () => Promise<string[]>) {
        setPicking(true)
        try {
            const picked = await pick()
            setPhotos((prev) =>
                [...prev, ...picked].slice(0, MAX_STATUS_PHOTOS)
            )
        } catch (err) {
            setErrors([
                err instanceof Error
                    ? `Couldn't add that photo: ${err.message}`
                    : "Couldn't add that photo."
            ])
        } finally {
            setPicking(false)
        }
    }

    function addPhotos() {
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

    async function post() {
        if (!text.trim() && photos.length === 0) {
            setErrors(["Write something or add a photo first."])
            return
        }
        setErrors([])
        setBusy(true)
        try {
            onPosted(
                await postStatus(api, text, audience, photos.map(jpegUpload))
            )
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
            title="Post an update"
            onClose={onClose}
            action={{
                label: "Post",
                onPress: () => void post(),
                busy: busy || picking
            }}
        >
            <SheetField
                hint={
                    text.length >= COUNT_FROM
                        ? `${MAX_STATUS - text.length} characters left`
                        : people.length > 0 && suggestions.length === 0
                          ? "Type @ to mention someone who'll see it."
                          : undefined
                }
            >
                {/* The text box, with its photos and the button that adds
                    them along its bottom edge. */}
                <View className="rounded-[14px] border border-line bg-bg-card">
                    <TextInput
                        value={text}
                        onChangeText={setText}
                        selection={placeCursor}
                        onSelectionChange={(e) => {
                            setSelection(e.nativeEvent.selection)
                            setPlaceCursor(undefined)
                        }}
                        placeholder="What's up?"
                        placeholderTextColor={colors.ink3}
                        multiline
                        autoFocus
                        maxLength={MAX_STATUS}
                        textAlignVertical="top"
                        accessibilityLabel="Your update"
                        style={{ minHeight: 120, fontSize: 17 }}
                        className="px-4 pb-2 pt-3.5 text-ink"
                    />
                    {photos.length > 0 && (
                        <View className="flex-row flex-wrap gap-2 px-3 pb-2">
                            {photos.map((uri, i) => (
                                <View key={uri}>
                                    <Image
                                        source={{ uri }}
                                        accessibilityIgnoresInvertColors
                                        accessibilityLabel={`Photo ${i + 1}`}
                                        style={{
                                            width: 64,
                                            height: 64,
                                            borderRadius: 10
                                        }}
                                        className="bg-bg-sunken"
                                    />
                                    <Pressable
                                        accessibilityRole="button"
                                        accessibilityLabel={`Remove photo ${i + 1}`}
                                        hitSlop={8}
                                        onPress={() =>
                                            setPhotos((prev) =>
                                                prev.filter((p) => p !== uri)
                                            )
                                        }
                                        className="absolute right-1 top-1 h-5 w-5 items-center justify-center rounded-full bg-black/60 active:opacity-70"
                                    >
                                        <CrossIcon color="#fff" size={10} />
                                    </Pressable>
                                </View>
                            ))}
                        </View>
                    )}
                    <View className="flex-row items-center gap-3 px-3 pb-3">
                        {room > 0 && (
                            <Pressable
                                accessibilityRole="button"
                                accessibilityLabel="Add a photo"
                                accessibilityHint="Everyone who sees the update sees its photos."
                                accessibilityState={{ busy: picking }}
                                disabled={picking}
                                onPress={addPhotos}
                                className="h-9 flex-row items-center gap-2 rounded-full border border-dashed border-line px-3.5 active:opacity-70"
                            >
                                {picking ? (
                                    <Spinner size={16} />
                                ) : (
                                    <CameraIcon color={colors.ink3} size={18} />
                                )}
                                <Text className="text-[14px] text-ink-2">
                                    Add a photo
                                </Text>
                            </Pressable>
                        )}
                        {photos.length > 0 && (
                            <Text className="text-[13px] text-ink-3">
                                {photos.length} of {MAX_STATUS_PHOTOS}
                            </Text>
                        )}
                    </View>
                </View>
                <MentionSuggestions
                    people={suggestions}
                    onPick={(p) => pickMention(p.username)}
                />
            </SheetField>

            <SheetField label="Post to">
                <View className="gap-2" accessibilityRole="radiogroup">
                    <AudienceOption
                        selected={audience === null}
                        onPress={() => setAudience(null)}
                        label="Your feed"
                        hint="Everyone in your competitions"
                    />
                    {competitions.map((c) => (
                        <AudienceOption
                            key={c.id}
                            selected={audience === c.id}
                            onPress={() => setAudience(c.id)}
                            label={c.name}
                            hint="Only its members"
                            icon={
                                <CompetitionIcon
                                    id={c.id}
                                    name={c.name}
                                    icon={c.icon}
                                    pictureVersion={c.pictureVersion}
                                    size={28}
                                />
                            }
                        />
                    ))}
                </View>
            </SheetField>

            <ErrorList errors={errors} />
        </Sheet>
    )
}

function AudienceOption({
    selected,
    onPress,
    label,
    hint,
    icon
}: {
    selected: boolean
    onPress: () => void
    label: string
    hint: string
    icon?: React.ReactNode
}) {
    return (
        <Pressable
            accessibilityRole="radio"
            accessibilityState={{ selected }}
            accessibilityLabel={`${label}, ${hint}`}
            onPress={onPress}
            className={`flex-row items-center gap-3 rounded-[14px] border bg-bg-card px-4 py-3 ${
                selected ? "border-ink" : "border-line"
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
            {icon}
            <View className="flex-1">
                <Text numberOfLines={1} className="text-[16px] text-ink">
                    {label}
                </Text>
                <Text className="text-[13px] text-ink-3">{hint}</Text>
            </View>
        </Pressable>
    )
}
