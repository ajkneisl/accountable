/** "5m ago", "3h ago", "2d ago", or a date once it's over a week. */
export function ago(ms: number, now = Date.now()): string {
    const mins = Math.round((now - ms) / 60_000)
    if (mins < 1) return "just now"
    if (mins < 60) return `${mins}m ago`
    const hours = Math.round(mins / 60)
    if (hours < 24) return `${hours}h ago`
    const days = Math.round(hours / 24)
    if (days < 7) return `${days}d ago`
    return new Date(ms).toLocaleDateString()
}

const compact = new Intl.NumberFormat(undefined, {
    notation: "compact",
    maximumFractionDigits: 1
})
const whole = new Intl.NumberFormat()

/** 1,284 below ten thousand; 12.9K and up past it. */
export function count(n: number): string {
    return n < 10_000 ? whole.format(n) : compact.format(n)
}

/** "33%", rounded; "<1%" for a sliver that isn't nothing. */
export function percent(part: number, total: number): string {
    if (total <= 0 || part <= 0) return "0%"
    const p = (part / total) * 100
    return p < 1 ? "<1%" : `${Math.round(p)}%`
}
