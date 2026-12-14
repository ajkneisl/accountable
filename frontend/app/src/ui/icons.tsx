// Line glyphs. Stroked 24px outlines, tinted by the caller.

import type { ColorValue } from "react-native"
import Svg, { Circle, Path } from "react-native-svg"

type IconProps = { color: ColorValue; size?: number }

const stroke = (color: ColorValue) => ({
    stroke: color,
    strokeWidth: 1.9,
    strokeLinecap: "round" as const,
    strokeLinejoin: "round" as const,
    fill: "none"
})

/** Gear glyph for settings. */
export function GearIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Circle cx={12} cy={12} r={3} {...stroke(color)} />
            <Path
                d="M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1A1.7 1.7 0 0 0 9 19.4a1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1A1.7 1.7 0 0 0 4.6 9a1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"
                {...stroke(color)}
            />
        </Svg>
    )
}

/** Heart for likes; [filled] once it's been given. */
export function HeartIcon({
    color,
    size = 24,
    filled = false
}: IconProps & { filled?: boolean }) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path
                d="M12 20.5s-7.5-4.6-9.2-9.3C1.7 8.1 3.7 4.8 7.1 4.8c2 0 3.7 1.100 4.900 3 1.200-1.900 2.900-3 4.900-3 3.400 0 5.400 3.300 4.300 6.400-1.700 4.700-9.200 9.300-9.200 9.300z"
                {...stroke(color)}
                fill={filled ? color : "none"}
            />
        </Svg>
    )
}

/** Speech bubble for comments. */
export function CommentIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path
                d="M20.5 11.6c0 4.2-3.8 7.4-8.5 7.4-1.2 0-2.3-.2-3.3-.6L4 19.8l1.3-3.6c-1.1-1.3-1.8-2.9-1.8-4.6 0-4.200 3.800-7.400 8.500-7.400s8.500 3.200 8.500 7.400z"
                {...stroke(color)}
            />
        </Svg>
    )
}

/** Arrow up, for sending what's been written. */
export function SendIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path
                d="M12 19V5M6 11l6-6 6 6"
                {...stroke(color)}
                strokeWidth={2.4}
            />
        </Svg>
    )
}

/** Check mark for done states. */
export function CheckIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path
                d="M5 12.5l4.5 4.5L19 7.5"
                {...stroke(color)}
                strokeWidth={2.6}
            />
        </Svg>
    )
}

/** Cross for missed states. */
export function CrossIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path
                d="M7 7l10 10M17 7L7 17"
                {...stroke(color)}
                strokeWidth={2.6}
            />
        </Svg>
    )
}

/** Magnifying glass for search. */
export function SearchIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Circle cx={11} cy={11} r={6.5} {...stroke(color)} />
            <Path d="M16 16l4.5 4.5" {...stroke(color)} />
        </Svg>
    )
}

/** Circled "i" for explanations. */
export function InfoIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Circle cx={12} cy={12} r={9} {...stroke(color)} />
            <Path d="M12 11v5M12 8h.01" {...stroke(color)} />
        </Svg>
    )
}

/** Circular arrow for refresh / sync. */
export function RefreshIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path d="M20 11a8 8 0 1 0-2.3 5.7" {...stroke(color)} />
            <Path d="M20 4v7h-7" {...stroke(color)} />
        </Svg>
    )
}

/** Pencil for "edit". */
export function PencilIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path
                d="M4 20h4L18.5 9.5a2.12 2.12 0 0 0-3-3L5 17v3Z"
                {...stroke(color)}
            />
            <Path d="M13.5 8.5l2 2" {...stroke(color)} />
        </Svg>
    )
}

/** Camera for "change picture". */
export function CameraIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path
                d="M4 8.5A1.5 1.5 0 0 1 5.5 7h2.3l1.4-2h5.6l1.4 2h2.3A1.5 1.5 0 0 1 20 8.5v9a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 17.5v-9Z"
                {...stroke(color)}
            />
            <Circle cx={12} cy={13} r={3.2} {...stroke(color)} />
        </Svg>
    )
}

/** Plus for "add". */
export function PlusIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path d="M12 5v14M5 12h14" {...stroke(color)} strokeWidth={2.4} />
        </Svg>
    )
}

/** Left chevron for "go back". */
export function BackChevronIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path d="M14.5 6l-6 6 6 6" {...stroke(color)} strokeWidth={2.4} />
        </Svg>
    )
}

/** Open eye, for "show the password". */
export function EyeIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path
                d="M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z"
                {...stroke(color)}
            />
            <Circle cx={12} cy={12} r={3} {...stroke(color)} />
        </Svg>
    )
}

/** Struck-through eye, for "hide the password". */
export function EyeOffIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path
                d="M9.9 5.8A9.6 9.6 0 0 1 12 5.5c6 0 9.5 6.5 9.5 6.5a17 17 0 0 1-2.6 3.4M14.1 14.2a3 3 0 0 1-4.3-4.3M6.6 6.7C3.9 8.4 2.5 12 2.5 12S6 18.5 12 18.5c1.9 0 3.6-.6 5-1.5M3.5 3.5l17 17"
                {...stroke(color)}
            />
        </Svg>
    )
}

/** Three stacked lines: a handle to hold and drag something into place. */
export function GripIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path d="M5 8h14M5 12h14M5 16h14" {...stroke(color)} />
        </Svg>
    )
}

/** Right chevron for "opens another screen". */
export function ChevronIcon({ color, size = 24 }: IconProps) {
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            <Path d="M9.5 6l6 6-6 6" {...stroke(color)} />
        </Svg>
    )
}
