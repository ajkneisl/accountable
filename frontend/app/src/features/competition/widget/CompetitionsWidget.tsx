// iOS home screen widget: the standings for one competition, fed by
// `syncCompetitionsWidget`. Small shows where you stand, medium the top four
// (with you swapped in if you're further down), large up to eight rows. Which
// competition is picked per widget in Edit Widget (see
// plugins/withCompetitionsWidgetPicker.js); unpicked widgets show the first one.
//
// The component body is serialized into the widget extension and run in an
// isolated runtime, so it can't touch anything outside its own body: no imports
// beyond @expo/ui, no module-level constants or helpers, no hooks. Everything it
// needs (including the ranking) arrives through props.

import { HStack, Image, Spacer, Text, VStack, ZStack } from "@expo/ui/swift-ui"
import {
    background,
    clipShape,
    containerBackground,
    font,
    foregroundStyle,
    frame,
    lineLimit,
    offset,
    padding,
    resizable,
    shapes,
    widgetURL
} from "@expo/ui/swift-ui/modifiers"
import { createWidget, type WidgetEnvironment } from "expo-widgets"

export interface CompetitionsWidgetMember {
    username: string
    /** This member's color, as on the competition board. */
    color: string
    /** Text that reads on [color], for their rank number. */
    onColor: string
    /**
     * Their profile picture, saved where the widget can read it (see
     * widgets/photos.ts); null if they have none or it couldn't be saved.
     */
    photo?: string | null
    goalsHit: number
    streak: number
    me: boolean
}

export interface CompetitionsWidgetCompetition {
    id: string
    name: string
    goalCount: number
    /** Ranked, leader first. */
    members: CompetitionsWidgetMember[]
}

export interface CompetitionsWidgetProps {
    /** Every competition, in app order; also the options offered in Edit Widget. */
    competitions: CompetitionsWidgetCompetition[]
    signedOut: boolean
}

export interface CompetitionsWidgetConfiguration {
    /** ID of the competition picked in Edit Widget; empty until someone picks. */
    competition?: string
}

