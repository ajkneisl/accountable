// GitHub-style, read-only heatmap for one habit: week columns, Sun→Sat rows,
// with Mon / Wed / Fri labelled down the left edge. Starting on Sunday puts
// those three on the second, fourth and sixth rows, evenly spaced top to bottom.
//
// Two sizing modes:
// - minimum [cell]: as many whole weeks as fit the width at that size, the cells
//   then growing to take up what's left; the height follows (cards)
// - fit (no [cell]): exactly [weeks] weeks plus month labels, wrapped into as
//   many stacked bands as best fill the box (full-screen widgets)

import type { CSSProperties } from "react"
import { useElementSize } from "../hooks"
import {
    DAY_RATIO,
    GAP_RATIO,
    HABIT_WEEKS,
    LABEL_RATIO,
    MAX_BANDS,
    buildGrid,
    fitBands,
    monthLabel,
    weekdayLabel
} from "../grid"

/** Gap between cells in minimum-size mode, in px. */
const GAP = 3

/** Label text size, in cells. */
const FONT_RATIO = 0.8

/** Rows that get a weekday label: Mon, Wed, Fri. */
const DAY_ROWS = [1, 3, 5]

export function Heatmap({
    start,
    today,
    done,
    fill,
    cell,
    weeks = HABIT_WEEKS,
    wrap = true
}: {
    start: string
    today: string
    done: boolean[]
    fill: string
    /** Smallest cell size in px; omit to fit the grid to its container. */
    cell?: number
    weeks?: number
    /** Fit mode: whether the year may wrap into bands, or stays one strip. */
    wrap?: boolean
}) {
    const [ref, { width, height }] = useElementSize<HTMLDivElement>()
    const fit = cell === undefined

    let bands = 1
    let cols: number
    let size: number
    let gap: number
    // Labels scale with the cells full screen, but stay small print on a card.
    let labelSize: number
    if (fit) {
        const best = fitBands(weeks, width, height, wrap ? MAX_BANDS : 1)
        bands = best.bands
        cols = best.cols
        // Whole pixels, so every gap comes out the same.
        const pitch = Math.floor(best.cell * (1 + GAP_RATIO))
        gap = Math.max(1, Math.floor(best.cell * GAP_RATIO))
        size = pitch - gap
        // Not `size`, which rounding can leave a touch over what was fitted.
        labelSize = best.cell
    } else {
        gap = GAP
        labelSize = cell
        cols = Math.min(
            weeks,
            Math.max(
                1,
                Math.floor((width - Math.ceil(cell * DAY_RATIO)) / (cell + gap))
            )
        )
        size = Math.max(
            cell,
            Math.floor((width - Math.ceil(cell * DAY_RATIO)) / cols) - gap
        )
    }
    const dayWidth = Math.floor(labelSize * DAY_RATIO)
    const labelHeight = Math.floor(labelSize * LABEL_RATIO)
    const radius = Math.max(2, Math.round(size * 0.22))
    const ring = Math.max(1.5, size * 0.12)

    const grid =
        width > 0 && size > 0
            ? buildGrid(start, today, fit ? weeks : cols)
            : []
    const isNewMonth = (c: number) =>
        c > 0 &&
        c < grid.length &&
        grid[c][0].date.slice(0, 7) !== grid[c - 1][0].date.slice(0, 7)
    // A wrapped band also names the month it picks up in, unless the next column
    // is about to name its own and the two would collide.
    const hasLabel = (c: number) =>
        isNewMonth(c) || (bands > 1 && c % cols === 0 && !isNewMonth(c + 1))

    return (
        <div
            ref={ref}
            className={
                fit
                    ? "flex h-full w-full items-center justify-center overflow-hidden"
                    : "w-full overflow-hidden"
            }
            style={fit ? undefined : { height: 7 * size + 6 * gap }}
        >
            {/* Full screen, bands share out any height left over. */}
            <div
                className={`flex flex-col ${fit ? "h-full justify-evenly" : ""}`}
                style={{ gap }}
            >
                {Array.from(
                    { length: grid.length > 0 ? bands : 0 },
                    (_, band) => (
                        <div key={band} className="flex" style={{ gap }}>
                            <div
                                className="mono mr-auto flex shrink-0 flex-col whitespace-nowrap leading-none text-ink-3"
                                style={{
                                    gap,
                                    width: dayWidth,
                                    fontSize: labelSize * FONT_RATIO
                                }}
                            >
                                {fit && <div style={{ height: labelHeight }} />}
                                {Array.from({ length: 7 }, (_, row) => (
                                    <div
                                        key={row}
                                        className="flex items-center"
                                        style={{ height: size }}
                                    >
                                        {DAY_ROWS.includes(row)
                                            ? weekdayLabel(row)
                                            : null}
                                    </div>
                                ))}
                            </div>
                            {Array.from({ length: cols }, (_, i) => {
                                const c = band * cols + i
                                const week = grid[c]
                                // The last band can run short; hold its columns
                                // open so it lines up with those above.
                                if (!week)
                                    return (
                                        <div key={c} style={{ width: size }} />
                                    )
                                return (
                                    <div
                                        key={week[0].date}
                                        className="flex flex-col"
                                        style={{ gap }}
                                    >
                                        {fit && (
                                            <div
                                                className="mono flex items-end whitespace-nowrap leading-none text-ink-3"
                                                style={{
                                                    height: labelHeight,
                                                    width: size,
                                                    fontSize:
                                                        labelSize * FONT_RATIO
                                                }}
                                            >
                                                {hasLabel(c)
                                                    ? monthLabel(week[0].date)
                                                    : null}
                                            </div>
                                        )}
                                        {week.map((day) => {
                                            const box: CSSProperties = {
                                                width: size,
                                                height: size,
                                                borderRadius: radius
                                            }
                                            if (day.future)
                                                return (
                                                    <div
                                                        key={day.date}
                                                        style={box}
                                                    />
                                                )
                                            const on =
                                                day.index >= 0 &&
                                                done[day.index]
                                            return (
                                                <div
                                                    key={day.date}
                                                    title={day.date}
                                                    style={{
                                                        ...box,
                                                        background: on
                                                            ? fill
                                                            : "var(--line-2)",
                                                        boxShadow:
                                                            day.date === today
                                                                ? `inset 0 0 0 ${ring}px var(--ink)`
                                                                : undefined
                                                    }}
                                                />
                                            )
                                        })}
                                    </div>
                                )
                            })}
                        </div>
                    )
                )}
            </div>
        </div>
    )
}
