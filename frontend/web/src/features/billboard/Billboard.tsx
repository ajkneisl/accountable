// The billboard overview: a read-only look at the signed-in user's goals, habits
// and competitions, with a link to open each as a full-screen widget. As in the
// app, a competition's goals sit under a heading naming it, after the user's own.

import type { ReactNode } from "react"
import { useAtomValue } from "jotai"
import { Link } from "react-router-dom"
import { type Goal, listHabits, useApi } from "@shared/index"
import { isDisplaySession, useSignOut, userAtom } from "../../auth"
import { LogoLink } from "../common/primitives"
import { CompetitionBoard } from "./components/CompetitionBoard"
import { CopyLinkButton } from "./components/CopyLinkButton"
import { GoalCard } from "./components/GoalCard"
import { HabitCard } from "./components/HabitCard"
import { ThemeButton } from "./components/ThemeButton"
import { loadCompetitions, loadGoals } from "./data"
import { goalKey } from "./format"
import { HABIT_DAYS } from "./grid"
import { type Live, useBillboardTheme, useLive } from "./hooks"

function FullScreenLink({ to }: { to: string }) {
    return (
        <Link to={to} className="btn btn-line btn-sm">
            Full screen ↗
        </Link>
    )
}

/** As many columns as fit, a few goals widening to share the whole row. */
const GOAL_GRID =
    "grid grid-cols-[repeat(auto-fit,minmax(min(100%,20rem),1fr))] gap-[1.1em]"

/** Two columns, with an odd habit out taking the whole last row. */
const HABIT_GRID =
    "grid grid-cols-1 gap-[1.1em] lg:grid-cols-2 lg:[&>:last-child:nth-child(odd)]:col-span-2"

/** Competition goals gathered by competition, in the order they arrive. */
function byCompetition(
    goals: Goal[]
): { id: string; name: string; goals: Goal[] }[] {
    const groups = new Map<
        string,
        { id: string; name: string; goals: Goal[] }
    >()
    for (const goal of goals) {
        if (!goal.competition) continue
        const group = groups.get(goal.competition.id)
        if (group) group.goals.push(goal)
        else
            groups.set(goal.competition.id, {
                ...goal.competition,
                goals: [goal]
            })
    }
    return [...groups.values()]
}

/** A titled billboard section that handles its own loading, error and empty states. */
function Section<T>({
    title,
    live,
    count,
    empty,
    action,
    children
}: {
    title: string
    live: Live<T>
    count: (data: T) => number
    empty: string
    action?: ReactNode
    children: (data: T) => ReactNode
}) {
    const { data, error } = live
    const n = data === null ? null : count(data)

    let body: ReactNode
    if (data === null)
        body = (
            <p className="m-0 text-ink-3">
                {error ? `Couldn't load: ${error}` : "Loading…"}
            </p>
        )
    else if (n === 0) body = <p className="m-0 text-ink-3">{empty}</p>
    else body = children(data)

    return (
        <section className="mb-14">
            <div className="mb-5 flex items-center gap-3">
                <h2 className="m-0 text-[26px] font-bold tracking-[-0.02em]">
                    {title}
                </h2>
                {n !== null && <span className="chip mono">{n}</span>}
                <div className="ml-auto">{n ? action : null}</div>
            </div>
            {body}
        </section>
    )
}

