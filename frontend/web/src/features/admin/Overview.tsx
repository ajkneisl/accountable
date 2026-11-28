// The admin overview: headline numbers about people and what they've made,
// which integrations and phones they use, and who's been around lately.

import { useEffect, useState, type ReactNode } from "react"
import {
    ApiError,
    type AdminStats,
    type CountEntry,
    avatarUrl,
    getAdminStats,
    useApi
} from "@shared/index"
import { FormErrors, errorMessages } from "../auth/AuthCard"
import { integrationVisual } from "../billboard/format"
import { ago, count, percent } from "./format"

const PLATFORM_LABEL: Record<string, string> = {
    IOS: "iPhone",
    ANDROID: "Android"
}

/** One headline number: a label, the value, and an optional line of context. */
function StatTile({
    label,
    value,
    note,
    onClick
}: {
    label: string
    value: number
    note?: string
    onClick?: () => void
}) {
    const body = (
        <>
            <span className="text-[13px] text-ink-3">{label}</span>
            <span className="tab text-[30px] font-semibold leading-none tracking-[-0.02em] text-ink">
                {count(value)}
            </span>
            <span className="min-h-[18px] text-[12px] text-ink-3">
                {note ?? ""}
            </span>
        </>
    )
    const cls = "card flex flex-col gap-2 p-5 text-left"
    return onClick ? (
        <button
            type="button"
            onClick={onClick}
            className={`${cls} cursor-pointer font-[inherit] hover:border-line`}
        >
            {body}
        </button>
    ) : (
        <div className={cls}>{body}</div>
    )
}

function Section({ title, children }: { title: string; children: ReactNode }) {
    return (
        <section className="flex flex-col gap-3">
            <h2 className="eyebrow m-0">{title}</h2>
            {children}
        </section>
    )
}

/**
 * People per name, each as a share of everyone: a name, a bar and a figure
 * per row, the bars on one baseline so they compare. One hue; the figures are
 * printed, so the list reads without the bars too.
 */
function MeterList({
    title,
    entries,
    total,
    label,
    empty
}: {
    title: string
    entries: CountEntry[]
    total: number
    label: (name: string) => string
    empty: string
}) {
    return (
        <div className="card flex flex-col gap-4 p-5">
            <h3 className="m-0 text-[15px] font-semibold">{title}</h3>
            {entries.length === 0 ? (
                <p className="m-0 text-[13px] text-ink-3">{empty}</p>
            ) : (
                <ul className="m-0 flex list-none flex-col gap-3 p-0">
                    {entries.map((e) => {
                        const share = total > 0 ? e.count / total : 0
                        return (
                            <li
                                key={e.name}
                                className="grid grid-cols-[110px_1fr_auto] items-center gap-3 text-[13px]"
                                title={`${label(e.name)}: ${e.count} of ${total} people (${percent(e.count, total)})`}
                            >
                                <span className="truncate text-ink-2">
                                    {label(e.name)}
                                </span>
                                <span className="h-2 rounded-full bg-bg-sunken">
                                    <span
                                        className="block h-2 rounded-full bg-indigo"
                                        style={{
                                            width: `${Math.max(share * 100, e.count > 0 ? 2 : 0)}%`
                                        }}
                                    />
                                </span>
                                <span className="tab w-[76px] text-right text-ink-2">
                                    {count(e.count)}{" "}
                                    <span className="text-ink-3">
                                        · {percent(e.count, total)}
                                    </span>
                                </span>
                            </li>
                        )
                    })}
                </ul>
            )}
        </div>
    )
}

