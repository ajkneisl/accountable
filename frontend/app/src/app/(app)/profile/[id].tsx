// Someone's profile, opened by pressing them on a feed card, a standings or
// leaderboard row, a goal board or a competition's member list: their picture
// large, their name, when they joined, and their bio, then their recent
// activity: the home feed with only their updates, plus what their personal
// goals earned unless they've hidden those. On your own you can change your
// picture, edit your bio and choose whether others see your personal goals; on
// anyone else's you can report them.
//
// The server only shows a profile to its owner and the people who share a
// competition with them, which is everyone these are opened from.

import { useCallback, useEffect, useState } from "react"
import { Pressable, Switch, Text, View } from "react-native"
import { useLocalSearchParams } from "expo-router"
import { useAtom } from "jotai"
import {
    ApiError,
    getProfile,
    type Profile,
    updateProfileGoals,
    useApi
} from "@shared/index"
import { userAtom } from "../../../auth"
import { useAvatarActions } from "../../../features/account/avatar"
import { memberFill, onMemberFill } from "../../../features/competition/colors"
import { FeedCard } from "../../../features/feed/FeedCard"
import { useFeed } from "../../../features/feed/useFeed"
import { showReportMenu } from "../../../features/moderation/report"
import { BioSheet } from "../../../features/profile/BioSheet"
import { useColors, useScheme } from "../../../theme"
import { Avatar } from "../../../ui/Avatar"
import { BackBar } from "../../../ui/BackBar"
import { EmptyState } from "../../../ui/EmptyState"
import { CameraIcon, PencilIcon } from "../../../ui/icons"
import { Screen } from "../../../ui/Screen"
import {
    Button,
    Card,
    Display,
    ErrorList,
    Eyebrow,
    Spinner
} from "../../../ui/primitives"

/** Diameter of the picture, in points. */
const PICTURE = 168

const JOINED_FMT = new Intl.DateTimeFormat(undefined, {
    year: "numeric",
    month: "long",
    day: "numeric"
})

function messageFor(err: unknown): string {
    if (err instanceof ApiError) return err.messages.join(", ")
    if (err instanceof Error) return err.message
    return "Something went wrong"
}

