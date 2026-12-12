// Updates people write themselves: how deleting one tells every feed showing
// it, the menu on your own, and reporting someone else's.

import { Alert } from "react-native"
import {
    ApiError,
    type ApiConfig,
    deleteStatus,
    reportStatus
} from "@shared/index"
import { confirm } from "../../ui/confirm"
import { showMenu } from "../../ui/menu"
import { type ReportTarget, reportActions } from "../moderation/report"

type Listener = (postID: string) => void
const listeners = new Set<Listener>()

/** Hear about any written update being deleted. Returns an unsubscribe. */
export function onStatusDeleted(listener: Listener): () => void {
    listeners.add(listener)
    return () => {
        listeners.delete(listener)
    }
}

/** The menu for one of your own written updates: delete it. */
export function showStatusMenu(api: ApiConfig, postID: string) {
    showMenu("Your update", [
        {
            label: "Delete update",
            destructive: true,
            run: () => void remove(api, postID)
        }
    ])
}

/**
 * The menu for someone else's written update: report it, or them for their
 * picture or name.
 */
export function showOthersStatusMenu(
    api: ApiConfig,
    postID: string,
    actor: ReportTarget
) {
    showMenu(actor.username, [
        {
            label: "Report update",
            destructive: true,
            run: () => void reportUpdate(api, postID, actor.username)
        },
        ...reportActions(api, actor)
    ])
}

/** Ask, then report someone else's written update. */
export async function reportUpdate(
    api: ApiConfig,
    postID: string,
    username: string
) {
    const ok = await confirm(
        `Report ${username}'s update?`,
        `We'll review it and take it down if it breaks the rules. ${username} won't know who reported it.`,
        "Report",
        true
    )
    if (!ok) return
    try {
        await reportStatus(api, postID)
        Alert.alert("Thanks for reporting", "We'll take a look.")
    } catch (err) {
        Alert.alert(
            "Couldn't send the report",
            err instanceof ApiError
                ? err.messages.join(", ")
                : "Check your connection and try again."
        )
    }
}

async function remove(api: ApiConfig, postID: string) {
    const ok = await confirm(
        "Delete this update?",
        "It's removed for everyone, along with its likes and comments.",
        "Delete",
        true
    )
    if (!ok) return
    try {
        await deleteStatus(api, postID)
        listeners.forEach((listener) => listener(postID))
    } catch (err) {
        Alert.alert(
            "Couldn't delete the update",
            err instanceof ApiError
                ? err.messages.join(", ")
                : "Check your connection and try again."
        )
    }
}
