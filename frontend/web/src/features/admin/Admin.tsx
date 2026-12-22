// The moderation queue: reports people filed from the app about someone's
// profile picture, username, bio, comments, photos, captions or updates, and what a
// moderator can do about each. Only
// admins reach it, after a two-factor code; the server checks both too.

import { useEffect, useState } from "react"
import { useAtomValue } from "jotai"
import { Link } from "react-router-dom"
import {
    ApiError,
    type AdminReport,
    type ReportAction,
    type ReportResolution,
    avatarUrl,
    deleteUserAsAdmin,
    getReportPicture,
    listReports,
    resolveReport,
    useApi
} from "@shared/index"
import { useSignOut, userAtom } from "../../auth"
import { LogoLink } from "../common/primitives"
import { FormErrors, errorMessages, inputClass } from "../auth/AuthCard"
import { FeedbackQueue } from "./FeedbackQueue"
import { MfaGate } from "./MfaGate"
import { Overview } from "./Overview"
import { ago } from "./format"

type Section = "overview" | "reports" | "feedback"

const SECTION_LABEL: Record<Section, string> = {
    overview: "Overview",
    reports: "Reports",
    feedback: "Feedback"
}

/** The server refused an admin request: the session's two-factor code has run out. */
const lostAccess = (err: unknown) =>
    err instanceof ApiError && err.status === 403

type View = "open" | "resolved"

const RESOLUTION_LABEL: Record<ReportResolution, string> = {
    DISMISSED: "Dismissed",
    PICTURE_REMOVED: "Picture removed",
    USERNAME_RESET: "Username reset",
    BIO_CLEARED: "Bio cleared",
    COMMENT_DELETED: "Comment deleted",
    PHOTO_REMOVED: "Photo removed",
    POST_DELETED: "Update deleted",
    CAPTION_REMOVED: "Caption removed"
}

const REASON_LABEL: Record<AdminReport["reason"], string> = {
    AVATAR: "Profile picture",
    USERNAME: "Username",
    BIO: "Bio",
    COMMENT: "Comment",
    WORKOUT_PHOTO: "Workout photo",
    POST: "Update",
    CAPTION: "Workout caption"
}

/** What a report's take-down does, by what was reported. */
const TAKE_DOWN: Record<
    AdminReport["reason"],
    { action: ReportAction; label: string; noun: string }
> = {
    AVATAR: {
        action: "REMOVE_PICTURE",
        label: "Remove picture",
        noun: "picture"
    },
    USERNAME: {
        action: "RESET_USERNAME",
        label: "Reset username",
        noun: "username"
    },
    BIO: { action: "CLEAR_BIO", label: "Clear bio", noun: "bio" },
    COMMENT: {
        action: "DELETE_COMMENT",
        label: "Delete comment",
        noun: "comment"
    },
    WORKOUT_PHOTO: {
        action: "REMOVE_PHOTO",
        label: "Remove photo",
        noun: "photo"
    },
    POST: {
        action: "DELETE_POST",
        label: "Delete update",
        noun: "update"
    },
    CAPTION: {
        action: "REMOVE_CAPTION",
        label: "Remove caption",
        noun: "caption"
    }
}

/** A comment, photo or update is deleted rather than changed; the rest can be replaced since. */
const GOES_AWAY: AdminReport["reason"][] = ["COMMENT", "WORKOUT_PHOTO", "POST"]

/** The picture kept when it was reported; it's behind auth, so it's fetched rather than linked. */
function KeptPicture({
    reportID,
    what = "profile picture",
    index = 0
}: {
    reportID: string
    what?: string
    /** Which of an update's photos. */
    index?: number
}) {
    const api = useApi()
    const [src, setSrc] = useState<string | null>(null)
    const [missing, setMissing] = useState(false)

    useEffect(() => {
        let url: string | null = null
        let cancelled = false
        getReportPicture(api, reportID, index).then(
            (blob) => {
                if (cancelled) return
                url = URL.createObjectURL(blob)
                setSrc(url)
            },
            () => {
                if (!cancelled) setMissing(true)
            }
        )
        return () => {
            cancelled = true
            if (url) URL.revokeObjectURL(url)
        }
    }, [api, reportID, index])

    if (missing)
        return (
            <div className="flex size-32 items-center justify-center rounded-[14px] bg-bg-sunken p-3 text-center text-xs text-ink-3">
                No copy was kept
            </div>
        )
    return src ? (
        <img
            src={src}
            alt={`Reported ${what}`}
            className="size-32 rounded-[14px] object-cover"
        />
    ) : (
        <div className="size-32 animate-pulse rounded-[14px] bg-bg-sunken" />
    )
}

