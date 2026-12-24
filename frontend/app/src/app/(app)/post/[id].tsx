// An update's comments, opened from its comment button or the comments under
// it: the card, every comment on it oldest first, and a box at the bottom to
// write one, with photos if you like. Typing @ offers the people who'd see the comment to mention.
// Holding a comment offers to delete it (your own, or any on your card) or
// report it. Beside the card's heart is who likes it, and beside a comment's how
// many do; pressing either lists them. The feeds behind are
// told when comments change, so the card shows the same count there.
//
// The server only shows a card, and a comment, to the people who could see it
// on the feed or its author's profile.

import { useCallback, useEffect, useRef, useState } from "react"
import {
    Keyboard,
    KeyboardAvoidingView,
    Platform,
    Pressable,
    ScrollView,
    Text,
    TextInput,
    View
} from "react-native"
import { router, useLocalSearchParams } from "expo-router"
import { useAtomValue } from "jotai"
import { SafeAreaView, useSafeAreaInsets } from "react-native-safe-area-context"
import {
    addComment,
    errorMessage,
    type FeedComment,
    type FeedPost,
    getCommentLikers,
    getComments,
    getMentionable,
    getPostLikers,
    likeComment,
    likeFeedPost,
    MAX_COMMENT,
    MAX_COMMENT_PHOTOS,
    type MentionableResponse,
    unlikeComment,
    unlikeFeedPost,
    useApi
} from "@shared/index"
import { userAtom } from "../../../auth"
import { memberFill, onMemberFill } from "../../../features/competition/colors"
import {
    askToReportComment,
    commentsChanged,
    showCommentMenu
} from "../../../features/feed/comments"
import { jpegUpload } from "../../../features/common/photo"
import { FeedCard } from "../../../features/feed/FeedCard"
import { PhotoDrafts, usePhotoDrafts } from "../../../features/feed/photoDrafts"
import { StatusPhotos } from "../../../features/feed/StatusPhotos"
import { onStatusDeleted } from "../../../features/feed/status"
import {
    CommentText,
    insertMention,
    MentionSuggestions,
    mentionAt,
    suggestionsFor
} from "../../../features/feed/mentions"
import {
    LikedBy,
    type Liker,
    LikersSheet,
    likesLabel
} from "../../../features/feed/likers"
import { openProfile } from "../../../features/profile/open"
import { useColors, useScheme } from "../../../theme"
import { Avatar } from "../../../ui/Avatar"
import { BackBar } from "../../../ui/BackBar"
import { CameraIcon, ChevronIcon, HeartIcon, SendIcon } from "../../../ui/icons"
import { Display, ErrorList, Spinner } from "../../../ui/primitives"

const MINUTE_MS = 60_000
const HOUR_MS = 60 * MINUTE_MS
const DAY_MS = 24 * HOUR_MS

const DATE_FMT = new Intl.DateTimeFormat(undefined, {
    month: "short",
    day: "numeric"
})

/** "now", "5m", "3h", "2d", or a date past a week. */
function ago(at: number): string {
    const since = Date.now() - at
    if (since < MINUTE_MS) return "now"
    if (since < HOUR_MS) return `${Math.floor(since / MINUTE_MS)}m`
    if (since < DAY_MS) return `${Math.floor(since / HOUR_MS)}h`
    if (since < 7 * DAY_MS) return `${Math.floor(since / DAY_MS)}d`
    return DATE_FMT.format(new Date(at))
}

/**
 * Under a comment: the heart, then how many like it, which lists them. Nothing
 * shows for a server that predates comment likes.
 */
