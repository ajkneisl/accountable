// Account sheet, opened from the avatar at the top right of every tab: who's
// signed in, and Profile, Settings, Integrations and Log Out. A native form
// sheet sized to its content, on the app's solid background (see the (app)
// layout).
//
// Picking a page closes the sheet first and opens the page on the stack
// underneath, rather than stacking it above the sheet.

import { router, type Href } from "expo-router"
import { useAtomValue } from "jotai"
import { Text, View } from "react-native"
import { userAtom, useSignOut } from "../../auth"
import { AccountAvatar } from "../../features/account/accountMenu"
import { confirm } from "../../ui/confirm"
import { Row, Section } from "../../ui/SettingsList"

export default function Account() {
    const user = useAtomValue(userAtom)
    const signOut = useSignOut()

    function go(href: Href) {
        router.back()
        router.push(href)
    }

    async function logOut() {
        const ok = await confirm(
            "Log out?",
            "You'll need to sign in again to see your goals on this device.",
            "Log out",
            true
        )
        if (!ok) return
        router.back()
        await signOut()
    }

    return (
        <View className="gap-5 px-5 pb-6 pt-8">
            <View className="items-center gap-2.5">
                <AccountAvatar size={64} />
                <Text
                    numberOfLines={1}
                    className="text-[20px] font-bold tracking-tight text-ink"
                >
                    {user?.username}
                </Text>
            </View>

            <Section>
                <Row
                    first
                    label="Profile"
                    onPress={() =>
                        user &&
                        go({
                            pathname: "/profile/[id]",
                            params: { id: user.userID }
                        })
                    }
                />
                <Row label="Settings" onPress={() => go("/settings")} />
                <Row
                    label="Integrations"
                    onPress={() =>
                        go({
                            pathname: "/settings",
                            params: { tab: "integrations" }
                        })
                    }
                />
            </Section>

            <Section>
                <Row first label="Log Out" destructive onPress={logOut} />
            </Section>
        </View>
    )
}
