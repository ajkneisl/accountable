// One update in the feed: who, when, what they did (with a workout's proof
// and caption)
// or what they wrote, where it leaves their goals, a heart, and its latest
// comments. Cards say "Today" or a date rather than a time, since some sources
// only sync a few times a day.

import { Pressable, Text, View } from "react-native"
import { router } from "expo-router"
import {
    type FeedDetail,
    type FeedGoalChip,
    type FeedPost,
    useApi
} from "@shared/index"
import { useColors, useScheme } from "../../theme"
import { Avatar } from "../../ui/Avatar"
import { ChevronIcon, CommentIcon, HeartIcon } from "../../ui/icons"
import { Card, IntegrationIcon, Mono } from "../../ui/primitives"
import { memberFill, onMemberFill } from "../competition/colors"
import { CompetitionIcon } from "../competition/components/CompetitionIcon"
import { showMenu } from "../../ui/menu"
import { reportActions, showReportMenu } from "../moderation/report"
import { openProfile } from "../profile/open"
import {
    type DistanceUnit,
    deviceDistanceUnit,
    formatAmount,
    formatDistance,
    isLimit,
    unitLabel
} from "../dashboard/types"
import { workoutLabel } from "../integration/components/WorkoutCard"
import { openComments, photosLabel, reportCaption } from "./comments"
import { CommentText, MentionText } from "./mentions"
import { reportUpdate, showOthersStatusMenu, showStatusMenu } from "./status"
import { StatusPhotos } from "./StatusPhotos"
import { WorkoutCaption } from "./WorkoutCaption"
import {
    AddProofPhoto,
    ProofFacts,
    ProofPhoto,
    useCardPhoto
} from "./WorkoutProof"

const DATE_FMT = new Intl.DateTimeFormat(undefined, {
    month: "short",
    day: "numeric"
})

function localDate(date: Date): string {
    const month = String(date.getMonth() + 1).padStart(2, "0")
    const day = String(date.getDate()).padStart(2, "0")
    return `${date.getFullYear()}-${month}-${day}`
}

/** "Today", "Yesterday", or a short date, for a `YYYY-MM-DD` day. */
function dayLabel(day: string): string {
    const now = new Date()
    if (day === localDate(now)) return "Today"
    const yesterday = new Date(now)
    yesterday.setDate(now.getDate() - 1)
    if (day === localDate(yesterday)) return "Yesterday"
    const [y, m, d] = day.split("-").map(Number)
    return DATE_FMT.format(new Date(y, m - 1, d))
}

function plural(count: number, noun: string): string {
    return `${count.toLocaleString()} ${noun}${count === 1 ? "" : "s"}`
}

function duration(minutes: number): string {
    const hours = Math.floor(minutes / 60)
    return hours > 0 ? `${hours}h ${minutes % 60}m` : `${minutes}m`
}

/**
 * The card's headline and the lines under it. A distance is given in
 * [distanceUnit]: the one its goal was set in, where the card has one.
 */
function describe(
    detail: FeedDetail,
    distanceUnit: DistanceUnit
): { title: string; lines: string[] } {
    switch (detail.type) {
        case "github": {
            const lines = detail.repos.map((r) => `${r.commits} in ${r.repo}`)
            const privateCommits = detail.privateCommits ?? 0
            // Private work comes as a bare count, so it's never named.
            if (privateCommits > 0)
                lines.push(`${privateCommits} in private repos`)
            // With nothing named, "and 5 more" would be saying nothing.
            if (detail.repos.length > 0 && detail.otherCommits > 0)
                lines.push(`and ${detail.otherCommits} more`)
            return { title: plural(detail.commits, "commit"), lines }
        }
        case "leetcode": {
            const lines = detail.solves.map(
                (s) => `${s.title} (${s.difficulty})`
            )
            if (detail.solves.length > 0 && detail.otherSolved > 0)
                lines.push(`and ${detail.otherSolved} more`)
            return {
                title: `${plural(detail.solved, "problem")} solved`,
                lines
            }
        }
        case "apple_fitness": {
            const stats = [
                detail.durationMin !== null && `${detail.durationMin} min`,
                // Calories are optional when logging by hand.
                detail.calories !== null &&
                    detail.calories > 0 &&
                    `${detail.calories.toLocaleString()} cal`
            ].filter((s): s is string => Boolean(s))
            return {
                title: detail.workoutType
                    ? workoutLabel(detail.workoutType)
                    : "Worked out",
                lines: [
                    ...(stats.length > 0 ? [stats.join(", ")] : []),
                    ...(detail.manual ? ["Logged manually"] : [])
                ]
            }
        }
        case "chess_com": {
            // Only the outcomes that happened: "3 won, 1 lost".
            const outcomes = [
                detail.wins > 0 && `${detail.wins} won`,
                detail.draws > 0 && `${detail.draws} drawn`,
                detail.losses > 0 && `${detail.losses} lost`
            ].filter((s): s is string => Boolean(s))
            return {
                title: `${plural(detail.games, "game")} of chess`,
                lines: outcomes.length > 0 ? [outcomes.join(", ")] : []
            }
        }
        case "apple_steps":
            return { title: plural(detail.steps, "step"), lines: [] }
        case "apple_distance":
            return {
                title: formatDistance(detail.meters, distanceUnit),
                lines: []
            }
        case "apple_sleep":
            return { title: `${duration(detail.minutes)} of sleep`, lines: [] }
        case "screen_time":
            return {
                title: `${duration(detail.minutes)} of screen time`,
                lines: []
            }
        case "status":
            // Drawn as its own text rather than as a headline.
            return { title: "", lines: [] }
        default:
            // A source newer than this build. The server only sends the ones
            // this build lists, so this is just a floor under that.
            return { title: "Activity", lines: [] }
    }
}

