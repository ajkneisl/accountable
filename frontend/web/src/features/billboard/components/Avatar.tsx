// A member's avatar, as in the app: their profile picture ringed in their
// color, or until they add one (or while it can't load) their initial on it.
// Sized in em, so it scales with the billboard's type like everything else.

import { useState } from "react"
import { avatarUrl, useApi } from "@shared/index"
import { onMemberFill } from "../standings"

export function Avatar({
    userID,
    username,
    avatarVersion,
    color,
    size,
    ring = 0
}: {
    userID: string
    username: string
    /** From the member's API record; absent if they have no picture. */
    avatarVersion?: number | null
    /** Their color, behind the initial or round the picture. */
    color: string
    /** Diameter, in em. */
    size: number
    /** Width of the ring round a picture, in em; 0 for none. */
    ring?: number
}) {
    const api = useApi()
    const src = avatarUrl(api, userID, avatarVersion)
    // The URL that failed, so a new picture gets its own try.
    const [failed, setFailed] = useState<string | null>(null)
    const box = { width: `${size}em`, height: `${size}em`, background: color }

    if (src && failed !== src) {
        const inner = `${size - 2 * ring}em`
        return (
            <span
                className="grid shrink-0 place-items-center rounded-full"
                style={box}
            >
                <img
                    src={src}
                    alt=""
                    onError={() => setFailed(src)}
                    className="rounded-full object-cover"
                    style={{ width: inner, height: inner }}
                />
            </span>
        )
    }

    return (
        <span
            className="grid shrink-0 place-items-center rounded-full font-bold leading-none"
            style={{ ...box, color: onMemberFill(color) }}
        >
            <span style={{ fontSize: `${size * 0.4}em` }}>
                {(username[0] ?? "?").toUpperCase()}
            </span>
        </span>
    )
}
