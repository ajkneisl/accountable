// Full-screen billboard widgets, one per route. Each fills the viewport and
// refreshes on its own, so it can be left up on a TV.

import { useAtomValue } from "jotai"
import { useParams } from "react-router-dom"
import { type Goal, type Habit, listHabits, useApi } from "@shared/index"
import { userAtom } from "../../auth"
import { CompetitionBoard } from "./components/CompetitionBoard"
import { GoalCard } from "./components/GoalCard"
import { Heatmap } from "./components/Heatmap"
import { WidgetFrame } from "./components/WidgetFrame"
import { CheckDot, Placeholder } from "./components/primitives"
import { loadCompetition, loadGoals } from "./data"
import { daysDone, goalKey, streakText } from "./format"
import { HABIT_DAYS, HABIT_PALETTE, HABIT_WEEKS, fitBands } from "./grid"
import { useElementSize, useLive, useViewport } from "./hooks"

/** Columns × rows that keep [n] goal cards close to the screen's shape. */
function gridShape(n: number) {
    const cols = n <= 3 ? Math.max(1, n) : n === 4 ? 2 : n <= 6 ? 3 : 4
    return { cols, rows: Math.ceil(n / cols) }
}

/**
 * Grid styles for [n] cards in [cols] columns, with a short last row sharing out
 * the full width rather than leaving a hole. The tracks are split finely enough
 * that both a full row and the last one divide evenly.
 */
function tiling(n: number, cols: number) {
    const rows = Math.ceil(n / cols)
    const last = n - (rows - 1) * cols
    return {
        grid: {
            gridTemplateColumns: `repeat(${cols * last}, minmax(0, 1fr))`,
            gridTemplateRows: `repeat(${rows}, minmax(0, 1fr))`
        },
        item: (i: number) => ({
            gridColumn: `span ${i < n - last ? last : cols}`
        })
    }
}

/** Goal cards tiled to fill their box, with more rows than columns when it's taller than wide. */
function GoalsGrid({ goals }: { goals: Goal[] }) {
    const [ref, { width, height }] = useElementSize<HTMLDivElement>()
    const shape = gridShape(goals.length)
    const cols = height > width ? shape.rows : shape.cols
    const { grid, item } = tiling(goals.length, cols)
    return (
        <div
            ref={ref}
            className="grid h-full gap-[1.4em]"
            style={grid}
        >
            {goals.map((goal, i) => (
                <div
                    key={goalKey(goal)}
                    className="min-h-0 min-w-0"
                    style={item(i)}
                >
                    <GoalCard goal={goal} fill />
                </div>
            ))}
        </div>
    )
}

/** Every goal as a card, tiled to fill the screen. */
export function GoalsWidget() {
    const api = useApi()
    const live = useLive("goals", () => loadGoals(api))

    return (
        <WidgetFrame title="Goals" live={live}>
            {(goals) =>
                goals.length === 0 ? (
                    <Placeholder>No goals yet.</Placeholder>
                ) : (
                    <GoalsGrid goals={goals} />
                )
            }
        </WidgetFrame>
    )
}

/** Grid gap, card padding, and a card's header and the space under it, in em. */
const HABIT_GAP = 1.4
const HABIT_PAD = 1.6
const HABIT_HEAD = 3.7
const HABIT_HEAD_GAP = 1

/** Card content narrower than this, in em, starts cutting habit names short. */
const HABIT_ROOM = 22

/** A header set beside its heatmap: its width and the space after it, in em. */
const HABIT_SIDE = 17
const HABIT_SIDE_GAP = 2

/** The smallest cell, in px, worth keeping a year in one strip for. */
const MIN_STRIP_CELL = 6

/** Landscape screens narrower than this, in px, keep each year in one strip. */
const STRIP_BELOW = 1440

/** Whether a screen this size shows a year as one horizontal strip. */
function prefersStrips({ width, height }: { width: number; height: number }) {
    return width > height && width < STRIP_BELOW
}

/** How habit cards are laid out: [side] sets the header beside the heatmap. */
interface HabitLayout {
    cols: number
    side: boolean
    wrap: boolean
}