export default function ProfileScreen() {
    const { id } = useLocalSearchParams<{ id: string }>()
    const api = useApi()
    const scheme = useScheme()
    const colors = useColors()
    const [user, setUser] = useAtom(userAtom)
    const avatar = useAvatarActions()
    const feed = useFeed(id)

    const [profile, setProfile] = useState<Profile | null>(null)
    const [error, setError] = useState<string | null>(null)
    const [loading, setLoading] = useState(true)
    const [editing, setEditing] = useState(false)
    const [goalsError, setGoalsError] = useState<string | null>(null)

    const isMe = id === user?.userID

    const load = useCallback(async () => {
        if (!id) return
        setLoading(true)
        try {
            setProfile(await getProfile(api, id))
            setError(null)
        } catch (err) {
            setError(messageFor(err))
        } finally {
            setLoading(false)
        }
    }, [api, id])

    const reloadFeed = feed.reload
    useEffect(() => {
        void load()
        void reloadFeed()
    }, [load, reloadFeed])

    // Your own picture can change from here, so it's read from your account,
    // which the picture menu keeps up to date.
    const avatarVersion = isMe ? user?.avatarVersion : profile?.avatarVersion
    const fill = profile ? memberFill(profile.color, scheme) : colors.line
    const bio = profile?.bio ?? null

    function saved(next: string | null) {
        setProfile((p) => (p ? { ...p, bio: next } : p))
        if (user) setUser({ ...user, bio: next })
    }

    // Undefined from a server too old to have the setting.
    const showsGoals = profile?.showsGoals
    const posts = feed.posts ?? []

    async function toggleGoals(on: boolean) {
        setGoalsError(null)
        // Applies right away; the server's answer only matters if it refuses.
        setProfile((p) => (p ? { ...p, showsGoals: on } : p))
        try {
            await updateProfileGoals(api, on)
            if (user) setUser({ ...user, profileGoals: on })
        } catch (err) {
            setProfile((p) => (p ? { ...p, showsGoals: !on } : p))
            setGoalsError(messageFor(err))
        }
    }

    return (
        <Screen
            refreshing={loading}
            onRefresh={() => {
                void load()
                void feed.reload()
            }}
            // More loads as the end comes up, as on Home.
            onEndReached={
                feed.hasMore && !feed.loadingMore
                    ? () => void feed.loadMore()
                    : undefined
            }
        >
            <BackBar />

            {!profile ? (
                error ? (
                    <View className="gap-3 pt-6">
                        <Display size={28}>Profile unavailable</Display>
                        <ErrorList errors={[error]} />
                    </View>
                ) : (
                    <View className="items-center pt-16">
                        <Spinner size={20} />
                    </View>
                )
            ) : (
                <>
                    <View className="items-center gap-4 pt-2">
                        <Pressable
                            disabled={!isMe}
                            onPress={avatar.open}
                            accessibilityRole={isMe ? "button" : "image"}
                            accessibilityLabel={
                                isMe
                                    ? avatarVersion != null
                                        ? "Change profile picture"
                                        : "Add profile picture"
                                    : `${profile.username}'s profile picture`
                            }
                            className="active:opacity-80"
                        >
                            <Avatar
                                userID={profile.userID}
                                username={profile.username}
                                avatarVersion={avatarVersion}
                                fill={fill}
                                onFill={onMemberFill(fill, scheme)}
                                size={PICTURE}
                                ring={4}
                            />
                            {isMe && (
                                // Ringed in the screen's color, as on Settings.
                                <View
                                    pointerEvents="none"
                                    style={{
                                        position: "absolute",
                                        right: 6,
                                        bottom: 6
                                    }}
                                    className="h-10 w-10 items-center justify-center rounded-full border-[3px] border-bg bg-ink"
                                >
                                    <CameraIcon color={colors.bg} size={19} />
                                </View>
                            )}
                        </Pressable>

                        <View className="items-center gap-1.5">
                            <Display className="text-center">
                                {profile.username}
                            </Display>
                            <Text className="text-[15px] text-ink-3">
                                Joined{" "}
                                {JOINED_FMT.format(new Date(profile.createdAt))}
                            </Text>
                        </View>
                    </View>

                    <Card className="gap-2.5 p-5">
                        <View className="flex-row items-center justify-between">
                            <Eyebrow>Bio</Eyebrow>
                            {isMe && (
                                <Pressable
                                    accessibilityRole="button"
                                    accessibilityLabel={
                                        bio ? "Edit bio" : "Add a bio"
                                    }
                                    hitSlop={10}
                                    onPress={() => setEditing(true)}
                                    className="flex-row items-center gap-1.5 active:opacity-60"
                                >
                                    <PencilIcon color={colors.ink2} size={15} />
                                    <Text className="text-[14px] font-semibold text-ink-2">
                                        {bio ? "Edit" : "Add"}
                                    </Text>
                                </Pressable>
                            )}
                        </View>
                        {bio ? (
                            <Text className="text-[16px] leading-[23px] text-ink">
                                {bio}
                            </Text>
                        ) : isMe ? (
                            <Pressable
                                accessibilityRole="button"
                                onPress={() => setEditing(true)}
                                className="active:opacity-60"
                            >
                                <Text className="text-[16px] leading-[23px] text-ink-3">
                                    Tell the people you compete with a little
                                    about yourself.
                                </Text>
                            </Pressable>
                        ) : (
                            <Text className="text-[16px] leading-[23px] text-ink-3">
                                {profile.username} hasn't written a bio yet.
                            </Text>
                        )}
                    </Card>

                    <Display size={22} className="mt-2">
                        Recent activity
                    </Display>

                    {isMe && showsGoals !== undefined && (
                        <Card className="gap-1 px-5 py-3.5">
                            <View className="flex-row items-center gap-4">
                                <Text className="flex-1 text-[15px] text-ink">
                                    Show my personal goals
                                </Text>
                                <Switch
                                    accessibilityLabel="Show my personal goals on my profile"
                                    value={showsGoals}
                                    onValueChange={(on) => void toggleGoals(on)}
                                    trackColor={{ true: colors.lime }}
                                />
                            </View>
                            <Text className="text-[13px] leading-[18px] text-ink-3">
                                {showsGoals
                                    ? "People in your competitions also see updates from your personal goals here."
                                    : "People in your competitions only see the updates your competitions share."}
                            </Text>
                            {goalsError !== null && (
                                <View className="pt-2">
                                    <ErrorList errors={[goalsError]} />
                                </View>
                            )}
                        </Card>
                    )}

                    {feed.error && posts.length === 0 ? (
                        <Card className="gap-3 p-5">
                            <Text className="text-[13px] text-ink-3">
                                Couldn't load their activity.
                            </Text>
                            <Button
                                label="Try again"
                                variant="line"
                                size="sm"
                                className="self-start"
                                onPress={() => void feed.reload()}
                            />
                        </Card>
                    ) : feed.posts === null ? (
                        <View className="items-center py-4">
                            <Spinner size={20} />
                        </View>
                    ) : posts.length === 0 ? (
                        <EmptyState framed title="No updates yet" />
                    ) : (
                        posts.map((post) => (
                            <FeedCard
                                key={post.id}
                                post={post}
                                mine={isMe}
                                linksProfile={false}
                                onToggleLike={() => void feed.toggleLike(post)}
                            />
                        ))
                    )}

                    {feed.loadingMore && (
                        <View className="items-center py-2">
                            <Spinner size={20} />
                        </View>
                    )}

                    {!isMe && (
                        // Centred and on its own, as Leave competition is.
                        <Pressable
                            accessibilityRole="button"
                            onPress={() =>
                                showReportMenu(api, {
                                    userID: profile.userID,
                                    username: profile.username,
                                    avatarVersion: profile.avatarVersion,
                                    bio
                                })
                            }
                            className="items-center py-3 active:opacity-60"
                        >
                            <Text className="text-[15px] font-medium text-coral-ink">
                                Report {profile.username}
                            </Text>
                        </Pressable>
                    )}
                </>
            )}

            {editing && (
                <BioSheet
                    initial={bio ?? ""}
                    onClose={() => setEditing(false)}
                    onSaved={saved}
                />
            )}
            {isMe && avatar.element}
        </Screen>
    )
}