/** "this week", "today" or "that day": the window a goal's progress covers. */
function windowLabel(post: FeedPost, chip: FeedGoalChip): string {
    if (chip.period === "WEEKLY") return "this week"
    return dayLabel(post.day) === "Today" ? "today" : "that day"
}

/** A limit that's still running has no result to show yet. */
function hasResult(post: FeedPost, chip: FeedGoalChip): boolean {
    return chip.met || !isLimit(post.integration, chip.metric)
}

/** Competition goals first, in an order that doesn't change between loads. */
function sortGoals(goals: FeedGoalChip[]): FeedGoalChip[] {
    const key = (g: FeedGoalChip) =>
        `${g.competitionName === null ? 1 : 0}:${g.competitionName}:${g.metric}:${g.period}`
    return [...goals].sort((a, b) => key(a).localeCompare(key(b)))
}

/** "2/5", shown in the card's corner. */
function fraction(post: FeedPost, chip: FeedGoalChip): string {
    const amount = (n: number) => formatAmount(post.integration, chip.metric, n)
    return `${amount(chip.value)}/${amount(chip.target)}`
}

/** "2 of 5 commits this week": the same progress, in words. */
function progressLabel(post: FeedPost, chip: FeedGoalChip): string {
    const amount = (n: number) => formatAmount(post.integration, chip.metric, n)
    const unit = unitLabel(post.integration, chip.metric)
    return `${amount(chip.value)} of ${amount(chip.target)} ${unit} ${windowLabel(post, chip)}`
}