/**
 * The layout for [n] habit cards in a [width] × [height] box, chosen so the
 * heatmap cells come out as large as they can. Cards too narrow for their names
 * count for less. With [strips] each year stays in one horizontal strip, unless
 * there are so many habits that its cells would be too small to read.
 */
function habitLayout(
    n: number,
    width: number,
    height: number,
    em: number,
    strips: boolean
): HabitLayout {
    let best: HabitLayout = { cols: 1, side: false, wrap: !strips }
    let bestScore = 0
    let bestCell = 0
    for (let cols = 1; cols <= n; cols++) {
        const rows = Math.ceil(n / cols)
        const w =
            (width - (cols - 1) * HABIT_GAP * em) / cols - 2 * HABIT_PAD * em
        const h =
            (height - (rows - 1) * HABIT_GAP * em) / rows - 2 * HABIT_PAD * em
        for (const side of strips ? [false, true] : [false]) {
            const { cell } = fitBands(
                HABIT_WEEKS,
                side ? w - (HABIT_SIDE + HABIT_SIDE_GAP) * em : w,
                side ? h : h - (HABIT_HEAD + HABIT_HEAD_GAP) * em,
                strips ? 1 : undefined
            )
            const score = cell * Math.min(1, w / (HABIT_ROOM * em))
            if (score > bestScore * 1.02) {
                best = { cols, side, wrap: !strips }
                bestScore = score
                bestCell = cell
            }
        }
    }
    // Zero until the box has been measured.
    if (strips && width > 0 && bestCell < MIN_STRIP_CELL)
        return habitLayout(n, width, height, em, false)
    return best
}

/** One habit as a large card: name and stats on top or at the side, heatmap filling the rest. */
function HabitTile({
    habit,
    start,
    today,
    side,
    wrap
}: {
    habit: Habit
    start: string
    today: string
    side: boolean
    wrap: boolean
}) {
    const palette = HABIT_PALETTE[habit.color]
    return (
        <div
            className={`card flex h-full min-h-0 ${side ? "items-center" : "flex-col"}`}
            style={{
                padding: `${HABIT_PAD}em`,
                gap: `${side ? HABIT_SIDE_GAP : HABIT_HEAD_GAP}em`
            }}
        >
            {/* One height with or without a streak, so heatmaps line up. */}
            <div
                className="flex shrink-0 items-center gap-[1em]"
                style={{
                    height: side ? undefined : `${HABIT_HEAD}em`,
                    width: side ? `${HABIT_SIDE}em` : undefined
                }}
            >
                <CheckDot
                    done={habit.done.at(-1) ?? false}
                    fill={palette.fill}
                    on={palette.on}
                    size="2.6em"
                />
                <div className="min-w-0 flex-1">
                    <div
                        className={`text-[1.6em] font-semibold leading-tight tracking-[-0.01em] ${side ? "line-clamp-2" : "truncate"}`}
                    >
                        {habit.name}
                    </div>
                    <div className="mono truncate text-[0.95em] text-ink-3">
                        {daysDone(habit.total)}
                    </div>
                </div>
                {/* No streak, no figure: a bare 0 would only fill the corner. */}
                {habit.streak > 0 && (
                    <div
                        className="shrink-0 text-right"
                        role="img"
                        aria-label={streakText(habit.streak)}
                    >
                        <div className="mono text-[2.4em] font-bold leading-none tracking-[-0.03em]">
                            {habit.streak}
                        </div>
                        <div className="mt-[0.25em] text-[0.8em] text-ink-3">
                            day streak
                        </div>
                    </div>
                )}
            </div>
            <div
                className={`min-h-0 min-w-0 flex-1 ${side ? "h-full" : ""}`}
            >
                <Heatmap
                    start={start}
                    today={today}
                    done={habit.done}
                    fill={palette.fill}
                    wrap={wrap}
                />
            </div>
        </div>
    )
}

