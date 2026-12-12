// Top-right account button on every tab: the user's avatar in the round
// Liquid Glass button (the flat card circle before iOS 26). It opens the
// account sheet (app/(app)/account.tsx): Profile, Settings, Integrations and
// Log Out.

import { router } from "expo-router"
import { CircleButton } from "../../ui/CircleButton"
import { AccountAvatar } from "./accountMenu"

export function AccountButton() {
    return (
        <CircleButton label="Account" onPress={() => router.push("/account")}>
            {() => <AccountAvatar />}
        </CircleButton>
    )
}