export function FeedCard({
    post,
    mine,
    onToggleLike,
    linksProfile = true,
    onComment = () => openComments(post.id, true),
    showComments = true
}: {
    post: FeedPost
    mine: boolean
    onToggleLike: () => void
    /** Whether pressing who it's from opens their profile; off on that profile. */
    linksProfile?: boolean
    /** What the comment button does; by default, opens its comments to write one. */
    onComment?: () => void
    /** Whether its latest comments show under it; off where they're listed in full. */
    showComments?: boolean
}) {
    const api = useApi()
    const colors = useColors()
    const scheme = useScheme()
    const fill = memberFill(post.actor.color, scheme)
    // A distance reads in the unit its goal was set in — the goal's metric.
    const goalUnit = post.goals
        .map((g) => g.metric)
        .find((m): m is DistanceUnit => m === "km" || m === "mi")
    const distanceUnit = goalUnit ?? deviceDistanceUnit()
    const { title, lines } = describe(post.detail, distanceUnit)
    const status = post.detail.type === "status" ? post.detail : null
    const workout = post.detail.type === "apple_fitness" ? post.detail : null
    // On your own recorded workout, the photo's optional and yours to change.
    const editable = mine && workout != null && !workout.manual
    const photo = useCardPhoto(post.id, workout?.photoID ?? null)
    const photoID = editable ? photo.photoID : (workout?.photoID ?? null)
    const comments = post.comments ?? []
    const commentCount = post.commentCount ?? comments.length
    const goals = sortGoals(post.goals).filter((g) => hasResult(post, g))
    const headline = goals[0]
    // Each competition once, with how it looks: the one a written update was
    // posted to, or those its goals are from.
    const competitions = [
        ...new Map([
            ...(post.competition
                ? [[post.competition.id, post.competition] as const]
                : []),
            ...post.goals.flatMap((g) =>
                g.competitionID && g.competitionName
                    ? [
                          [
                              g.competitionID,
                              {
                                  id: g.competitionID,
                                  name: g.competitionName,
                                  icon: g.competitionIcon,
                                  pictureVersion: g.competitionPictureVersion
                              }
                          ] as const
                      ]
                    : []
            )
        ]).values()
    ]

    // Pressing who it's from opens their profile; holding someone else's offers
    // to report their picture or name (and a written update, the update itself),
    // and holding your own written update offers to delete it.
    const report = mine
        ? undefined
        : status
          ? () => showOthersStatusMenu(api, post.id, post.actor)
          : workout?.caption
            ? () =>
                  showMenu(post.actor.username, [
                      {
                          label: "Report caption",
                          destructive: true,
                          run: () =>
                              void reportCaption(
                                  api,
                                  post.id,
                                  post.actor.username
                              )
                      },
                      ...reportActions(api, post.actor)
                  ])
            : () => showReportMenu(api, post.actor)
    const manage =
        mine && status ? () => showStatusMenu(api, post.id) : undefined
    const hold = report ?? manage

    // Pressing anywhere else on the card opens its comments, unless they're
    // already listed below it (the comments screen itself). Its own buttons
    // (who it's from, the photo, a competition, comment, like) still win.
    const openPost = showComments ? () => openComments(post.id) : undefined

    return (
        // Not one element to a screen reader, which would hide the buttons
        // inside; the comment button opens the same screen.
        <Pressable
            accessible={false}
            onPress={openPost}
            onLongPress={status ? hold : undefined}
            disabled={!openPost && !(status && hold)}
            className="active:opacity-90"
        >
            <Card className="gap-3 p-4">
                <Pressable
                    // On their own profile it would do nothing, so it's
                    // part of the card instead.
                    onPress={
                        linksProfile
                            ? () => openProfile(post.actor.userID)
                            : openPost
                    }
                    onLongPress={hold}
                    accessibilityRole="button"
                    accessibilityHint={
                        linksProfile ? "Opens their profile" : undefined
                    }
                    accessibilityActions={
                        hold
                            ? [
                                  {
                                      name: "longpress",
                                      label: report ? "Report" : "Delete update"
                                  }
                              ]
                            : undefined
                    }
                    onAccessibilityAction={hold}
                    className="flex-row items-center gap-3 active:opacity-70"
                >
                    <Avatar
                        userID={post.actor.userID}
                        username={post.actor.username}
                        avatarVersion={post.actor.avatarVersion}
                        fill={fill}
                        onFill={onMemberFill(fill, scheme)}
                        size={36}
                    />
                    <View className="flex-1">
                        <Text
                            numberOfLines={1}
                            className="text-[15px] font-semibold text-ink"
                        >
                            {mine ? "You" : post.actor.username}
                        </Text>
                        <Text className="text-[12px] text-ink-3">
                            {dayLabel(post.day)}
                        </Text>
                    </View>
                    {headline && (
                        <View
                            accessible
                            accessibilityLabel={progressLabel(post, headline)}
                        >
                            <Mono
                                className="text-[15px] font-bold"
                                style={{
                                    color: headline.met
                                        ? colors.limeInk
                                        : colors.ink2
                                }}
                            >
                                {fraction(post, headline)}
                            </Mono>
                        </View>
                    )}
                    <IntegrationIcon name={post.integration} size={20} />
                </Pressable>

                {status ? (
                    <>
                        {status.text.length > 0 && (
                            <Text className="text-[16px] leading-[22px] text-ink">
                                <MentionText
                                    text={status.text}
                                    mentions={post.mentions}
                                />
                            </Text>
                        )}
                        <StatusPhotos
                            photoIDs={status.photoIDs ?? []}
                            username={post.actor.username}
                            mine={mine}
                            onReport={
                                mine
                                    ? undefined
                                    : () =>
                                          void reportUpdate(
                                              api,
                                              post.id,
                                              post.actor.username
                                          )
                            }
                        />
                    </>
                ) : (
                    <View className="gap-1">
                        <Text className="text-[20px] font-semibold tracking-tight text-ink">
                            {title}
                        </Text>
                        {lines.map((line) => (
                            <Text
                                key={line}
                                numberOfLines={1}
                                className="text-[13px] text-ink-2"
                            >
                                {line}
                            </Text>
                        ))}
                    </View>
                )}

                {photoID ? (
                    <ProofPhoto
                        postID={post.id}
                        photoID={photoID}
                        username={post.actor.username}
                        mine={mine}
                        onEdit={editable ? photo.openMenu : undefined}
                        busy={editable && photo.busy}
                    />
                ) : (
                    editable && (
                        <AddProofPhoto
                            busy={photo.busy}
                            onPress={photo.openMenu}
                        />
                    )
                )}
                {workout && (
                    <WorkoutCaption
                        postID={post.id}
                        caption={workout.caption ?? null}
                        username={post.actor.username}
                        mine={mine}
                    />
                )}
                {workout?.proof && (
                    <ProofFacts
                        proof={workout.proof}
                        distanceUnit={distanceUnit}
                    />
                )}

                {/* Your own card shows its hearts, but they're not yours to give;
                anyone can comment. */}
                <View className="flex-row items-center justify-between gap-3">
                    <View className="flex-1 flex-row flex-wrap gap-2">
                        {competitions.map(
                            ({ id, name, icon, pictureVersion }) => (
                                // The competition as it looks on the Competitions
                                // tab: its letter tile, then its name.
                                <Pressable
                                    key={id}
                                    accessibilityRole="link"
                                    accessibilityLabel={`Open ${name}`}
                                    hitSlop={6}
                                    onPress={() =>
                                        router.push({
                                            pathname: "/competition/[id]",
                                            params: { id }
                                        })
                                    }
                                    className="max-w-full flex-row items-center gap-2 rounded-[10px] bg-bg-sunken py-1 pl-1 pr-2 active:opacity-60"
                                >
                                    <CompetitionIcon
                                        id={id}
                                        name={name}
                                        icon={icon}
                                        pictureVersion={pictureVersion}
                                        size={22}
                                    />
                                    <Text
                                        numberOfLines={1}
                                        className="shrink text-[13px] font-semibold text-ink"
                                    >
                                        {name}
                                    </Text>
                                    <ChevronIcon
                                        color={colors.ink3}
                                        size={12}
                                    />
                                </Pressable>
                            )
                        )}
                    </View>
                    <View className="flex-row items-center gap-4">
                        <Pressable
                            accessibilityRole="button"
                            accessibilityLabel={`Comment, ${plural(commentCount, "comment")}`}
                            hitSlop={10}
                            onPress={onComment}
                            className="flex-row items-center gap-1.5 active:opacity-60"
                        >
                            {commentCount > 0 && (
                                <Text className="text-[13px] font-semibold text-ink-2">
                                    {commentCount}
                                </Text>
                            )}
                            <CommentIcon color={colors.ink3} size={20} />
                        </Pressable>
                        <Likes
                            count={post.likeCount}
                            liked={post.likedByMe}
                            onPress={mine ? undefined : onToggleLike}
                            color={post.likedByMe ? colors.coral : colors.ink3}
                        />
                    </View>
                </View>

                {showComments && comments.length > 0 && (
                    <Pressable
                        accessibilityRole="button"
                        accessibilityHint="Opens the comments"
                        onPress={() => openComments(post.id)}
                        className="gap-1 border-t border-line-2 pt-3 active:opacity-70"
                    >
                        {commentCount > comments.length && (
                            <Text className="text-[13px] font-medium text-ink-3">
                                View all {commentCount} comments
                            </Text>
                        )}
                        {comments.map((c) => (
                            <Text
                                key={c.id}
                                numberOfLines={2}
                                className="text-[14px] leading-[19px] text-ink"
                            >
                                <Text className="font-semibold">
                                    {c.author.username}
                                </Text>{" "}
                                <CommentText comment={c} />
                                {(c.photoIDs?.length ?? 0) > 0 && (
                                    <Text className="text-ink-3">
                                        {c.text ? " · " : ""}
                                        {photosLabel(c.photoIDs!.length)}
                                    </Text>
                                )}
                            </Text>
                        ))}
                    </Pressable>
                )}
            </Card>
        </Pressable>
    )
}

function Likes({
    count,
    liked,
    onPress,
    color
}: {
    count: number
    liked: boolean
    onPress?: () => void
    color: string
}) {
    if (!onPress && count === 0) return null
    const content = (
        <>
            {count > 0 && (
                <Text className="text-[13px] font-semibold text-ink-2">
                    {count}
                </Text>
            )}
            <HeartIcon color={color} size={20} filled={liked} />
        </>
    )
    if (!onPress) {
        return (
            <View
                accessibilityLabel={plural(count, "like")}
                className="flex-row items-center gap-1.5"
            >
                {content}
            </View>
        )
    }
    return (
        <Pressable
            accessibilityRole="button"
            accessibilityLabel={`${liked ? "Unlike" : "Like"}, ${plural(count, "like")}`}
            accessibilityState={{ selected: liked }}
            hitSlop={10}
            onPress={onPress}
            className="flex-row items-center gap-1.5"
        >
            {content}
        </Pressable>
    )
}
