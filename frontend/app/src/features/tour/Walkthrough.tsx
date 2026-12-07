// The walkthrough: a spotlight tour of Home, its buttons and the tabs, for
// someone new. It starts by itself the first time a new account reaches Home,
// and Settings can play it again.
//
// It's built from where the person is: steps say what they've already set up,
// the workout button only gets a stop if it's showing, and the last step
// offers whatever they still haven't done (connect an app, set a goal, start
// a competition).

import { useCallback, useEffect, useRef } from "react"
import { Text, View } from "react-native"
import { router } from "expo-router"
import { useAtomValue } from "jotai"
import * as SecureStore from "expo-secure-store"
import { userAtom } from "../../auth"
import { type SpotlightStep, useSpotlight } from "../../ui/Spotlight"
import { Button, Card, Eyebrow } from "../../ui/primitives"
import { useAppData } from "../common/AppData"
import { useHabits } from "../habits/HabitsData"
import { useAppleHealth } from "../health/AppleHealthData"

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
                  title: "Start with an app",
                  body: "Connect one of the apps you already use, and set a goal on it. Your progress fills in from there.",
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
                    title: "Now, a goal",
                    body: "Your apps are connected. Give yourself something to aim for this week.",
                    action: { label: "Set a goal", run: openNewGoal }
                }
              : competitions === 0
                ? {
                      title: "Bring some friends",
                      body: "Goals get done when friends are watching. Start a competition and invite them with a code.",
                      action: {
                          label: "Start a competition",
                          run: () => router.navigate("/competitions")
                      }
                  }
                : {
                      title: "You're all set",
                      body: "Everything's in place. Go get today done."
                  }

        return [
            {
                title: user ? `Welcome, ${user.username}` : "Welcome",
                body: "Beacc tracks your goals from the apps you already use and shares the wins with friends. Here's the 30-second tour."
            },
            {
                target: TOUR.settings,
                shape: "circle",
                title: "Connect your apps",
                body: connected
                    ? "Your connected apps live behind the gear. Add more, or choose what friends see."
                    : "GitHub, LeetCode, Chess.com, Apple Health and more live behind the gear. Connect one and your progress fills in by itself."
            },
            {
                target: TOUR.sync,
                shape: "circle",
                title: "Sync anytime",
                body: "Progress syncs on its own through the day. Tap here to pull in the latest right now."
            },
            {
                target: TOUR.workout,
                shape: "circle",
                title: "Log a workout",
                body: "Trained without your watch? Log it here, with a photo as proof."
            },
            {
                target: TOUR.goalsTab,
                shape: "circle",
                title: "Set goals",
                body:
                    goals === 0
                        ? "Pick a target, like 5 commits a week or 8,000 steps a day, and watch it tick up as your apps sync."
                        : `You have ${plural(goals, "goal")}. They tick up by themselves as your apps sync.`
            },
            {
                target: TOUR.habitsTab,
                shape: "circle",
                title: "Build habits",
                body:
                    habitCount === 0
                        ? "For what no app can see, like reading or stretching. Check them off each day to keep the streak alive."
                        : `${plural(habitCount, "habit")} so far. Check them off each day to keep the streak alive.`
            },
            {
                target: TOUR.competitionsTab,
                shape: "circle",
                title: "Compete with friends",
                body:
                    competitions === 0
                        ? "Start a competition or join one with a code. You'll see each other's progress, and can cheer it on."
                        : `You're in ${plural(competitions, "competition")}. The standings live here.`
            },
            {
                target: TOUR.homeTab,
                shape: "circle",
                title: "Your day at a glance",
                body: "Home has today's goals up top, and what everyone got done below."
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

/** On Home while there's nothing to show yet: the tour again, or straight to a goal. */
export function GetStartedCard() {
    const { start, running } = useWalkthrough()
    const { openNewGoal } = useAppData()
    // Hidden while the tour runs, so it doesn't sit under the spotlight.
    if (running) return null
    return (
        <Card className="gap-3 p-5">
            <Eyebrow>Get started</Eyebrow>
            <Text className="text-[15px] leading-[21px] text-ink">
                Set a goal and it fills in from the apps you already use. New
                here? The tour shows you around in 30 seconds.
            </Text>
            <View className="flex-row gap-2">
                <Button label="Set a goal" size="sm" onPress={openNewGoal} />
                <Button
                    label="Take the tour"
                    variant="line"
                    size="sm"
                    onPress={start}
                />
            </View>
        </Card>
    )
}