function CommentLikes({
    comment,
    onPress,
    onShowLikers
}: {
    comment: FeedComment
    onPress: () => void
    onShowLikers: () => void
}) {
    const colors = useColors()
    if (comment.likeCount === undefined) return null
    const liked = comment.likedByMe ?? false
    return (
        <View className="-mb-1 flex-row items-center">
            <Pressable
                accessibilityRole="button"
                accessibilityLabel={liked ? "Unlike comment" : "Like comment"}
                accessibilityState={{ selected: liked }}
                hitSlop={{ top: 8, bottom: 8, left: 12 }}
                onPress={onPress}
                className="flex-row items-center gap-1.5 py-1 pr-2 active:opacity-60"
            >
                <HeartIcon
                    color={liked ? colors.coral : colors.ink3}
                    size={16}
                    filled={liked}
                />
                {comment.likeCount === 0 && (
                    <Text className="text-[13px] font-medium text-ink-3">
                        Like
                    </Text>
                )}
            </Pressable>
            {comment.likeCount > 0 && (
                <Pressable
                    accessibilityRole="button"
                    accessibilityLabel={likesLabel(comment.likeCount)}
                    accessibilityHint="Shows who liked this comment"
                    hitSlop={{ top: 8, bottom: 8, right: 16 }}
                    onPress={onShowLikers}
                    className="flex-row items-center gap-1 py-1 active:opacity-60"
                >
                    <Text className="text-[13px] font-medium text-ink-2">
                        {likesLabel(comment.likeCount)}
                    </Text>
                    <ChevronIcon color={colors.ink3} size={11} />
                </Pressable>
            )}
        </View>
    )
}

/** One comment: who, how long ago, what they said, any photos, and its likes. */
function CommentRow({
    comment,
    mine,
    onMenu,
    onReport,
    onToggleLike,
    onShowLikers
}: {
    comment: FeedComment
    mine: boolean
    onMenu: () => void
    onReport: () => void
    onToggleLike: () => void
    onShowLikers: () => void
}) {
    const scheme = useScheme()
    const fill = memberFill(comment.author.color, scheme)
    return (
        <Pressable
            onLongPress={onMenu}
            accessibilityActions={[{ name: "longpress", label: "More" }]}
            onAccessibilityAction={onMenu}
            className="flex-row gap-3"
        >
            <Pressable
                accessibilityRole="button"
                accessibilityLabel={`${comment.author.username}'s profile`}
                onPress={() => openProfile(comment.author.userID)}
                hitSlop={4}
                className="active:opacity-70"
            >
                <Avatar
                    userID={comment.author.userID}
                    username={comment.author.username}
                    avatarVersion={comment.author.avatarVersion}
                    fill={fill}
                    onFill={onMemberFill(fill, scheme)}
                    size={32}
                />
            </Pressable>
            <View className="flex-1 gap-0.5">
                <Text className="text-[13px] text-ink-3">
                    <Text className="font-semibold text-ink">
                        {comment.author.username}
                    </Text>
                    {"  "}
                    {ago(comment.createdAt)}
                </Text>
                {comment.text.length > 0 && (
                    <Text className="text-[15px] leading-[21px] text-ink">
                        <CommentText comment={comment} />
                    </Text>
                )}
                {(comment.photoIDs?.length ?? 0) > 0 && (
                    <View className="pt-1">
                        <StatusPhotos
                            photoIDs={comment.photoIDs!}
                            username={comment.author.username}
                            mine={mine}
                            onReport={mine ? undefined : onReport}
                            onLongPress={onMenu}
                        />
                    </View>
                )}
                <CommentLikes
                    comment={comment}
                    onPress={onToggleLike}
                    onShowLikers={onShowLikers}
                />
            </View>
        </Pressable>
    )
}

