// Home — today's goals up top, then the feed: what you and the people in your
// competitions got done, and what they had to say. Goal and competition data comes from the providers above
// the tabs; the feed loads its own, and follows them so a sync shows up here too.

import { useEffect, useRef, useState } from "react"
import { Pressable, Text, View } from "react-native"
import { router } from "expo-router"
import { useAtomValue } from "jotai"
import { userAtom } from "../../../auth"
import { useAppData } from "../../../features/common/AppData"
import { SyncAllButton } from "../../../features/dashboard/components/SyncAllButton"
import { TodayCard } from "../../../features/dashboard/components/TodayCard"
import { FeedCard } from "../../../features/feed/FeedCard"
import { FeedIntroCard } from "../../../features/feed/FeedIntroCard"
import { PostUpdateSheet } from "../../../features/feed/PostUpdateSheet"
import { memberFill, onMemberFill } from "../../../features/competition/colors"
import { Avatar } from "../../../ui/Avatar"
import { useFeed } from "../../../features/feed/useFeed"
import { useHabits } from "../../../features/habits/HabitsData"
import { MissingConnectionsCard } from "../../../features/integration/MissingConnections"
import {
    GetStartedCard,
    TOUR,
    WalkthroughAutoStart
} from "../../../features/tour/Walkthrough"
import { EmptyState } from "../../../ui/EmptyState"
import { LoadError } from "../../../ui/LoadError"
import { CircleButton } from "../../../ui/CircleButton"
import { SymbolIcon } from "../../../ui/SymbolIcon"
import { Screen } from "../../../ui/Screen"
import { AccountButton } from "../../../features/account/AccountButton"
import { SpotlightTarget } from "../../../ui/Spotlight"
import {
    Button,
    Card,
    Display,
    Eyebrow,
    PageTitle,
    Spinner
} from "../../../ui/primitives"
import { useColors, useScheme } from "../../../theme"

/**
 * Sync beside the gear, so every source can be pulled in from home. Logging a
 * workout joins them only when there's no compose card on the feed to hold it.
 */
function HomeActions({ logWorkout }: { logWorkout: boolean }) {
    const colors = useColors()
    const { openLogWorkout } = useAppData()
    return (
        <View className="flex-row gap-2.5">
            {logWorkout && (
                <SpotlightTarget id={TOUR.workout}>
                    <CircleButton
                        label="Log a workout"
                        onPress={openLogWorkout}
                    >
                        {(glass) => (
                            // A runner, not a plus: plus means "new item" elsewhere.
                            <SymbolIcon
                                name="figure.run"
                                size={18}
                                frame={22}
                                color={glass ? colors.ink : colors.ink2}
                            />
                        )}
                    </CircleButton>
                </SpotlightTarget>
            )}
            <SpotlightTarget id={TOUR.sync}>
                <SyncAllButton />
            </SpotlightTarget>
            <SpotlightTarget id={TOUR.settings}>
                <AccountButton />
            </SpotlightTarget>
        </View>
    )
}

/** For someone with goals but nobody to share them with yet. */
function InviteCard() {
    return (
        <Card className="gap-3 p-5">
            <Eyebrow>Better with friends</Eyebrow>
            <Text className="text-[15px] leading-[21px] text-ink">
                Your updates show up here. Start a competition and you'll see
                each other's, and be able to cheer them on.
            </Text>
            <Button
                label="Start a competition"
                size="sm"
                className="self-start"
                onPress={() => router.push("/competitions")}
            />
        </Card>
    )
}

/**
 * A prompt at the top of the feed that opens the sheet to write an update,
 * with logging a workout beside it for anyone with a goal on them.
 */
function ComposeCard({
    onPress,
    logWorkout
}: {
    onPress: () => void
    logWorkout: boolean
}) {
    const user = useAtomValue(userAtom)
    const scheme = useScheme()
    const colors = useColors()
    const { openLogWorkout } = useAppData()
    if (!user) return null
    const fill = memberFill(user.color, scheme)
    return (
        <Card className="flex-row items-center gap-2 py-3 pl-4 pr-3">
            <Pressable
                accessibilityRole="button"
                accessibilityLabel="Post an update"
                onPress={onPress}
                className="flex-1 flex-row items-center gap-3 py-1 active:opacity-60"
            >
                <Avatar
                    userID={user.userID}
                    username={user.username}
                    avatarVersion={user.avatarVersion}
                    fill={fill}
                    onFill={onMemberFill(fill, scheme)}
                    size={36}
                />
                <Text
                    numberOfLines={1}
                    className="flex-1 text-[15px] text-ink-3"
                >
                    Share an update…
                </Text>
            </Pressable>
            {logWorkout && (
                <SpotlightTarget id={TOUR.workout}>
                    <Pressable
                        accessibilityRole="button"
                        accessibilityLabel="Log a workout"
                        onPress={openLogWorkout}
                        hitSlop={6}
                        className="h-9 flex-row items-center gap-1.5 rounded-full bg-bg-sunken pl-2.5 pr-3.5 active:opacity-60"
                    >
                        {/* A runner, not a plus: plus means "new item" elsewhere. */}
                        <SymbolIcon
                            name="figure.run"
                            size={15}
                            frame={18}
                            color={colors.ink2}
                        />
                        <Text className="text-[14px] font-semibold text-ink-2">
                            Workout
                        </Text>
                    </Pressable>
                </SpotlightTarget>
            )}
        </Card>
    )
}