/** Habit cards tiled to fill their box, in whatever layout makes them largest. */
function HabitsGrid({
    habits,
    start,
    today
}: {
    habits: Habit[]
    start: string
    today: string
}) {
    const [ref, { width, height }] = useElementSize<HTMLDivElement>()
    const viewport = useViewport()
    // WidgetFrame's base size, clamp(12px, 1.75vmin, 56px).
    const em = Math.min(
        56,
        Math.max(12, 0.0175 * Math.min(viewport.width, viewport.height))
    )
    const { cols, side, wrap } = habitLayout(
        habits.length,
        width,
        height,
        em,
        prefersStrips(viewport)
    )
    const { grid, item } = tiling(habits.length, cols)
    return (
        <div
            ref={ref}
            className="grid h-full"
            style={{ gap: `${HABIT_GAP}em`, ...grid }}
        >
            {habits.map((habit, i) => (
                <div
                    key={habit.id}
                    className="min-h-0 min-w-0"
                    style={item(i)}
                >
                    <HabitTile
                        habit={habit}
                        start={start}
                        today={today}
                        side={side}
                        wrap={wrap}
                    />
                </div>
            ))}
        </div>
    )
}

/** Every habit's year-long heatmap as a card, tiled to fill the screen. */
export function HabitsWidget() {
    const api = useApi()
    const live = useLive("habits", () => listHabits(api, HABIT_DAYS))

    return (
        <WidgetFrame title="Habits" live={live}>
            {(data) =>
                data.habits.length === 0 ? (
                    <Placeholder>No habits yet.</Placeholder>
                ) : (
                    <HabitsGrid
                        habits={data.habits}
                        start={data.start}
                        today={data.today}
                    />
                )
            }
        </WidgetFrame>
    )
}

function Stat({ label, value }: { label: string; value: string }) {
    return (
        <div>
            <div className="eyebrow text-[0.8em]">{label}</div>
            <div className="mono mt-[0.2em] text-[2.4em] font-bold leading-none tracking-[-0.03em]">
                {value}
            </div>
        </div>
    )
}

/** One habit, as large as the screen allows. */
export function HabitWidget() {
    const api = useApi()
    const { id } = useParams()
    const wrap = !prefersStrips(useViewport())
    const live = useLive("habits", () => listHabits(api, HABIT_DAYS))
    const find = (data: NonNullable<typeof live.data>) =>
        data.habits.find((h) => h.id === id)

    return (
        <WidgetFrame title={(data) => find(data)?.name ?? "Habit"} live={live}>
            {(data) => {
                const habit = find(data)
                if (!habit)
                    return (
                        <Placeholder>This habit no longer exists.</Placeholder>
                    )
                const palette = HABIT_PALETTE[habit.color]
                const doneToday = habit.done.at(-1) ?? false
                return (
                    <div className="flex h-full flex-col gap-[1.4em]">
                        <div className="card flex flex-wrap items-center gap-x-[3em] gap-y-[1em] px-[2em] py-[1.4em]">
                            <div className="flex items-center gap-[1em]">
                                <CheckDot
                                    done={doneToday}
                                    fill={palette.fill}
                                    on={palette.on}
                                    size="3.6em"
                                />
                                <div className="text-[1.3em] font-semibold">
                                    {doneToday
                                        ? "Done today"
                                        : "Not done yet today"}
                                </div>
                            </div>
                            <div className="ml-auto flex gap-[3em]">
                                {/* Absent without a streak, as in the app. */}
                                {habit.streak > 0 && (
                                    <Stat
                                        label="Day streak"
                                        value={`${habit.streak}`}
                                    />
                                )}
                                <Stat
                                    label="Days done"
                                    value={`${habit.total}`}
                                />
                            </div>
                        </div>
                        <div className="card min-h-0 flex-1 p-[2em]">
                            <Heatmap
                                start={data.start}
                                today={data.today}
                                done={habit.done}
                                fill={palette.fill}
                                wrap={wrap}
                            />
                        </div>
                    </div>
                )
            }}
        </WidgetFrame>
    )
}

/** One competition's standings and shared goals, side by side. */
export function CompetitionWidget() {
    const api = useApi()
    const { id = "" } = useParams()
    const user = useAtomValue(userAtom)
    const live = useLive(`competition:${id}`, () => loadCompetition(api, id))

    return (
        <WidgetFrame title={(c) => c.detail.name} live={live}>
            {(competition) => (
                <CompetitionBoard
                    competition={competition}
                    meID={user?.userID}
                    split
                />
            )}
        </WidgetFrame>
    )
}
