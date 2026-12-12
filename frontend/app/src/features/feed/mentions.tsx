// @mentions in comments and written updates: the text with the people it
// mentions picked out and tappable, and the row of people to pick from while
// writing one.
//
// A mention is `@username` in the text. The server decides who it names, and
// only names someone who could see it; any other `@` stays text.

import type { ReactNode } from "react"
import { Pressable, ScrollView, Text } from "react-native"
import type { FeedComment, FeedPost } from "@shared/index"
import { memberFill, onMemberFill } from "../competition/colors"
import { openProfile } from "../profile/open"
import { useScheme } from "../../theme"
import { Avatar } from "../../ui/Avatar"

type Person = FeedPost["actor"]

/** `@username` not inside a word or an email address, as the server reads it. */
const MENTION = /(^|[^A-Za-z0-9_-])@([A-Za-z0-9_-]{3,32})(?![A-Za-z0-9_-])/g

/** The `@` being typed at [cursor]: where it starts and what follows it so far. */
export type MentionQuery = { start: number; query: string }

/** The mention [cursor] is at the end of, if any. */
export function mentionAt(text: string, cursor: number): MentionQuery | null {
    const match = /(^|[^A-Za-z0-9_-])@([A-Za-z0-9_-]{0,32})$/.exec(
        text.slice(0, cursor)
    )
    if (!match) return null
    return {
        start: match.index + match[1].length,
        query: match[2].toLowerCase()
    }
}

/** [text] with the mention [at] replaced by [username], and where the cursor goes after it. */
export function insertMention(
    text: string,
    at: MentionQuery,
    username: string
): { text: string; cursor: number } {
    const end = at.start + 1 + at.query.length
    const after = text.slice(end).replace(/^[A-Za-z0-9_-]*/, "")
    const spaced = after.startsWith(" ") ? after : ` ${after}`
    const before = `${text.slice(0, at.start)}@${username}`
    return { text: before + spaced, cursor: before.length + 1 }
}

/** Who matches [query], names starting with it first. */
export function suggestionsFor(people: Person[], query: string): Person[] {
    const starts = people.filter((p) =>
        p.username.toLowerCase().startsWith(query)
    )
    const contains = people.filter(
        (p) =>
            !p.username.toLowerCase().startsWith(query) &&
            p.username.toLowerCase().includes(query)
    )
    return [...starts, ...contains]
}

/**
 * A comment's text, each person it mentions bold and opening their profile.
 * Nest it in a {@link Text}.
 */
export function CommentText({ comment }: { comment: FeedComment }) {
    return <MentionText text={comment.text} mentions={comment.mentions} />
}

/**
 * [text], each of [mentions] in it bold and opening their profile. Nest it in
 * a {@link Text}.
 */
export function MentionText({
    text,
    mentions = []
}: {
    text: string
    mentions?: Person[]
}) {
    if (mentions.length === 0) return <>{text}</>
    const byName = new Map(mentions.map((m) => [m.username.toLowerCase(), m]))

    const parts: ReactNode[] = []
    let last = 0
    for (const match of text.matchAll(MENTION)) {
        const person = byName.get(match[2].toLowerCase())
        if (!person) continue
        const start = match.index + match[1].length
        const end = start + 1 + match[2].length
        parts.push(text.slice(last, start))
        parts.push(
            <Text
                key={start}
                accessibilityRole="link"
                accessibilityLabel={`${person.username}'s profile`}
                onPress={() => openProfile(person.userID)}
                className="font-semibold text-lime-ink"
            >
                {text.slice(start, end)}
            </Text>
        )
        last = end
    }
    parts.push(text.slice(last))
    return <>{parts}</>
}

/** People to mention, as a row of chips above the comment box. */
export function MentionSuggestions({
    people,
    onPick
}: {
    people: Person[]
    onPick: (person: Person) => void
}) {
    const scheme = useScheme()
    if (people.length === 0) return null
    return (
        <ScrollView
            horizontal
            keyboardShouldPersistTaps="always"
            showsHorizontalScrollIndicator={false}
            contentContainerClassName="gap-2"
        >
            {people.map((person) => {
                const fill = memberFill(person.color, scheme)
                return (
                    <Pressable
                        key={person.userID}
                        accessibilityRole="button"
                        accessibilityLabel={`Mention ${person.username}`}
                        onPress={() => onPick(person)}
                        className="flex-row items-center gap-1.5 rounded-full bg-bg-sunken py-1 pl-1 pr-3 active:opacity-70"
                    >
                        <Avatar
                            userID={person.userID}
                            username={person.username}
                            avatarVersion={person.avatarVersion}
                            fill={fill}
                            onFill={onMemberFill(fill, scheme)}
                            size={24}
                        />
                        <Text className="text-[14px] font-medium text-ink">
                            {person.username}
                        </Text>
                    </Pressable>
                )
            })}
        </ScrollView>
    )
}