const CompetitionsWidget = (
    props: CompetitionsWidgetProps,
    env: WidgetEnvironment<CompetitionsWidgetConfiguration>
) => {
    "widget"

    const dark = env.colorScheme === "dark"
    const bg = dark ? "#16100c" : "#f8f5ef"
    const ink = dark ? "#f8f5ef" : "#16100c"
    // Lifted on dark so secondary text keeps its contrast.
    const ink3 = dark ? "#958c84" : "#7b736c"

    const family = env.widgetFamily

    // The competition picked in Edit Widget; the first one until then, or if
    // the picked one has since been left.
    const picked = props.competitions.filter(
        (c) => c.id === env.configuration?.competition
    )
    const comp = picked[0] ?? props.competitions[0]

    // Fill the whole widget; without a frame the stack hugs its content and
    // floats in the middle.
    const root = [
        frame({ maxWidth: 1000, maxHeight: 1000, alignment: "topLeading" }),
        containerBackground(bg, "widget"),
        widgetURL(
            comp
                ? `accountable://competition/${comp.id}`
                : "accountable://competitions"
        )
    ]

    if (props.signedOut || !comp) {
        return (
            <VStack alignment="leading" spacing={4} modifiers={root}>
                <Text
                    modifiers={[
                        font({ size: 15, weight: "bold" }),
                        foregroundStyle(ink)
                    ]}
                >
                    Competitions
                </Text>
                <Text modifiers={[font({ size: 12 }), foregroundStyle(ink3)]}>
                    {props.signedOut
                        ? "Sign in to Beacc to see your standings."
                        : "Create or join a competition in Beacc to see the standings."}
                </Text>
                <Spacer />
            </VStack>
        )
    }

    const mono = (size: number, weight: "medium" | "bold" = "medium") =>
        font({ size, weight, design: "monospaced" })

    // As on the competition board: the rank in the member's own color, or
    // with a profile picture, the picture ringed in it and the rank on a small
    // badge at its corner, ringed in the widget's background.
    const rankBadge = (
        rank: number,
        member: CompetitionsWidgetMember,
        size: number
    ) => {
        if (!member.photo)
            return (
                <Text
                    modifiers={[
                        font({ size: size * 0.55, weight: "bold" }),
                        foregroundStyle(member.onColor),
                        frame({ width: size, height: size }),
                        background(member.color, shapes.circle())
                    ]}
                >
                    {`${rank}`}
                </Text>
            )
        // The app's proportions: a 2pt ring and an 18pt badge on 32pt.
        const ring = Math.max(1.5, size / 16)
        const corner = Math.max(12, Math.round(size * 0.56))
        return (
            <ZStack alignment="bottomTrailing">
                <Image
                    uiImage={member.photo}
                    modifiers={[
                        resizable(),
                        frame({
                            width: size - 2 * ring,
                            height: size - 2 * ring
                        }),
                        clipShape("circle"),
                        padding({ all: ring }),
                        background(member.color, shapes.circle())
                    ]}
                />
                <Text
                    modifiers={[
                        font({
                            size: Math.round(corner * 0.58),
                            weight: "bold"
                        }),
                        foregroundStyle(member.onColor),
                        frame({ minWidth: corner, minHeight: corner }),
                        background(member.color, shapes.capsule()),
                        padding({ all: ring }),
                        background(bg, shapes.capsule()),
                        offset({ x: corner * 0.28, y: corner * 0.22 })
                    ]}
                >
                    {`${rank}`}
                </Text>
            </ZStack>
        )
    }

    const header = (
        <HStack spacing={6}>
            <Text
                modifiers={[
                    font({ size: family === "systemSmall" ? 13 : 15, weight: "bold" }),
                    foregroundStyle(ink),
                    lineLimit(1)
                ]}
            >
                {comp.name}
            </Text>
            <Spacer />
            {family === "systemSmall" ? null : (
                <Text modifiers={[mono(11), foregroundStyle(ink3)]}>
                    {comp.goalCount > 0 ? "this week" : "streaks"}
                </Text>
            )}
        </HStack>
    )

    const myIndex = comp.members.findIndex((m) => m.me)

    if (family === "systemSmall") {
        const me = comp.members[myIndex]
        return (
            <VStack alignment="leading" spacing={8} modifiers={root}>
                {header}
                <Spacer />
                {me ? (
                    <HStack spacing={8}>
                        {rankBadge(myIndex + 1, me, 34)}
                        <Text
                            modifiers={[
                                font({ size: 13, weight: "medium" }),
                                foregroundStyle(ink3)
                            ]}
                        >
                            {`of ${comp.members.length}`}
                        </Text>
                    </HStack>
                ) : null}
                <VStack alignment="leading" spacing={2}>
                    {comp.goalCount > 0 ? (
                        <Text modifiers={[mono(12), foregroundStyle(ink)]}>
                            {`${me?.goalsHit ?? 0}/${comp.goalCount} ${comp.goalCount === 1 ? "goal" : "goals"} on pace`}
                        </Text>
                    ) : null}
                    <Text modifiers={[mono(12), foregroundStyle(ink3)]}>
                        {/* The app's wording for a streak, and for none. */}
                        {(me?.streak ?? 0) > 0
                            ? `${me?.streak}-day streak`
                            : "No streak"}
                    </Text>
                </VStack>
            </VStack>
        )
    }

    // Rows to show, leader first. If you're ranked below the cut, you take the
    // last row so the widget always says where you stand.
    const slots = family === "systemLarge" ? 8 : 4
    const ranked = comp.members.map((m, i) => ({ ...m, rank: i + 1 }))
    const rows =
        myIndex >= slots
            ? [...ranked.slice(0, slots - 1), ranked[myIndex]]
            : ranked.slice(0, slots)

    return (
        <VStack
            alignment="leading"
            // Medium is tight: four rows only fit under the header at 5.
            spacing={family === "systemLarge" ? 10 : 5}
            modifiers={root}
        >
            {header}
            {rows.map((m) => (
                <HStack key={m.rank} spacing={8}>
                    {rankBadge(m.rank, m, 20)}
                    <Text
                        modifiers={[
                            font({ size: 14, weight: m.me ? "bold" : "semibold" }),
                            foregroundStyle(ink),
                            lineLimit(1)
                        ]}
                    >
                        {m.me ? `${m.username} (you)` : m.username}
                    </Text>
                    <Spacer />
                    {comp.goalCount > 0 ? (
                        <Text modifiers={[mono(12, "bold"), foregroundStyle(ink)]}>
                            {`${m.goalsHit}/${comp.goalCount} ${comp.goalCount === 1 ? "goal" : "goals"}`}
                        </Text>
                    ) : null}
                    <Text
                        modifiers={[
                            mono(12),
                            foregroundStyle(ink3),
                            frame({ width: 34, alignment: "trailing" })
                        ]}
                    >
                        {`${m.streak}d`}
                    </Text>
                </HStack>
            ))}
            <Spacer />
        </VStack>
    )
}

export default createWidget<
    CompetitionsWidgetProps,
    CompetitionsWidgetConfiguration
>("CompetitionStandings", CompetitionsWidget)