export default function PostScreen() {
    const { id, compose } = useLocalSearchParams<{
        id: string
        compose?: string
    }>()
    const api = useApi()
    const colors = useColors()
    const insets = useSafeAreaInsets()
    const user = useAtomValue(userAtom)
    const input = useRef<TextInput>(null)
    const scroll = useRef<ScrollView>(null)

    const [post, setPost] = useState<FeedPost | null>(null)
    const [comments, setComments] = useState<FeedComment[]>([])
    // The latest of them, for a change that lands after others were made.
    const commentsRef = useRef<FeedComment[]>([])
    // The latest few people to like the card; undefined from an older server.
    const [likers, setLikers] = useState<Liker[] | undefined>()
    // Whose likes are listed: the card's, or a comment's by its ID.
    const [showingLikers, setShowingLikers] = useState<{
        commentID: string | null
    } | null>(null)
    const [error, setError] = useState<string | null>(null)
    const [draft, setDraft] = useState("")
    const [sending, setSending] = useState(false)
    const [sendError, setSendError] = useState<string | null>(null)
    const { photos, picking, room, choose, remove, clear } = usePhotoDrafts(
        MAX_COMMENT_PHOTOS,
        setSendError
    )
    const [keyboardUp, setKeyboardUp] = useState(false)
    const [people, setPeople] = useState<MentionableResponse["people"]>([])
    const [selection, setSelection] = useState({ start: 0, end: 0 })
    // Where the cursor goes after picking someone, for the one render that
    // puts it there.
    const [placeCursor, setPlaceCursor] = useState<
        { start: number; end: number } | undefined
    >()

    // With the keyboard up the input bar sits on it, so the home indicator's
    // or navigation bar's space below it goes.
    useEffect(() => {
        const ios = Platform.OS === "ios"
        const show = Keyboard.addListener(
            ios ? "keyboardWillShow" : "keyboardDidShow",
            () => setKeyboardUp(true)
        )
        const hide = Keyboard.addListener(
            ios ? "keyboardWillHide" : "keyboardDidHide",
            () => setKeyboardUp(false)
        )
        return () => {
            show.remove()
            hide.remove()
        }
    }, [])

    const load = useCallback(async () => {
        if (!id) return
        try {
            const res = await getComments(api, id)
            setPost(res.post)
            setLikers(res.likers)
            commentsRef.current = res.comments
            setComments(res.comments)
            setError(null)
            commentsChanged({ postID: id, comments: res.comments })
        } catch (err) {
            setError(errorMessage(err))
        }
    }, [api, id])

    useEffect(() => {
        void load()
    }, [load])

    // Who could be mentioned. Without them, an @ is just typed as text.
    useEffect(() => {
        if (!id) return
        let live = true
        getMentionable(api, id)
            .then((res) => live && setPeople(res.people))
            .catch(() => {})
        return () => {
            live = false
        }
    }, [api, id])

    const mention =
        selection.start === selection.end
            ? mentionAt(draft, selection.start)
            : null
    const suggestions = mention
        ? suggestionsFor(people, mention.query).slice(0, 8)
        : []

    function pickMention(username: string) {
        if (!mention) return
        const next = insertMention(draft, mention, username)
        const cursor = { start: next.cursor, end: next.cursor }
        setDraft(next.text.slice(0, MAX_COMMENT))
        setSelection(cursor)
        setPlaceCursor(cursor)
    }

    // Deleted here, there's nothing left to show.
    useEffect(
        () =>
            onStatusDeleted((postID) => {
                if (postID === id) router.back()
            }),
        [id]
    )

    // Opened from the comment button: straight to writing one.
    useEffect(() => {
        if (compose === "1" && post) input.current?.focus()
    }, [compose, post])

    function changed(change: (prev: FeedComment[]) => FeedComment[]) {
        const next = change(commentsRef.current)
        commentsRef.current = next
        setComments(next)
        if (id) commentsChanged({ postID: id, comments: next })
    }

    async function send() {
        const text = draft.trim()
        if (!id || !canSend) return
        setSending(true)
        setSendError(null)
        try {
            const comment = await addComment(
                api,
                id,
                text,
                photos.map(jpegUpload)
            )
            setDraft("")
            clear()
            changed((prev) => [...prev, comment])
            requestAnimationFrame(() =>
                scroll.current?.scrollToEnd({ animated: true })
            )
        } catch (err) {
            setSendError(errorMessage(err))
        } finally {
            setSending(false)
        }
    }

    const showingCommentID = showingLikers?.commentID ?? null
    const loadLikers = useCallback(
        () =>
            showingCommentID
                ? getCommentLikers(api, id, showingCommentID)
                : getPostLikers(api, id),
        [api, id, showingCommentID]
    )

    // Your own picture comes and goes with your like, without a reload.
    const others = likers?.filter((p) => p.userID !== user?.userID)
    const shownLikers =
        others && user && post?.likedByMe ? [user, ...others] : others

    async function toggleLike() {
        if (!post) return
        const liked = !post.likedByMe
        const before = post
        setPost({
            ...post,
            likedByMe: liked,
            likeCount: post.likeCount + (liked ? 1 : -1)
        })
        try {
            const result = await (liked ? likeFeedPost : unlikeFeedPost)(
                api,
                post.id
            )
            setPost((p) => (p ? { ...p, ...result } : p))
        } catch {
            setPost(before)
        }
    }

    function setCommentLikes(
        commentID: string,
        likes: Pick<FeedComment, "likeCount" | "likedByMe">
    ) {
        const next = commentsRef.current.map((o) =>
            o.id === commentID ? { ...o, ...likes } : o
        )
        commentsRef.current = next
        setComments(next)
    }

    // The feeds behind aren't told: they don't show comments' hearts, and this
    // screen loads them fresh each time it opens.
    async function toggleCommentLike(comment: FeedComment) {
        if (!id) return
        const liked = !comment.likedByMe
        setCommentLikes(comment.id, {
            likedByMe: liked,
            likeCount: (comment.likeCount ?? 0) + (liked ? 1 : -1)
        })
        try {
            const result = await (liked ? likeComment : unlikeComment)(
                api,
                id,
                comment.id
            )
            setCommentLikes(comment.id, result)
        } catch {
            setCommentLikes(comment.id, {
                likedByMe: comment.likedByMe,
                likeCount: comment.likeCount
            })
        }
    }

    const canSend =
        (draft.trim().length > 0 || photos.length > 0) && !sending && !picking

    return (
        <SafeAreaView edges={["top"]} className="flex-1 bg-bg">
            {/* Padding on Android too: drawn edge to edge, its window no longer
                shrinks for the keyboard, which would cover the input bar. */}
            <KeyboardAvoidingView className="flex-1" behavior="padding">
                <ScrollView
                    ref={scroll}
                    keyboardShouldPersistTaps="handled"
                    contentContainerClassName="gap-5 px-5 pb-6 pt-4"
                >
                    <BackBar />

                    {!post ? (
                        error ? (
                            <View className="gap-3 pt-6">
                                <Display size={28}>Update unavailable</Display>
                                <ErrorList errors={[error]} />
                            </View>
                        ) : (
                            <View className="items-center pt-16">
                                <Spinner size={20} />
                            </View>
                        )
                    ) : (
                        <>
                            <FeedCard
                                post={post}
                                mine={post.actor.userID === user?.userID}
                                onToggleLike={() => void toggleLike()}
                                showComments={false}
                                likedBy={
                                    shownLikers && (
                                        <LikedBy
                                            people={shownLikers}
                                            count={post.likeCount}
                                            meID={user?.userID}
                                            onPress={() =>
                                                setShowingLikers({
                                                    commentID: null
                                                })
                                            }
                                        />
                                    )
                                }
                            />

                            {comments.length === 0 ? (
                                <View className="items-center gap-1 pt-6">
                                    <Text className="text-[16px] font-semibold text-ink">
                                        No comments yet
                                    </Text>
                                    <Text className="text-[14px] text-ink-3">
                                        Say something nice.
                                    </Text>
                                </View>
                            ) : (
                                <View className="gap-5 px-1 pt-1">
                                    <View
                                        accessible
                                        accessibilityRole="header"
                                        accessibilityLabel={`Comments, ${comments.length}`}
                                        className="flex-row items-baseline gap-2"
                                    >
                                        <Text className="text-[18px] font-bold tracking-tight text-ink">
                                            Comments
                                        </Text>
                                        <Text
                                            style={{
                                                fontVariant: ["tabular-nums"]
                                            }}
                                            className="text-[15px] font-semibold text-ink-3"
                                        >
                                            {comments.length}
                                        </Text>
                                    </View>
                                    {comments.map((c) => (
                                        <CommentRow
                                            key={c.id}
                                            comment={c}
                                            mine={
                                                c.author.userID === user?.userID
                                            }
                                            onToggleLike={() =>
                                                void toggleCommentLike(c)
                                            }
                                            onShowLikers={() =>
                                                setShowingLikers({
                                                    commentID: c.id
                                                })
                                            }
                                            onReport={() =>
                                                void askToReportComment(
                                                    api,
                                                    post.id,
                                                    c
                                                )
                                            }
                                            onMenu={() =>
                                                showCommentMenu(
                                                    api,
                                                    post.id,
                                                    c,
                                                    user?.userID,
                                                    () =>
                                                        changed((prev) =>
                                                            prev.filter(
                                                                (o) =>
                                                                    o.id !==
                                                                    c.id
                                                            )
                                                        ),
                                                    () =>
                                                        setShowingLikers({
                                                            commentID: c.id
                                                        })
                                                )
                                            }
                                        />
                                    ))}
                                </View>
                            )}
                        </>
                    )}
                </ScrollView>

                {post && (
                    <View
                        style={{
                            paddingBottom: keyboardUp
                                ? 10
                                : Math.max(insets.bottom, 10)
                        }}
                        className="gap-2 border-t border-line-2 bg-bg px-4 pt-2.5"
                    >
                        {sendError !== null && (
                            <ErrorList errors={[sendError]} />
                        )}
                        <MentionSuggestions
                            people={suggestions}
                            onPick={(p) => pickMention(p.username)}
                        />
                        <PhotoDrafts
                            photos={photos}
                            onRemove={remove}
                            disabled={sending}
                        />
                        <View className="flex-row items-end gap-2.5">
                            <Pressable
                                accessibilityRole="button"
                                accessibilityLabel="Add a photo"
                                accessibilityState={{
                                    busy: picking,
                                    disabled: room <= 0 || sending
                                }}
                                disabled={picking || sending || room <= 0}
                                onPress={choose}
                                hitSlop={6}
                                className={`h-10 w-8 items-center justify-center active:opacity-60 ${
                                    room <= 0 ? "opacity-30" : ""
                                }`}
                            >
                                {picking ? (
                                    <Spinner size={16} />
                                ) : (
                                    <CameraIcon color={colors.ink3} size={24} />
                                )}
                            </Pressable>
                            <TextInput
                                ref={input}
                                value={draft}
                                onChangeText={setDraft}
                                selection={placeCursor}
                                onSelectionChange={(e) => {
                                    setSelection(e.nativeEvent.selection)
                                    setPlaceCursor(undefined)
                                }}
                                placeholder="Add a comment"
                                placeholderTextColor={colors.ink3}
                                multiline
                                maxLength={MAX_COMMENT}
                                accessibilityLabel="Comment"
                                style={{ maxHeight: 120 }}
                                className="flex-1 rounded-[20px] bg-bg-sunken px-4 pb-2.5 pt-2.5 text-[16px] text-ink"
                            />
                            <Pressable
                                accessibilityRole="button"
                                accessibilityLabel="Send comment"
                                accessibilityState={{ disabled: !canSend }}
                                disabled={!canSend}
                                onPress={() => void send()}
                                hitSlop={6}
                                className={`h-10 w-10 items-center justify-center rounded-full bg-ink ${
                                    canSend ? "" : "opacity-30"
                                }`}
                            >
                                {sending ? (
                                    <Spinner size={16} />
                                ) : (
                                    <SendIcon color={colors.bg} size={20} />
                                )}
                            </Pressable>
                        </View>
                    </View>
                )}
            </KeyboardAvoidingView>

            {showingLikers && (
                <LikersSheet
                    load={loadLikers}
                    meID={user?.userID}
                    onClose={() => setShowingLikers(null)}
                />
            )}
        </SafeAreaView>
    )
}