/**
 * Reports about the same picture, name or bio, in the order they came in. They're
 * answered together (the server closes them all), so they share one card.
 */
function groupReports(reports: AdminReport[]): AdminReport[][] {
    const groups = new Map<string, AdminReport[]>()
    for (const r of reports) {
        // A photo, caption or update report doesn't say which one, so each
        // stands alone; the server still closes every report about it together.
        const what =
            r.reason === "AVATAR"
                ? r.reportedAvatarVersion
                : r.reason === "BIO"
                  ? r.reportedBio
                  : r.reason === "COMMENT"
                    ? // Text alone can't tell apart comments that are only photos.
                      r.reportedPhotoCount
                        ? r.id
                        : r.reportedComment
                    : r.reason === "WORKOUT_PHOTO" ||
                        r.reason === "POST" ||
                        r.reason === "CAPTION"
                      ? r.id
                      : r.reportedUsername
        const key = `${r.reported.userID}:${r.reason}:${what}:${r.resolution ?? ""}`
        const group = groups.get(key)
        if (group) group.push(r)
        else groups.set(key, [r])
    }
    return [...groups.values()].map((g) =>
        [...g].sort((a, b) => a.createdAt - b.createdAt)
    )
}

function ReportCard({
    group,
    onChanged,
    onLostAccess
}: {
    group: AdminReport[]
    onChanged: () => void
    onLostAccess: () => void
}) {
    const report = group[0]
    const notes = group.filter((r) => r.details)
    const api = useApi()
    const [busy, setBusy] = useState(false)
    const [errors, setErrors] = useState<string[]>([])
    const [confirmingDelete, setConfirmingDelete] = useState(false)
    const [typed, setTyped] = useState("")

    const isPicture =
        report.reason === "AVATAR" || report.reason === "WORKOUT_PHOTO"
    const reportedText =
        report.reason === "COMMENT"
            ? report.reportedComment
            : report.reportedPostText
    const takeDown = TAKE_DOWN[report.reason]
    const open = report.resolution == null
    const current = report.reported
    const currentPicture = avatarUrl(api, current.userID, current.avatarVersion)

    async function run(task: () => Promise<void>) {
        setErrors([])
        setBusy(true)
        try {
            await task()
            onChanged()
        } catch (err) {
            if (lostAccess(err)) onLostAccess()
            else setErrors(errorMessages(err))
        } finally {
            setBusy(false)
        }
    }

    function act(action: ReportAction) {
        if (
            action === "REMOVE_PICTURE" &&
            !confirm(`Remove ${current.username}'s profile picture?`)
        )
            return
        if (
            action === "RESET_USERNAME" &&
            !confirm(
                `Replace the username "${current.username}" with a generated one?`
            )
        )
            return
        if (
            action === "CLEAR_BIO" &&
            !confirm(`Clear ${current.username}'s bio?`)
        )
            return
        if (
            action === "DELETE_COMMENT" &&
            !confirm(`Delete ${current.username}'s comment?`)
        )
            return
        if (
            action === "REMOVE_PHOTO" &&
            !confirm(`Remove ${current.username}'s workout photo?`)
        )
            return
        if (
            action === "REMOVE_CAPTION" &&
            !confirm(`Remove ${current.username}'s workout caption?`)
        )
            return
        if (
            action === "DELETE_POST" &&
            !confirm(`Delete ${current.username}'s update, photos and all?`)
        )
            return
        void run(() => resolveReport(api, report.id, action))
    }

    return (
        <article className="card flex flex-col gap-4 p-6">
            <div className="flex flex-wrap items-center gap-2 text-[13px]">
                <span className="chip">{REASON_LABEL[report.reason]}</span>
                {!open && report.resolution && (
                    <span
                        className={`chip ${report.resolution === "DISMISSED" ? "" : "!bg-lime-soft !text-lime-ink"}`}
                    >
                        {RESOLUTION_LABEL[report.resolution]}
                    </span>
                )}
                <span className="text-ink-3">
                    Reported by{" "}
                    <span className="text-ink-2">
                        {group.map((r) => r.reporter.username).join(", ")}
                    </span>{" "}
                    · {ago(report.createdAt)}
                </span>
                {!open && report.resolvedAt != null && (
                    <span className="text-ink-3">
                        · Resolved by {report.resolvedBy ?? "a deleted admin"}{" "}
                        {ago(report.resolvedAt)}
                    </span>
                )}
            </div>

            <div className="flex flex-wrap items-start gap-6">
                {report.reason === "POST" || report.reason === "COMMENT" ? (
                    <div className="flex max-w-[560px] flex-col gap-1.5">
                        {reportedText ? (
                            <p className="m-0 whitespace-pre-wrap rounded-[10px] bg-bg-sunken px-4 py-3 text-[15px]">
                                {reportedText}
                            </p>
                        ) : null}
                        {(report.reportedPhotoCount ?? 0) > 0 && (
                            <div className="flex flex-wrap gap-2">
                                {Array.from(
                                    { length: report.reportedPhotoCount ?? 0 },
                                    (_, i) => (
                                        <KeptPicture
                                            key={i}
                                            reportID={report.id}
                                            index={i}
                                            what={`photo on ${report.reason === "POST" ? "an update" : "a comment"}`}
                                        />
                                    )
                                )}
                            </div>
                        )}
                        <span className="eyebrow">As reported</span>
                    </div>
                ) : isPicture ? (
                    <div className="flex flex-col gap-1.5">
                        <KeptPicture
                            reportID={report.id}
                            what={
                                report.reason === "AVATAR"
                                    ? "profile picture"
                                    : "workout photo"
                            }
                        />
                        <span className="eyebrow">As reported</span>
                    </div>
                ) : report.reason === "BIO" || report.reason === "CAPTION" ? (
                    <div className="flex max-w-[420px] flex-col gap-1.5">
                        <p className="m-0 whitespace-pre-wrap rounded-[10px] bg-bg-sunken px-4 py-3 text-[15px]">
                            {report.reason === "BIO"
                                ? report.reportedBio
                                : report.reportedPostText}
                        </p>
                        <span className="eyebrow">As reported</span>
                    </div>
                ) : (
                    <div className="flex flex-col gap-1.5">
                        <span className="text-[28px] font-bold tracking-[-0.02em]">
                            {report.reportedUsername}
                        </span>
                        <span className="eyebrow">As reported</span>
                    </div>
                )}

                <div className="flex min-w-[200px] flex-1 flex-col gap-1 text-[14px]">
                    <span className="text-ink-3">Account</span>
                    <span className="flex items-center gap-2 font-medium">
                        {currentPicture && (
                            <img
                                src={currentPicture}
                                alt=""
                                className="size-6 rounded-full object-cover"
                            />
                        )}
                        {current.username}
                    </span>
                    <span className="mono text-[11px] text-ink-3">
                        {current.userID}
                    </span>
                </div>
            </div>

            {notes.map((r) => (
                <blockquote
                    key={r.id}
                    className="m-0 rounded-[10px] bg-bg-sunken px-4 py-3 text-[14px] text-ink-2"
                >
                    “{r.details}”
                    {group.length > 1 && (
                        <span className="text-ink-3">
                            {" "}
                            — {r.reporter.username}
                        </span>
                    )}
                </blockquote>
            ))}

            {open && report.changedSince && (
                <p className="m-0 rounded-[10px] bg-coral-soft px-4 py-3 text-[13px] text-coral-ink">
                    {GOES_AWAY.includes(report.reason)
                        ? `The ${takeDown.noun} has already been deleted, so there's nothing to take down. Dismiss this report.`
                        : `They've changed their ${takeDown.noun} since this was reported, so it can't be taken down. Dismiss this report; if the new one is a problem too, someone will need to report it.`}
                </p>
            )}

            {open && (
                <div className="flex flex-wrap items-center gap-2">
                    <button
                        type="button"
                        className="btn btn-primary btn-sm"
                        disabled={busy || report.changedSince}
                        onClick={() => act(takeDown.action)}
                    >
                        {takeDown.label}
                    </button>
                    <button
                        type="button"
                        className="btn btn-line btn-sm"
                        disabled={busy}
                        onClick={() => act("DISMISS")}
                    >
                        Dismiss
                    </button>
                    <button
                        type="button"
                        className="btn btn-ghost btn-sm ml-auto !text-coral-ink"
                        disabled={busy}
                        onClick={() => {
                            setConfirmingDelete((v) => !v)
                            setTyped("")
                        }}
                    >
                        Delete account…
                    </button>
                </div>
            )}

            {open && confirmingDelete && (
                <div className="rounded-[10px] border border-coral p-4">
                    <p className="mb-3 mt-0 text-[13px] text-ink-2">
                        This permanently deletes{" "}
                        <strong>{current.username}</strong>'s account and
                        everything in it, including its reports. It can't be
                        undone. Type their username to confirm.
                    </p>
                    <div className="flex flex-wrap items-start gap-2">
                        <input
                            value={typed}
                            onChange={(e) => setTyped(e.target.value)}
                            placeholder={current.username}
                            aria-label="Username to confirm"
                            className={`${inputClass} !mb-0 max-w-[260px]`}
                        />
                        <button
                            type="button"
                            className="btn btn-sm !bg-coral !text-white"
                            disabled={busy || typed !== current.username}
                            onClick={() =>
                                void run(() =>
                                    deleteUserAsAdmin(api, current.userID)
                                )
                            }
                        >
                            Delete forever
                        </button>
                    </div>
                </div>
            )}

            <FormErrors errors={errors} />
        </article>
    )
}

