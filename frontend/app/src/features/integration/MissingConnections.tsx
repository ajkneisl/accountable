// A warning over Home, Goals and Competitions when a goal tracks a source that
// isn't connected, so its progress can't fill in. It names what to connect and
// connects it in one tap: an account opens its page, Apple Health or Screen
// Time asks for access right here, and two or more open Settings' Integrations.
//
// Workout goals never warn: a workout logged by hand counts without Health.
//
// Phone sources go by this phone, as that's what syncs them. Recent data on the
// server counts too, for someone whose other phone keeps them in sync.

import { Text, View } from "react-native"
import { router } from "expo-router"
import type { Goal } from "@shared/index"
import { Button, Card } from "../../ui/primitives"
import { useAppData } from "../common/AppData"
import { integrationVisual } from "../dashboard/types"
import { useAppleHealth } from "../health/AppleHealthData"
import { HEALTH_SOURCE, THIS_PHONE } from "../health/healthName"
import { useScreenTime } from "../screenTime/ScreenTimeData"

/** Read from Health on the phone; workouts aren't, as they can be logged by hand. */
const HEALTH_SOURCES = new Set(["apple_sleep", "apple_steps", "apple_distance"])
const SCREEN_TIME = "screen_time"
const MANUAL = "apple_fitness"

/** Another phone's sync this recent means the source is being kept up. */
const RECENT_MS = 2 * 86_400_000

/** What the user connects: Apple Health covers sleep, steps and distance. */
type Connection = "health" | typeof SCREEN_TIME | string

type Missing = {
    connection: Connection
    label: string
    /** False where this phone can't provide it (no Health Connect, no Screen Time). */
    available: boolean
    goals: Goal[]
}

function connectionOf(integration: string): Connection {
    return HEALTH_SOURCES.has(integration) ? "health" : integration
}

/** The sources [goals] track that aren't connected, in the order the goals list them. */
function useMissingConnections(goals: Goal[]): {
    missing: Missing[]
    /** Still finding out whether Health is connected: nothing's shown until then. */
    pending: boolean
} {
    const { data, loading } = useAppData()
    const health = useAppleHealth()
    const screenTime = useScreenTime()

    const status = (name: string) =>
        data.integrations.find((it) => it.name === name)
    const syncedRecently = (name: string) => {
        const fetched = status(name)?.lastFetched
        return fetched != null && Date.now() - fetched < RECENT_MS
    }

    const connected = (integration: string): boolean => {
        if (integration === MANUAL) return true
        if (HEALTH_SOURCES.has(integration))
            return health.connected || syncedRecently(integration)
        if (integration === SCREEN_TIME)
            return screenTime.connected || syncedRecently(integration)
        // A source this build doesn't know isn't something it can offer to connect.
        const known = status(integration)
        return !known || known.enabled
    }

    const byConnection = new Map<Connection, Missing>()
    for (const goal of goals) {
        if (connected(goal.integration)) continue
        const connection = connectionOf(goal.integration)
        const entry = byConnection.get(connection)
        if (entry) {
            entry.goals.push(goal)
            continue
        }
        byConnection.set(connection, {
            connection,
            label:
                connection === "health"
                    ? HEALTH_SOURCE
                    : integrationVisual(connection).sourceLabel,
            available:
                connection === "health"
                    ? health.supported
                    : connection === SCREEN_TIME
                      ? screenTime.supported
                      : true,
            goals: [goal]
        })
    }

    return {
        missing: [...byConnection.values()],
        // Before the first load the list of integrations is empty, and every
        // account would look disconnected.
        pending: (loading && data.integrations.length === 0) || !health.restored
    }
}

/** "A", "A and B", "A, B and C". */
function list(items: string[]): string {
    if (items.length <= 1) return items.join("")
    return `${items.slice(0, -1).join(", ")} and ${items[items.length - 1]}`
}

/**
 * The warning, for whichever of [goals] can't fill in; nothing when they all
 * can. [scope] words it for the screen: "competitions" talks about standings.
 */
export function MissingConnectionsCard({
    goals,
    scope = "goals"
}: {
    goals: Goal[]
    scope?: "goals" | "competitions"
}) {
    const health = useAppleHealth()
    const screenTime = useScreenTime()
    const { missing, pending } = useMissingConnections(goals)
    if (pending || missing.length === 0) return null

    const connectable = missing.filter((m) => m.available)
    const unavailable = missing.filter((m) => !m.available)
    const labels = missing.map((m) => m.label)
    const goalCount = missing.reduce((n, m) => n + m.goals.length, 0)

    const title =
        missing.length === 1
            ? `${labels[0]} isn't connected`
            : `${list(labels)} aren't connected`

    let subject: string
    if (scope === "competitions") {
        const names = new Set(
            missing.flatMap((m) =>
                m.goals.flatMap((g) =>
                    g.competition ? [g.competition.name] : []
                )
            )
        )
        subject =
            names.size === 1
                ? `Your progress in ${[...names][0]} won't count`
                : "Your progress in your competitions won't count"
    } else {
        subject =
            goalCount === 1
                ? `Your ${integrationVisual(missing[0].goals[0].integration).sourceLabel} goal won't fill in`
                : `${goalCount} of your goals won't fill in`
    }
    const elsewhere =
        unavailable.length > 0
            ? `${list(unavailable.map((m) => m.label))} can't be read on ${THIS_PHONE.toLowerCase()}.`
            : ""
    const body =
        connectable.length > 0
            ? `${subject} until you connect ${connectable.length === 1 ? "it" : "them"}. ${elsewhere}`.trim()
            : `${subject}: ${elsewhere}`

    // One source connects right here; more go to the list of them all.
    const only = connectable.length === 1 ? connectable[0] : null
    // Health and Screen Time open a system permission prompt straight from this
    // button, so it reads "Continue": App Review (5.1.1(iv)) rejects "Connect".
    const prompts =
        only?.connection === "health" || only?.connection === SCREEN_TIME
    const action =
        connectable.length === 0
            ? null
            : only
              ? {
                    label: prompts ? "Continue" : `Connect ${only.label}`,
                    run: () => {
                        if (only.connection === "health") void health.connect()
                        else if (only.connection === SCREEN_TIME)
                            void screenTime.connect()
                        else
                            router.push({
                                pathname: "/integrations/[name]",
                                params: { name: only.connection }
                            })
                    }
                }
              : {
                    label: "Connect apps",
                    run: () =>
                        router.push({
                            pathname: "/settings",
                            params: { tab: "integrations" }
                        })
                }

    return (
        <Card className="gap-3 bg-coral-soft p-4" accessibilityRole="alert">
            <View className="gap-1">
                <Text className="text-[15px] font-semibold text-coral-ink">
                    {title}
                </Text>
                <Text className="text-[14px] leading-[20px] text-coral-ink">
                    {body}
                </Text>
            </View>
            {action && (
                <Button
                    label={action.label}
                    size="sm"
                    className="self-start"
                    onPress={action.run}
                />
            )}
        </Card>
    )
}