export default function Home() {
    const user = useAtomValue(userAtom)
    const { data, loading, error, reload } = useAppData()
    const habits = useHabits()
    const feed = useFeed()
    const [composing, setComposing] = useState(false)

    // A sync publishes new cards, and it always ends by reloading the app data.
    const reloadFeed = feed.reload
    useEffect(() => {
        void reloadFeed()
    }, [data, reloadFeed])

    // The payload starts out empty, so only call it empty once it has loaded;
    // a later pull-to-refresh keeps what's already known.
    const loadedOnce = useRef(false)
    if (!loading) loadedOnce.current = true
    const allGoals = [...data.goals, ...data.competitionGoals]
    const fresh =
        loadedOnce.current &&
        allGoals.length === 0 &&
        habits.data !== null &&
        habits.data.habits.length === 0

    function refresh() {
        reload()
        habits.reload()
    }

    const competing = data.competitions.length > 0
    const tracksWorkouts = allGoals.some(
        (g) => g.integration === "apple_fitness"
    )

    if (error) {
        return (
            <Screen
                refreshing={loading}
                onRefresh={refresh}
                topRight={<HomeActions logWorkout={tracksWorkouts} />}
            >
                <LoadError message={error} onRetry={refresh} busy={loading} />
            </Screen>
        )
    }

    const posts = feed.posts ?? []

    return (
        <Screen
            refreshing={loading}
            onRefresh={refresh}
            topRight={<HomeActions logWorkout={tracksWorkouts && !competing} />}
            // More of the feed loads as the end comes up, without being asked.
            onEndReached={
                feed.hasMore && !feed.loadingMore
                    ? () => void feed.loadMore()
                    : undefined
            }
        >
            <PageTitle>Beacc</PageTitle>
            <WalkthroughAutoStart fresh={fresh} />
            <MissingConnectionsCard goals={allGoals} />

            {fresh ? (
                <GetStartedCard />
            ) : (
                // Competition goals count as your own, as on the Goals tab.
                <TodayCard
                    goals={allGoals}
                    habits={habits.data?.habits ?? []}
                    streak={data.streak}
                    competitions={data.competitions}
                    meID={user?.userID}
                />
            )}

            {loadedOnce.current && !fresh && !competing && <InviteCard />}

            {(posts.length > 0 || feed.error || competing) && (
                <Display size={22}>Recent activity</Display>
            )}

            {competing && (
                <ComposeCard
                    onPress={() => setComposing(true)}
                    logWorkout={tracksWorkouts}
                />
            )}

            {feed.error && posts.length === 0 && (
                <Card className="gap-3 p-5">
                    <Text className="text-[13px] text-ink-3">
                        Couldn't load your feed.
                    </Text>
                    <Button
                        label="Try again"
                        variant="line"
                        size="sm"
                        className="self-start"
                        onPress={() => void feed.reload()}
                    />
                </Card>
            )}

            {feed.posts !== null &&
                !feed.error &&
                posts.length === 0 &&
                competing && (
                    <FeedIntroCard
                        fallback={<EmptyState framed title="No updates yet" />}
                    />
                )}

            {posts.map((post) => (
                <FeedCard
                    key={post.id}
                    post={post}
                    mine={post.actor.userID === user?.userID}
                    onToggleLike={() => void feed.toggleLike(post)}
                />
            ))}

            {feed.loadingMore && (
                <View className="items-center py-2">
                    <Spinner size={20} />
                </View>
            )}

            {composing && (
                <PostUpdateSheet
                    competitions={data.competitions}
                    onClose={() => setComposing(false)}
                    onPosted={feed.prepend}
                />
            )}
        </Screen>
    )
}