export default function Billboard() {
    const api = useApi()
    const user = useAtomValue(userAtom)
    const signOut = useSignOut()
    const theme = useBillboardTheme()

    const goals = useLive("goals", () => loadGoals(api))
    const habits = useLive("habits", () => listHabits(api, HABIT_DAYS))
    const competitions = useLive("competitions", () => loadCompetitions(api))

    return (
        <div className="acc mx-auto w-full max-w-[1760px] flex-1 px-6 pb-10 text-[14px] md:px-16">
            <header className="flex items-center justify-between py-6">
                <LogoLink />
                <div className="flex items-center gap-3 text-[13px]">
                    {user?.isAdmin && !isDisplaySession && (
                        <Link to="/admin" className="btn btn-line btn-sm">
                            Admin
                        </Link>
                    )}
                    <span className="text-ink-3">{user?.username}</span>
                    <CopyLinkButton />
                    <ThemeButton theme={theme} />
                    {!isDisplaySession && (
                        <button
                            type="button"
                            onClick={signOut}
                            className="btn btn-line btn-sm"
                        >
                            Sign out
                        </button>
                    )}
                </div>
            </header>

            <div className="pb-10 pt-4 md:pb-12 md:pt-8">
                <h1 className="display m-0 max-w-[820px] text-[34px] leading-[1.05] md:text-[48px]">
                    Everything you&apos;re working on, at a glance.
                </h1>
                <p className="mb-0 mt-4 max-w-[620px] text-[16px] leading-[1.5] text-ink-2">
                    View-only, tracking any goals or habits must be done within
                    the app.
                </p>
            </div>

            <Section
                title="Goals"
                live={goals}
                count={(g) => g.length}
                empty="No goals yet."
                action={<FullScreenLink to="/billboard/goals" />}
            >
                {(data) => {
                    const own = data.filter((goal) => !goal.competition)
                    return (
                        <div className="flex flex-col gap-8">
                            {own.length > 0 && (
                                <div className={GOAL_GRID}>
                                    {own.map((goal) => (
                                        <GoalCard
                                            key={goalKey(goal)}
                                            goal={goal}
                                        />
                                    ))}
                                </div>
                            )}
                            {byCompetition(data).map((group) => (
                                <div key={group.id}>
                                    <div className="mb-3 flex items-center gap-3">
                                        <h3 className="m-0 text-[18px] font-semibold tracking-[-0.01em]">
                                            {group.name}
                                        </h3>
                                        <div className="ml-auto">
                                            <FullScreenLink
                                                to={`/billboard/competitions/${group.id}`}
                                            />
                                        </div>
                                    </div>
                                    <div className={GOAL_GRID}>
                                        {group.goals.map((goal) => (
                                            <GoalCard
                                                key={goalKey(goal)}
                                                goal={goal}
                                                grouped
                                            />
                                        ))}
                                    </div>
                                </div>
                            ))}
                        </div>
                    )
                }}
            </Section>

            <Section
                title="Habits"
                live={habits}
                count={(h) => h.habits.length}
                empty="No habits yet."
                action={<FullScreenLink to="/billboard/habits" />}
            >
                {(data) => (
                    <div className={HABIT_GRID}>
                        {data.habits.map((habit) => (
                            <HabitCard
                                key={habit.id}
                                habit={habit}
                                start={data.start}
                                today={data.today}
                            />
                        ))}
                    </div>
                )}
            </Section>

            <Section
                title="Competitions"
                live={competitions}
                count={(c) => c.length}
                empty="You're not in any competitions yet."
            >
                {(data) => (
                    <div className="flex flex-col gap-10">
                        {data.map((c) => (
                            <div key={c.detail.id}>
                                <div className="mb-3 flex flex-wrap items-center gap-3">
                                    <h3 className="m-0 text-[18px] font-semibold tracking-[-0.01em]">
                                        {c.detail.name}
                                    </h3>
                                    <span className="text-[13px] text-ink-3">
                                        {c.detail.members.length}{" "}
                                        {c.detail.members.length === 1
                                            ? "member"
                                            : "members"}
                                    </span>
                                    <div className="ml-auto">
                                        <FullScreenLink
                                            to={`/billboard/competitions/${c.detail.id}`}
                                        />
                                    </div>
                                </div>
                                <CompetitionBoard
                                    competition={c}
                                    meID={user?.userID}
                                />
                            </div>
                        ))}
                    </div>
                )}
            </Section>
        </div>
    )
}
