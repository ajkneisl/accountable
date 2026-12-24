// Authenticated area — the native counterpart of web's <RequireAuth> + <AppShell>.
//
// Everything below this layout can assume a signed-in user and a live
// AppDataProvider, so the dashboard payload is fetched once and shared by the
// tabs and the detail screens pushed on top of them.

import { useEffect } from "react"
import { Redirect, Stack } from "expo-router"
import { useAtomValue } from "jotai"
import { useApi } from "@shared/index"
import { isAuthenticatedAtom } from "../../auth"
import { AppDataProvider } from "../../features/common/AppData"
import { CompetitionsWidgetSync } from "../../features/competition/widget/CompetitionsWidgetSync"
import { GoalsWidgetSync } from "../../features/dashboard/widget/GoalsWidgetSync"
import { HabitsProvider } from "../../features/habits/HabitsData"
import { AppleHealthProvider } from "../../features/health/AppleHealthData"
import { registerBackgroundSync } from "../../features/integration/backgroundSync"
import {
    enablePushes,
    useNotificationRouting
} from "../../features/notifications/notifications"
import { ScreenTimeProvider } from "../../features/screenTime/ScreenTimeData"
import { useColors } from "../../theme"
import { SpotlightProvider } from "../../ui/Spotlight"

export default function AppLayout() {
    const api = useApi()
    const authed = useAtomValue(isAuthenticatedAtom)
    const colors = useColors()

    useEffect(() => {
        if (!authed) return
        void registerBackgroundSync()
        // Asks the first time someone signs in; settings can turn them on later.
        void enablePushes(api, true).catch((err) => {
            // Best-effort, but a dev build should say why it didn't work.
            if (__DEV__)
                console.warn("Couldn't turn on push notifications", err)
        })
    }, [api, authed])

    useNotificationRouting()

    // The rankings a competition notification opens, over whatever was showing.
    const rankingsSheet = {
        presentation: "formSheet" as const,
        sheetAllowedDetents: [0.75, 1],
        sheetGrabberVisible: true,
        contentStyle: { backgroundColor: colors.bg }
    }

    if (!authed) return <Redirect href="/welcome" />

    return (
        <AppDataProvider>
            <CompetitionsWidgetSync />
            <GoalsWidgetSync />
            <AppleHealthProvider>
                <ScreenTimeProvider>
                    <HabitsProvider>
                        <SpotlightProvider>
                            <Stack screenOptions={{ headerShown: false }}>
                                <Stack.Screen name="(tabs)" />
                                <Stack.Screen
                                    name="competition/[id]/index"
                                    options={{ presentation: "card" }}
                                />
                                <Stack.Screen name="competition/[id]/settings" />
                                <Stack.Screen name="integrations/[name]" />
                                <Stack.Screen name="profile/[id]" />
                                <Stack.Screen name="post/[id]" />
                                <Stack.Screen name="settings" />
                                <Stack.Screen
                                    name="recap"
                                    options={rankingsSheet}
                                />
                                <Stack.Screen
                                    name="standings"
                                    options={rankingsSheet}
                                />
                                <Stack.Screen
                                    name="account"
                                    options={{
                                        presentation: "formSheet",
                                        sheetAllowedDetents: "fitToContents",
                                        sheetGrabberVisible: true,
                                        // Solid, like the app's other sheets.
                                        contentStyle: {
                                            backgroundColor: colors.bg
                                        }
                                    }}
                                />
                            </Stack>
                        </SpotlightProvider>
                    </HabitsProvider>
                </ScreenTimeProvider>
            </AppleHealthProvider>
        </AppDataProvider>
    )
}
