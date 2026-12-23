// Who likes an update or a comment: their pictures in a row under the update,
// and the sheet that lists them. Someone you don't share a competition with
// counts, but isn't named, as their comments are hidden too.

import { useCallback, useEffect, useState } from "react"
import { Pressable, Text, View } from "react-native"
import { errorMessage, type FeedPost, type LikersResponse } from "@shared/index"
import { useColors, useScheme } from "../../theme"
import { Avatar } from "../../ui/Avatar"
import { ChevronIcon } from "../../ui/icons"
import { Button, ErrorList, Spinner } from "../../ui/primitives"
import { Sheet } from "../../ui/Sheet"
import { memberFill, onMemberFill } from "../competition/colors"
import { openProfile } from "../profile/open"

export type Liker = FeedPost["actor"]

/** Most pictures in the row. */
const FACES = 5

/** "1 like", "3 likes". */
export function likesLabel(count: number): string {
    return `${count} ${count === 1 ? "like" : "likes"}`
}

/** "Liked by you and 2 others", or just how many when none can be named. */
function likedByLabel(
    people: Liker[],
    count: number,
    meID: string | undefined
): string {
    const first = people[0]
    if (!first) return likesLabel(count)
    const name = first.userID === meID ? "you" : first.username
    const rest = count - 1
    if (rest <= 0) return `Liked by ${name}`
    return `Liked by ${name} and ${rest} ${rest === 1 ? "other" : "others"}`
}

function LikerAvatar({ person, size }: { person: Liker; size: number }) {
    const scheme = useScheme()
    const fill = memberFill(person.color, scheme)
    return (
        <Avatar
            userID={person.userID}
            username={person.username}
            avatarVersion={person.avatarVersion}
            fill={fill}
            onFill={onMemberFill(fill, scheme)}
            size={size}
        />
    )
}

/** The pictures of the latest to like an update, overlapping; press for everyone. */
export function LikedBy({
    people,
    count,
    meID,
    onPress
}: {
    people: Liker[]
    count: number
    meID: string | undefined
    onPress: () => void
}) {
    const colors = useColors()
    return (
        <Pressable
            accessibilityRole="button"
            accessibilityLabel={likedByLabel(people, count, meID)}
            accessibilityHint="Shows everyone who liked this"
            hitSlop={8}
            onPress={onPress}
            className="flex-row items-center gap-2.5 px-1 active:opacity-60"
        >
            {people.length > 0 && (
                <View className="flex-row">
                    {people.slice(0, FACES).map((person, i) => (
                        <View
                            key={person.userID}
                            style={{ marginLeft: i === 0 ? 0 : -8 }}
                            className="rounded-full border-2 border-bg"
                        >
                            <LikerAvatar person={person} size={26} />
                        </View>
                    ))}
                </View>
            )}
            <Text
                numberOfLines={1}
                className="flex-1 text-[13px] font-medium text-ink-2"
            >
                {likedByLabel(people, count, meID)}
            </Text>
            <ChevronIcon color={colors.ink3} size={12} />
        </Pressable>
    )
}

/** Everyone who likes an update or a comment, fetched as it opens. */
export function LikersSheet({
    load,
    meID,
    onClose
}: {
    load: () => Promise<LikersResponse>
    meID: string | undefined
    onClose: () => void
}) {
    const [likers, setLikers] = useState<LikersResponse | null>(null)
    const [error, setError] = useState<string | null>(null)

    const refresh = useCallback(async () => {
        setError(null)
        try {
            setLikers(await load())
        } catch (err) {
            setError(errorMessage(err))
        }
    }, [load])

    useEffect(() => {
        void refresh()
    }, [refresh])

    const unnamed = likers ? likers.likeCount - likers.people.length : 0

    return (
        <Sheet title="Likes" onClose={onClose}>
            {error !== null ? (
                <View className="gap-3">
                    <ErrorList errors={[error]} />
                    <Button label="Try again" onPress={() => void refresh()} />
                </View>
            ) : !likers ? (
                <View className="items-center pt-8">
                    <Spinner size={20} />
                </View>
            ) : likers.likeCount === 0 ? (
                <Text className="text-[15px] text-ink-3">No likes yet.</Text>
            ) : (
                <View>
                    {likers.people.map((person) => (
                        <Pressable
                            key={person.userID}
                            accessibilityRole="button"
                            accessibilityHint="Opens their profile"
                            onPress={() => {
                                // The profile opens under the sheet, so it goes first.
                                onClose()
                                openProfile(person.userID)
                            }}
                            className="flex-row items-center gap-3 py-2.5 active:opacity-60"
                        >
                            <LikerAvatar person={person} size={40} />
                            <Text
                                numberOfLines={1}
                                className="flex-1 text-[16px] font-semibold text-ink"
                            >
                                {person.userID === meID
                                    ? "You"
                                    : person.username}
                            </Text>
                        </Pressable>
                    ))}
                    {unnamed > 0 && (
                        <Text className="pt-3 text-[13px] text-ink-3">
                            {likers.people.length > 0 ? "And " : ""}
                            {unnamed} {unnamed === 1 ? "person" : "people"} you
                            don't share a competition with
                        </Text>
                    )}
                </View>
            )}
        </Sheet>
    )
}
