// Stands in for the empty feed until it's dismissed: says what the feed is and
// what competitors see on it, and turns the details off right here.

import { type ReactNode, useEffect, useState } from "react"
import { Text, View } from "react-native"
import { useAtom } from "jotai"
import * as SecureStore from "expo-secure-store"
import { updateFeedDetails, useApi } from "@shared/index"
import { userAtom } from "../../auth"
import { Button, Eyebrow } from "../../ui/primitives"

const SEEN_KEY = "accountable_feed_intro_seen"

/** The intro while it's unseen, `fallback` once it has been dismissed. */
export function FeedIntroCard({ fallback }: { fallback: ReactNode }) {
    const api = useApi()
    const [user, setUser] = useAtom(userAtom)
    // null until SecureStore answers, so neither one flashes first.
    const [show, setShow] = useState<boolean | null>(null)
    const [busy, setBusy] = useState(false)
    const [error, setError] = useState(false)

    useEffect(() => {
        let cancelled = false
        SecureStore.getItemAsync(SEEN_KEY)
            .then((seen) => {
                if (!cancelled) setShow(!seen)
            })
            .catch(() => {
                // Can't tell, so don't risk showing it every launch.
                if (!cancelled) setShow(false)
            })
        return () => {
            cancelled = true
        }
    }, [])

    if (show === null) return null
    if (!show || !user) return <>{fallback}</>

    function dismiss() {
        setShow(false)
        void SecureStore.setItemAsync(SEEN_KEY, "1").catch(() => {})
    }

    async function turnOffDetails() {
        if (!user) return
        setBusy(true)
        setError(false)
        try {
            await updateFeedDetails(api, false)
            setUser({ ...user, feedDetails: false })
            dismiss()
        } catch {
            setError(true)
        } finally {
            setBusy(false)
        }
    }

    return (
        <View className="gap-3 rounded-lg border border-dashed border-line bg-bg-sunken/50 px-5 py-6">
            <Eyebrow>Your feed</Eyebrow>
            <Text className="text-[15px] leading-[21px] text-ink">
                When you or someone in your competitions gets something done, it
                shows up here for everyone in them to see and like.
            </Text>
            <Text className="text-[13px] leading-[18px] text-ink-3">
                {user.feedDetails
                    ? "For the sources you compete on, that includes details like repo names, LeetCode problems and workouts. Turn them off to share totals only. Your other goals and habits stay private."
                    : "Your details are off, so others only see your totals. Your other goals and habits stay private."}
            </Text>
            {error && (
                <Text className="text-[13px] text-coral-ink">
                    Couldn't turn off details. Try again, or use Settings.
                </Text>
            )}
            <View className="flex-row gap-2">
                <Button label="Got it" size="sm" onPress={dismiss} />
                {user.feedDetails && (
                    <Button
                        label="Turn off details"
                        variant="line"
                        size="sm"
                        busy={busy}
                        onPress={() => void turnOffDetails()}
                    />
                )}
            </View>
        </View>
    )
}
