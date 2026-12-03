// Opening someone's profile, from wherever they're shown: a feed card, a
// standings or leaderboard row, a goal board, a competition's member list.

import { router } from "expo-router"

export function openProfile(userID: string) {
    router.push({ pathname: "/profile/[id]", params: { id: userID } })
}