export function Overview({
    onLostAccess,
    onOpenReports
}: {
    onLostAccess: () => void
    onOpenReports: () => void
}) {
    const api = useApi()
    const [reload, setReload] = useState(0)
    const [stats, setStats] = useState<AdminStats | null>(null)
    const [errors, setErrors] = useState<string[]>([])

    useEffect(() => {
        let cancelled = false
        getAdminStats(api).then(
            (s) => {
                if (cancelled) return
                setStats(s)
                setErrors([])
            },
            (err: unknown) => {
                if (cancelled) return
                if (err instanceof ApiError && err.status === 403)
                    onLostAccess()
                else setErrors(errorMessages(err))
            }
        )
        return () => {
            cancelled = true
        }
    }, [api, reload, onLostAccess])

    if (!stats)
        return errors.length > 0 ? (
            <FormErrors errors={errors} />
        ) : (
            <p className="text-ink-3">Loading…</p>
        )

    const { users, content } = stats
    return (
        <div className="flex flex-col gap-8">
            <div className="flex items-center justify-between text-[12px] text-ink-3">
                <span>Updated {ago(stats.generatedAt)}</span>
                <button
                    type="button"
                    onClick={() => setReload((n) => n + 1)}
                    className="btn btn-ghost btn-sm"
                >
                    Refresh
                </button>
            </div>
            <FormErrors errors={errors} />

            <Section title="People">
                <div className="grid grid-cols-2 gap-3 md:grid-cols-4">
                    <StatTile
                        label="Total users"
                        value={users.total}
                        note={`+${count(users.new7d)} this week · +${count(users.new30d)} this month`}
                    />
                    <StatTile
                        label="Active today"
                        value={users.active1d}
                        note={`${percent(users.active1d, users.total)} of everyone`}
                    />
                    <StatTile
                        label="Active this week"
                        value={users.active7d}
                        note={`${percent(users.active7d, users.total)} of everyone`}
                    />
                    <StatTile
                        label="Active this month"
                        value={users.active30d}
                        note={`${percent(users.active30d, users.total)} of everyone`}
                    />
                </div>
            </Section>

            <Section title="What people have made">
                <div className="grid grid-cols-2 gap-3 md:grid-cols-3">
                    <StatTile label="Goals" value={content.goals} />
                    <StatTile label="Habits" value={content.habits} />
                    <StatTile
                        label="Habit check-ins"
                        value={content.checkins}
                        note={`${count(content.checkins7d)} in the last 7 days`}
                    />
                    <StatTile
                        label="Competitions"
                        value={content.competitions}
                        note={`${count(content.competitionMembers)} memberships`}
                    />
                    <StatTile
                        label="Feed posts"
                        value={content.feedPosts}
                        note={`${count(content.feedLikes)} likes`}
                    />
                    <StatTile
                        label="Open reports"
                        value={stats.openReports}
                        note={
                            stats.openReports > 0
                                ? "Review them →"
                                : "All clear"
                        }
                        onClick={onOpenReports}
                    />
                </div>
            </Section>

            <div className="grid grid-cols-1 gap-3 md:grid-cols-2">
                <MeterList
                    title="Connected integrations"
                    entries={stats.integrations}
                    total={users.total}
                    label={(n) => integrationVisual(n).sourceLabel}
                    empty="Nobody has connected an integration yet."
                />
                <MeterList
                    title="Phones with notifications on"
                    entries={stats.platforms}
                    total={users.total}
                    label={(n) => PLATFORM_LABEL[n] ?? n}
                    empty="Nobody has turned on notifications yet."
                />
            </div>

            <Section title="Recently active">
                <div className="card overflow-x-auto p-0">
                    <table className="w-full border-collapse text-[13px]">
                        <thead>
                            <tr className="text-left text-ink-3">
                                <th className="px-5 py-3 font-medium">User</th>
                                <th className="px-5 py-3 font-medium">
                                    Last active
                                </th>
                                <th className="hidden px-5 py-3 font-medium sm:table-cell">
                                    Joined
                                </th>
                            </tr>
                        </thead>
                        <tbody>
                            {stats.recentlyActive.map((u) => {
                                const picture = avatarUrl(
                                    api,
                                    u.userID,
                                    u.avatarVersion
                                )
                                return (
                                    <tr
                                        key={u.userID}
                                        className="border-t border-line-2"
                                    >
                                        <td className="px-5 py-2.5">
                                            <span className="flex items-center gap-2 font-medium text-ink">
                                                {picture ? (
                                                    <img
                                                        src={picture}
                                                        alt=""
                                                        className="size-6 rounded-full object-cover"
                                                    />
                                                ) : (
                                                    <span className="size-6 rounded-full bg-bg-sunken" />
                                                )}
                                                {u.username}
                                                {u.isAdmin && (
                                                    <span className="chip !py-0.5 !text-[11px]">
                                                        Admin
                                                    </span>
                                                )}
                                            </span>
                                        </td>
                                        <td className="tab px-5 py-2.5 text-ink-2">
                                            {u.lastActiveAt != null
                                                ? ago(u.lastActiveAt)
                                                : "—"}
                                        </td>
                                        <td className="tab hidden px-5 py-2.5 text-ink-3 sm:table-cell">
                                            {new Date(
                                                u.createdAt
                                            ).toLocaleDateString()}
                                        </td>
                                    </tr>
                                )
                            })}
                        </tbody>
                    </table>
                </div>
                <p className="m-0 text-[12px] text-ink-3">
                    Active means they used the app or website. Billboard screens
                    don't count, since they refresh on their own.
                </p>
            </Section>
        </div>
    )
}
