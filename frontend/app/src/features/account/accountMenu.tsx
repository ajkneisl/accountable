// The signed-in user's avatar, as the account button and sheet show it.

import { useAtomValue } from "jotai"
import { userAtom } from "../../auth"
import { onFill } from "../../theme"
import { Avatar } from "../../ui/Avatar"
import { useHabitPalette } from "../habits/grid"

/** Diameter of the avatar inside the 40pt glass circle, leaving a rim of glass. */
export const ACCOUNT_AVATAR_SIZE = 32

/** The signed-in user's avatar, [size] across. */
export function AccountAvatar({
    size = ACCOUNT_AVATAR_SIZE
}: {
    size?: number
}) {
    const user = useAtomValue(userAtom)
    // A user signed in before colors existed has none until the next refresh.
    const palette = useHabitPalette()[user?.color ?? "LIME"]
    return (
        <Avatar
            userID={user?.userID ?? ""}
            username={user?.username ?? "?"}
            avatarVersion={user?.avatarVersion}
            fill={palette.fill}
            onFill={palette.dark ? onFill.dark : onFill.light}
            size={size}
        />
    )
}
