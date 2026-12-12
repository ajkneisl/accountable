// Which competitions' goals are rolled up on the Goals tab, remembered across
// launches the same way the appearance setting is. Only the user's own choices
// are stored; a competition they haven't touched follows the default.

import { useCallback, useEffect, useState } from "react"
import * as SecureStore from "expo-secure-store"

const ROLLED_UP_KEY = "accountable_rolled_up_competitions"

/** Competition ID → rolled up (true) or open (false), as the user left it. */
type Choices = Record<string, boolean>

function parse(saved: string | null): Choices {
    const value: unknown = saved ? JSON.parse(saved) : {}
    // An older build saved just the rolled-up IDs.
    if (Array.isArray(value)) {
        return Object.fromEntries(
            value.filter((id) => typeof id === "string").map((id) => [id, true])
        )
    }
    if (value && typeof value === "object") {
        return Object.fromEntries(
            Object.entries(value).filter(([, v]) => typeof v === "boolean")
        ) as Choices
    }
    return {}
}

/**
 * Whether a competition's goals are rolled up, and a toggle that remembers the
 * change. One the user hasn't toggled is rolled up when [byDefault] is.
 */
export function useRolledUp(
    byDefault: boolean
): [(id: string) => boolean, (id: string) => void] {
    const [choices, setChoices] = useState<Choices>({})

    useEffect(() => {
        SecureStore.getItemAsync(ROLLED_UP_KEY)
            .then((saved) => setChoices(parse(saved)))
            .catch(() => {})
    }, [])

    const isRolledUp = useCallback(
        (id: string) => choices[id] ?? byDefault,
        [choices, byDefault]
    )

    const toggle = useCallback(
        (id: string) => {
            setChoices((prev) => {
                const next = { ...prev, [id]: !(prev[id] ?? byDefault) }
                SecureStore.setItemAsync(
                    ROLLED_UP_KEY,
                    JSON.stringify(next)
                ).catch(() => {})
                return next
            })
        },
        [byDefault]
    )

    return [isRolledUp, toggle]
}
