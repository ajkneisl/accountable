// Feedback people sent from the app, newest first: bugs, ideas and anything
// else, with the app version and platform each came from. Archiving files one
// away as dealt with; it can be brought back from the archive.

import { useEffect, useState } from "react"
import {
    ApiError,
    type AdminFeedback,
    type FeedbackKind,
    archiveFeedback,
    avatarUrl,
    listFeedback,
    useApi
} from "@shared/index"
import { FormErrors, errorMessages } from "../auth/AuthCard"
import { ago } from "./format"

type View = "open" | "archived"

const KIND_LABEL: Record<FeedbackKind, string> = {
    BUG: "Bug",
    IDEA: "Idea",
    OTHER: "Other"
}

const PLATFORM_LABEL: Record<string, string> = {
    ios: "iOS",
    android: "Android",
    web: "Web"
}

/** The server refused an admin request: the session's two-factor code has run out. */
const lostAccess = (err: unknown) =>
    err instanceof ApiError && err.status === 403

function FeedbackCard({
    item,
    onChanged,
    onLostAccess
}: {
    item: AdminFeedback
    onChanged: () => void
    onLostAccess: () => void
}) {
    const api = useApi()
    const [busy, setBusy] = useState(false)
    const [errors, setErrors] = useState<string[]>([])
    const archived = item.archivedAt != null
    const picture = avatarUrl(api, item.from.userID, item.from.avatarVersion)
    const from = [
        item.platform ? (PLATFORM_LABEL[item.platform] ?? item.platform) : null,
        item.appVersion
    ]
        .filter(Boolean)
        .join(" ")

    async function toggle() {
        setErrors([])
        setBusy(true)
        try {
            await archiveFeedback(api, item.id, !archived)
            onChanged()
        } catch (err) {
            if (lostAccess(err)) onLostAccess()
            else setErrors(errorMessages(err))
        } finally {
            setBusy(false)
        }
    }

    return (
        <article className="card flex flex-col gap-4 p-6">
            <div className="flex flex-wrap items-center gap-2 text-[13px]">
                <span
                    className={`chip ${item.kind === "BUG" ? "!bg-coral-soft !text-coral-ink" : item.kind === "IDEA" ? "!bg-lime-soft !text-lime-ink" : ""}`}
                >
                    {KIND_LABEL[item.kind]}
                </span>
                <span className="flex items-center gap-1.5 text-ink-3">
                    {picture && (
                        <img
                            src={picture}
                            alt=""
                            className="h-5 w-5 rounded-full object-cover"
                        />
                    )}
                    <span className="text-ink-2">{item.from.username}</span>·{" "}
                    {ago(item.createdAt)}
                    {from && <> · {from}</>}
                </span>
                {archived && item.archivedAt != null && (
                    <span className="text-ink-3">
                        · Archived by {item.archivedBy ?? "a deleted admin"}{" "}
                        {ago(item.archivedAt)}
                    </span>
                )}
            </div>

            <p className="m-0 whitespace-pre-wrap text-[15px] leading-[1.55] text-ink">
                {item.message}
            </p>

            <FormErrors errors={errors} />

            <div className="flex gap-2">
                <button
                    type="button"
                    disabled={busy}
                    onClick={() => void toggle()}
                    className="btn btn-line btn-sm"
                >
                    {archived ? "Move back to open" : "Archive"}
                </button>
            </div>
        </article>
    )
}

export function FeedbackQueue({ onLostAccess }: { onLostAccess: () => void }) {
    const api = useApi()
    const [view, setView] = useState<View>("open")
    const [reload, setReload] = useState(0)
    const [state, setState] = useState<{
        key: string
        items: AdminFeedback[] | null
        error: string[] | null
    }>({ key: "", items: null, error: null })

    const key = `${view}:${reload}`
    useEffect(() => {
        let cancelled = false
        listFeedback(api, view === "archived").then(
            (items) => {
                if (!cancelled) setState({ key, items, error: null })
            },
            (err: unknown) => {
                if (cancelled) return
                if (lostAccess(err)) onLostAccess()
                else setState({ key, items: null, error: errorMessages(err) })
            }
        )
        return () => {
            cancelled = true
        }
    }, [api, view, key, onLostAccess])

    // Until this view's first load lands, show it as loading rather than the last view's list.
    const loaded = state.key.startsWith(`${view}:`)
    const items = loaded ? state.items : null

    return (
        <>
            <p className="mb-6 mt-0 max-w-[620px] text-[15px] leading-[1.5] text-ink-2">
                Feedback people have sent from the app. Each one is also emailed
                to the admins as it arrives.
            </p>
            <div className="mb-6 flex items-center gap-2">
                {(["open", "archived"] as const).map((v) => (
                    <button
                        key={v}
                        type="button"
                        onClick={() => setView(v)}
                        className={`btn btn-sm ${view === v ? "btn-primary" : "btn-line"}`}
                    >
                        {v === "open" ? "Open" : "Archived"}
                        {v === "open" && view === "open" && items && (
                            <span className="tab opacity-70">
                                {items.length}
                            </span>
                        )}
                    </button>
                ))}
                <button
                    type="button"
                    onClick={() => setReload((n) => n + 1)}
                    className="btn btn-ghost btn-sm ml-auto"
                >
                    Refresh
                </button>
            </div>

            {loaded && state.error && <FormErrors errors={state.error} />}
            {!loaded && <p className="text-ink-3">Loading…</p>}
            {items && items.length === 0 && (
                <div className="card p-10 text-center text-ink-3">
                    {view === "open"
                        ? "No open feedback."
                        : "Nothing has been archived yet."}
                </div>
            )}
            <div className="flex flex-col gap-4">
                {items?.map((item) => (
                    <FeedbackCard
                        key={item.id}
                        item={item}
                        onChanged={() => setReload((n) => n + 1)}
                        onLostAccess={onLostAccess}
                    />
                ))}
            </div>
        </>
    )
}
