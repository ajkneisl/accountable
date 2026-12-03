// Comments on feed cards: how a card's comments screen tells the feeds behind
// it what changed, and the menus for a comment or a workout's proof photo.

import { Alert } from "react-native"
import { router } from "expo-router"
import {
    ApiError,
    type ApiConfig,
    deleteComment,
    type FeedComment,
    reportComment,
    reportWorkoutPhoto
} from "@shared/index"
import { confirm } from "../../ui/confirm"
import { type MenuAction, showMenu } from "../../ui/menu"

/** How many of a card's latest comments show under it, as the server sends. */
export const PREVIEW_COMMENTS = 2

/** A card's comments as they now stand. */
export type CommentsChange = {
    postID: string
    comments: FeedComment[]
}

type Listener = (change: CommentsChange) => void
const listeners = new Set<Listener>()

/** Tell every feed showing the card that its comments changed. */
export function commentsChanged(change: CommentsChange) {
    listeners.forEach((listener) => listener(change))
}

/** Hear about comments changing on any card. Returns an unsubscribe. */
export function onCommentsChanged(listener: Listener): () => void {
    listeners.add(listener)
    return () => {
        listeners.delete(listener)
    }
}

/** Open a card's comments, ready to write one if [compose]. */
export function openComments(postID: string, compose = false) {
    router.push({
        pathname: "/post/[id]",
        params: compose ? { id: postID, compose: "1" } : { id: postID }
    })
}

function failed(title: string, err: unknown) {
    Alert.alert(
        title,
        err instanceof ApiError
            ? err.messages.join(", ")
            : "Check your connection and try again."
    )
}

/**
 * The menu for a comment: delete it if it's yours or on your card, and report
 * it if it's someone else's. Nothing opens when there's nothing to do.
 */
export function showCommentMenu(
    api: ApiConfig,
    postID: string,
    comment: FeedComment,
    meID: string | undefined,
    onDeleted: () => void
) {
    const mine = comment.author.userID === meID
    const actions: MenuAction[] = [
        ...(comment.canDelete
            ? [
                  {
                      label: "Delete comment",
                      destructive: true,
                      run: () =>
                          void (async () => {
                              const ok = await confirm(
                                  "Delete this comment?",
                                  mine
                                      ? "It's removed for everyone."
                                      : `${comment.author.username}'s comment is removed for everyone.`,
                                  "Delete",
                                  true
                              )
                              if (!ok) return
                              try {
                                  await deleteComment(api, postID, comment.id)
                                  onDeleted()
                              } catch (err) {
                                  failed("Couldn't delete the comment", err)
                              }
                          })()
                  }
              ]
            : []),
        ...(!mine
            ? [
                  {
                      label: "Report comment",
                      destructive: true,
                      run: () =>
                          void (async () => {
                              const ok = await confirm(
                                  `Report ${comment.author.username}'s comment?`,
                                  `We'll review it and take it down if it breaks the rules. ${comment.author.username} won't know who reported it.`,
                                  "Report",
                                  true
                              )
                              if (!ok) return
                              try {
                                  await reportComment(api, postID, comment.id)
                                  Alert.alert(
                                      "Thanks for reporting",
                                      "We'll take a look."
                                  )
                              } catch (err) {
                                  failed("Couldn't send the report", err)
                              }
                          })()
                  }
              ]
            : [])
    ]
    if (actions.length > 0) showMenu("Comment", actions)
}

/** Ask, then report the proof photo on someone else's workout card. */
export async function reportPhoto(
    api: ApiConfig,
    postID: string,
    username: string
) {
    const ok = await confirm(
        `Report ${username}'s photo?`,
        `We'll review it and take it down if it breaks the rules. ${username} won't know who reported it.`,
        "Report",
        true
    )
    if (!ok) return
    try {
        await reportWorkoutPhoto(api, postID)
        Alert.alert("Thanks for reporting", "We'll take a look.")
    } catch (err) {
        failed("Couldn't send the report", err)
    }
}