function Queue({ onLostAccess }: { onLostAccess: () => void }) {
    const api = useApi()
    const [view, setView] = useState<View>("open")
    const [reload, setReload] = useState(0)
    const [state, setState] = useState<{
        key: string
        reports: AdminReport[] | null
        error: string[] | null
    }>({ key: "", reports: null, error: null })

    const key = `${view}:${reload}`
    useEffect(() => {
        let cancelled = false
        listReports(api, view === "resolved").then(
            (reports) => {
                if (!cancelled) setState({ key, reports, error: null })
            },
            (err: unknown) => {
                if (cancelled) return
                if (lostAccess(err)) onLostAccess()
                else setState({ key, reports: null, error: errorMessages(err) })
            }
        )
        return () => {
            cancelled = true
        }
    }, [api, view, key, onLostAccess])

    // Until this view's first load lands, show it as loading rather than the last view's list.
    const loaded = state.key.startsWith(`${view}:`)
    const reports = loaded ? state.reports : null
    const groups = reports ? groupReports(reports) : null

    return (
        <>
            <div className="mb-6 flex items-center gap-2">
                {(["open", "resolved"] as const).map((v) => (
                    <button
                        key={v}
                        type="button"
                        onClick={() => setView(v)}
                        className={`btn btn-sm ${view === v ? "btn-primary" : "btn-line"}`}
                    >
                        {v === "open" ? "Open" : "Resolved"}
                        {v === "open" && view === "open" && groups && (
                            <span className="tab opacity-70">
                                {groups.length}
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
            {reports && reports.length === 0 && (
                <div className="card p-10 text-center text-ink-3">
                    {view === "open"
                        ? "No open reports."
                        : "Nothing has been resolved yet."}
                </div>
            )}
            <div className="flex flex-col gap-4">
                {groups?.map((g) => (
                    <ReportCard
                        key={g[0].id}
                        group={g}
                        onChanged={() => setReload((n) => n + 1)}
                        onLostAccess={onLostAccess}
                    />
                ))}
            </div>
        </>
    )
}

/** The overview and the report queue, once the session has entered a code. */
function AdminHome({ onLostAccess }: { onLostAccess: () => void }) {
    const [section, setSection] = useState<Section>("overview")
    return (
        <>
            <nav className="mb-8 flex gap-6 border-b border-line text-[15px]">
                {(["overview", "reports", "feedback"] as const).map((s) => (
                    <button
                        key={s}
                        type="button"
                        onClick={() => setSection(s)}
                        aria-current={section === s ? "page" : undefined}
                        className={`-mb-px cursor-pointer border-0 border-b-2 bg-transparent px-0 pb-3 font-[inherit] ${
                            section === s
                                ? "border-ink font-semibold text-ink"
                                : "border-transparent text-ink-3"
                        }`}
                    >
                        {SECTION_LABEL[s]}
                    </button>
                ))}
            </nav>
            {section === "overview" ? (
                <Overview
                    onLostAccess={onLostAccess}
                    onOpenReports={() => setSection("reports")}
                />
            ) : section === "feedback" ? (
                <FeedbackQueue onLostAccess={onLostAccess} />
            ) : (
                <>
                    <p className="mb-6 mt-0 max-w-[620px] text-[15px] leading-[1.5] text-ink-2">
                        Reports people have made from the app about someone's
                        profile picture or username. Acting on one closes every
                        report about the same thing.
                    </p>
                    <Queue onLostAccess={onLostAccess} />
                </>
            )}
        </>
    )
}

export default function Admin() {
    const user = useAtomValue(userAtom)
    const signOut = useSignOut()

    return (
        <div className="acc mx-auto w-full max-w-[960px] flex-1 px-6 pb-16 text-[14px] md:px-10">
            <header className="flex items-center justify-between py-6">
                <LogoLink />
                <div className="flex items-center gap-3 text-[13px]">
                    <Link to="/billboard" className="text-ink-3 no-underline">
                        Billboard
                    </Link>
                    <span className="text-ink-3">{user?.username}</span>
                    <button
                        type="button"
                        onClick={signOut}
                        className="btn btn-line btn-sm"
                    >
                        Sign out
                    </button>
                </div>
            </header>

            <div className="pb-8 pt-4">
                <h1 className="display m-0 text-[34px] leading-[1.05] md:text-[44px]">
                    Admin
                </h1>
            </div>

            <MfaGate>
                {(onLostAccess) => <AdminHome onLostAccess={onLostAccess} />}
            </MfaGate>
        </div>
    )
}
