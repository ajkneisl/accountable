// The feed's posts and paging. Hearts apply straight away and roll back if the
// server refuses, so tapping one never waits on the network. Given an actor,
// it's just that person's updates, for their profile.

import { useCallback, useEffect, useRef, useState } from "react"
import {
    type FeedPost,
    getFeed,
    likeFeedPost,
    unlikeFeedPost,
    useApi
} from "@shared/index"
import { onCommentsChanged, PREVIEW_COMMENTS } from "./comments"
import { onStatusDeleted } from "./status"

export function useFeed(actor?: string) {
    const api = useApi()
    const [posts, setPosts] = useState<FeedPost[] | null>(null)
    const [nextCursor, setNextCursor] = useState<string | null>(null)
    const [loadingMore, setLoadingMore] = useState(false)
    const [error, setError] = useState<string | null>(null)
    // Only the latest reload may land, so a slow response can't undo a newer one.
    const latest = useRef(0)
    // A server from before `actor` sends the whole feed, so it's narrowed here too.
    const only = useCallback(
        (list: FeedPost[]) =>
            actor ? list.filter((p) => p.actor.userID === actor) : list,
        [actor]
    )

    const reload = useCallback(async () => {
        const request = ++latest.current
        try {
            const page = await getFeed(api, undefined, actor)
            if (request !== latest.current) return
            setPosts(only(page.posts))
            setNextCursor(page.nextCursor)
            setError(null)
        } catch (err) {
            if (request !== latest.current) return
            setError(err instanceof Error ? err.message : "failed to load")
        }
    }, [api, actor, only])

    const loadMore = useCallback(async () => {
        if (!nextCursor || loadingMore) return
        const request = latest.current
        setLoadingMore(true)
        try {
            const page = await getFeed(api, nextCursor, actor)
            if (request !== latest.current) return
            // A card that rose between pages could appear in both.
            setPosts((prev) => {
                const seen = new Set(prev?.map((p) => p.id))
                return [
                    ...(prev ?? []),
                    ...only(page.posts).filter((p) => !seen.has(p.id))
                ]
            })
            setNextCursor(page.nextCursor)
        } catch {
            // The button stays, so they can try again.
        } finally {
            setLoadingMore(false)
        }
    }, [api, actor, only, nextCursor, loadingMore])

    // Comments written or deleted on a card's comments screen show here too.
    useEffect(
        () =>
            onCommentsChanged(({ postID, comments }) =>
                setPosts(
                    (prev) =>
                        prev?.map((p) =>
                            p.id === postID
                                ? {
                                      ...p,
                                      commentCount: comments.length,
                                      comments:
                                          comments.slice(-PREVIEW_COMMENTS)
                                  }
                                : p
                        ) ?? prev
                )
            ),
        []
    )

    // A written update deleted anywhere leaves every list it's in.
    useEffect(
        () =>
            onStatusDeleted((postID) =>
                setPosts((prev) => prev?.filter((p) => p.id !== postID) ?? prev)
            ),
        []
    )

    /** Put a card just posted at the top, without waiting on a reload. */
    const prepend = useCallback(
        (post: FeedPost) =>
            setPosts((prev) => [
                post,
                ...(prev ?? []).filter((p) => p.id !== post.id)
            ]),
        []
    )

    const toggleLike = useCallback(
        async (post: FeedPost) => {
            const patch = (id: string, change: Partial<FeedPost>) =>
                setPosts(
                    (prev) =>
                        prev?.map((p) =>
                            p.id === id ? { ...p, ...change } : p
                        ) ?? prev
                )
            const liked = !post.likedByMe
            patch(post.id, {
                likedByMe: liked,
                likeCount: post.likeCount + (liked ? 1 : -1)
            })
            try {
                const result = await (liked ? likeFeedPost : unlikeFeedPost)(
                    api,
                    post.id
                )
                patch(post.id, result)
            } catch {
                patch(post.id, {
                    likedByMe: post.likedByMe,
                    likeCount: post.likeCount
                })
            }
        },
        [api]
    )

    return {
        /** Null until the first load finishes; the caller decides when to [reload]. */
        posts,
        hasMore: nextCursor !== null,
        loadingMore,
        error,
        reload,
        loadMore,
        prepend,
        toggleLike
    }
}
