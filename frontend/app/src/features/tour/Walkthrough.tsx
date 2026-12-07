// The walkthrough: a spotlight tour of Home, its buttons and the tabs, for
// someone new. It starts by itself the first time a new account reaches Home,
// and Settings can play it again.
//
// It's built from where the person is: steps say what they've already set up,
// the workout button only gets a stop if it's showing, and the last step
// offers whatever they still haven't done (connect an app, set a goal, start
// a competition).

import { type ReactNode, useCallback, useEffect, useRef } from "react"
import { Pressable, Text, View } from "react-native"
import { router } from "expo-router"
import { useAtomValue } from "jotai"
import * as SecureStore from "expo-secure-store"
import { userAtom } from "../../auth"
import { useColors } from "../../theme"
import { type SpotlightStep, useSpotlight } from "../../ui/Spotlight"
import { SymbolIcon } from "../../ui/SymbolIcon"
import { Card, Eyebrow, IntegrationIcon } from "../../ui/primitives"
import { useAppData } from "../common/AppData"
import { useHabits } from "../habits/HabitsData"
import { useAppleHealth } from "../health/AppleHealthData"
import { HEALTH_SOURCE } from "../health/healthName"

/** Ids of the {@link SpotlightTarget}s the walkthrough points at. */
export const TOUR = {
    settings: "home.settings",
    sync: "home.sync",
    workout: "home.workout",
    homeTab: "tab.home",
    goalsTab: "tab.goals",
    habitsTab: "tab.habits",
    competitionsTab: "tab.competitions"
} as const

const seenKey = (userID: string) => `accountable_tour_seen_${userID}`

/** Time for Home to come forward and lay out before measuring it. */
const SETTLE_MS = 450

/** Dark text and icons on a lime fill, in either appearance. */
const ON_FILL = "#16100c"

function plural(n: number, noun: string) {
    return `${n} ${noun}${n === 1 ? "" : "s"}`
}

/** Start the walkthrough, from wherever the person is. */
export function useWalkthrough() {
    const spotlight = useSpotlight()
    const user = useAtomValue(userAtom)
    const { data, openNewGoal } = useAppData()
    const habits = useHabits()
    const health = useAppleHealth()

    const connected =
        data.integrations.some((i) => i.enabled) || health.connected
    const goals = data.goals.length + data.competitionGoals.length
    const habitCount = habits.data?.habits.length ?? 0
    const competitions = data.competitions.length

    const steps = useCallback((): SpotlightStep[] => {
        const finish: SpotlightStep = !connected
            ? {
                  title: "Connect an app",
                  body: "Goals use data from your apps. Connect one to get started.",
                  action: {
                      label: "Connect an app",
                      run: () =>
                          router.push({
                              pathname: "/settings",
                              params: { tab: "integrations" }
                          })
                  }
              }
            : goals === 0
              ? {
                    title: "Set a goal",
                    body: "Your apps are connected. Next, set a goal to track.",
                    action: { label: "Set a goal", run: openNewGoal }
                }
              : competitions === 0
                ? {
                      title: "Add friends",
                      body: "Start a competition and send friends the code.",
                      action: {
                          label: "Start a competition",
                          run: () => router.navigate("/competitions")
                      }
                  }
                : {
                      title: "You're set",
                      body: "That's the tour."
                  }

        return [
            {
                title: user ? `Welcome, ${user.username}` : "Welcome",
                body: "Beacc tracks your goals using data from your apps, and shows your progress to friends. This takes 30 seconds."
            },
            {
                target: TOUR.settings,
                shape: "circle",
                title: "Settings",
                body: connected
                    ? "Manage your apps and what friends can see here."
                    : `Connect GitHub, LeetCode, Chess.com, ${HEALTH_SOURCE} and more here.`
            },
            {
                target: TOUR.sync,
                shape: "circle",
                title: "Sync",
                body: "Your progress syncs on its own. Tap here to sync now."
            },
            {
                target: TOUR.workout,
                shape: "circle",
                title: "Log a workout",
                body: "Add a workout by hand, with a photo."
            },
            {
                target: TOUR.goalsTab,
                shape: "circle",
                title: "Goals",
                body:
                    goals === 0
                        ? "Set targets, like 5 commits a week or 8,000 steps a day. They update when your apps sync."
                        : `You have ${plural(goals, "goal")}. They update when your apps sync.`
            },
            {
                target: TOUR.habitsTab,
                shape: "circle",
                title: "Habits",
                body:
                    habitCount === 0
                        ? "Track things no app records, like reading. Check them off each day."
                        : `You have ${plural(habitCount, "habit")}. Check them off each day.`
            },
            {
                target: TOUR.competitionsTab,
                shape: "circle",
                title: "Competitions",
                body:
                    competitions === 0
                        ? "Start a competition or join one with a code to see each other's progress."
                        : `You're in ${plural(competitions, "competition")}. See the standings here.`
            },
            {
                target: TOUR.homeTab,
                shape: "circle",
                title: "Home",
                body: "Today's goals are at the top. What friends did is below."
            },
            finish
        ]
    }, [user, connected, goals, habitCount, competitions, openNewGoal])

    const start = useCallback(() => {
        // Its targets are on Home, so that has to be in front first.
        router.navigate("/home")
        setTimeout(() => {
            spotlight.run(steps(), () => {
                if (user)
                    void SecureStore.setItemAsync(
                        seenKey(user.userID),
                        "1"
                    ).catch(() => {})
            })
        }, SETTLE_MS)
    }, [spotlight, steps, user])

    return { start, running: spotlight.running }
}

/**
 * Starts the walkthrough once for a [fresh] account that hasn't seen it on
 * this device. Renders nothing.
 */
export function WalkthroughAutoStart({ fresh }: { fresh: boolean }) {
    const user = useAtomValue(userAtom)
    const { start } = useWalkthrough()
    const started = useRef(false)

    useEffect(() => {
        if (!fresh || !user || started.current) return
        let cancelled = false
        SecureStore.getItemAsync(seenKey(user.userID))
            .then((seen) => {
                if (cancelled || seen || started.current) return
                started.current = true
                start()
            })
            // Can't tell, so don't risk showing it every launch.
            .catch(() => {})
        return () => {
            cancelled = true
        }
    }, [fresh, user, start])

    return null
}

/** The apps shown on the Connect card, as a sample of what's there. */
const SAMPLE_APPS = ["github", "leetcode", "chess_com", "apple_steps"]

/** One tile of {@link GetStartedCard}: an icon over what it does. */
function StartTile({
    icon,
    title,
    body,
    onPress
}: {
    icon: ReactNode
    title: string
    body: string
    onPress: () => void
}) {
    return (
        <Pressable
            accessibilityRole="button"
            accessibilityLabel={`${title}. ${body}`}
            onPress={onPress}
            className="flex-1 active:opacity-70"
        >
            <Card className="flex-1 gap-3 p-4">
                <View className="h-10 flex-row items-center">{icon}</View>
                <View className="gap-1">
                    <Text className="text-[16px] font-semibold tracking-tight text-ink">
                        {title}
                    </Text>
                    <Text className="text-[13px] leading-[18px] text-ink-3">
                        {body}
                    </Text>
                </View>
            </Card>
        </Pressable>
    )
}

/** A rounded square holding a tile's icon. */
function IconTile({
    accent = false,
    children
}: {
    accent?: boolean
    children: ReactNode
}) {
    return (
        <View
            className={`h-10 w-10 items-center justify-center rounded-[12px] ${
                accent ? "bg-lime" : "bg-bg-sunken"
            }`}
        >
            {children}
        </View>
    )
}

/**
 * On Home while there's nothing to show yet: a grid of first steps (the tour,
 * connecting an app, a goal, a habit), each a tap away.
 */
export function GetStartedCard() {
    const colors = useColors()
    const { start } = useWalkthrough()
    const { data, openNewGoal } = useAppData()
    const { openNewHabit } = useHabits()
    const health = useAppleHealth()
    const connected =
        data.integrations.some((i) => i.enabled) || health.connected
    return (
        <View className="gap-3">
            <Eyebrow className="px-1">Get started</Eyebrow>
            <View className="flex-row gap-3">
                <StartTile
                    icon={
                        <IconTile accent>
                            <SymbolIcon
                                name="sparkles"
                                size={18}
                                frame={22}
                                color={ON_FILL}
                            />
                        </IconTile>
                    }
                    title="Take the tour"
                    body="See what each tab does."
                    onPress={start}
                />
                <StartTile
                    icon={
                        <View className="flex-row">
                            {SAMPLE_APPS.map((app, i) => (
                                <View
                                    key={app}
                                    style={{
                                        marginLeft: i === 0 ? 0 : -8,
                                        borderColor: colors.bgCard
                                    }}
                                    className="h-10 w-10 items-center justify-center rounded-full border-2 bg-bg-sunken"
                                >
                                    <IntegrationIcon name={app} size={18} />
                                </View>
                            ))}
                        </View>
                    }
                    title="Connect an app"
                    body={
                        connected
                            ? "Add or manage your apps."
                            : `Track progress from the apps you already use.`
                    }
                    onPress={() =>
                        router.push({
                            pathname: "/settings",
                            params: { tab: "integrations" }
                        })
                    }
                />
            </View>
            <View className="flex-row gap-3">
                <StartTile
                    icon={
                        <IconTile>
                            <SymbolIcon
                                name="target"
                                size={18}
                                frame={22}
                                color={colors.ink2}
                            />
                        </IconTile>
                    }
                    title="Set a goal"
                    body="Pick something to track each day or week."
                    onPress={openNewGoal}
                />
                <StartTile
                    icon={
                        <IconTile>
                            <SymbolIcon
                                name="square.grid.2x2.fill"
                                size={18}
                                frame={22}
                                color={colors.ink2}
                            />
                        </IconTile>
                    }
                    title="Add a habit"
                    body="Check it off once a day."
                    onPress={openNewHabit}
                />
            </View>
        </View>
    )
}
