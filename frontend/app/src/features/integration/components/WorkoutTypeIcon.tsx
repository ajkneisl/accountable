// A workout type's icon. SF Symbols exist only on iOS (see
// WorkoutTypeIcon.ios.tsx); elsewhere the commonest types get a line glyph and
// the rest share the dumbbell the Workout source uses.

import Svg, { Circle, Path } from "react-native-svg"
import type { WorkoutType } from "@shared/index"
import { useColors } from "../../../theme"

export type WorkoutTypeIconProps = {
    type: WorkoutType
    /** Drawn in a square this many points across. */
    size?: number
}

export function WorkoutTypeIcon({ type, size = 24 }: WorkoutTypeIconProps) {
    const colors = useColors()
    const s = {
        stroke: colors.ink,
        strokeWidth: 2,
        strokeLinecap: "round" as const,
        strokeLinejoin: "round" as const,
        fill: "none"
    }
    return (
        <Svg width={size} height={size} viewBox="0 0 24 24">
            {(() => {
                switch (type) {
                    case "RUN":
                        return (
                            <>
                                <Circle
                                    cx={14.5}
                                    cy={4.5}
                                    r={1.8}
                                    fill={colors.ink}
                                />
                                <Path
                                    d="M6 11.5 9.5 8.5l4 1 2.5 3.5h3M13.5 9.5l-2.5 5 3.5 2.5-1 4M11 14.5 9 18H5.5"
                                    {...s}
                                />
                            </>
                        )
                    case "WALK":
                    case "HIKE":
                        return (
                            <>
                                <Circle
                                    cx={13}
                                    cy={4.5}
                                    r={1.8}
                                    fill={colors.ink}
                                />
                                <Path
                                    d="M12.5 8.5 11 14l2.5 3 1 4M12.5 8.5l3 3.5 2.5 1M12.5 8.5 9 10.5 8 13.5M11 14l-2 3.5-1.5 3.5"
                                    {...s}
                                />
                            </>
                        )
                    case "CYCLING":
                        return (
                            <>
                                <Circle cx={6} cy={16.5} r={3.5} {...s} />
                                <Circle cx={18} cy={16.5} r={3.5} {...s} />
                                <Path
                                    d="M6 16.5 9.5 9.5h6L18 16.5M12 16.5 9.5 9.5M8.5 7h2.5M15.5 9.5 14.5 6.5h2"
                                    {...s}
                                />
                            </>
                        )
                    case "SWIM":
                        return (
                            <>
                                <Circle
                                    cx={16.5}
                                    cy={7}
                                    r={1.8}
                                    fill={colors.ink}
                                />
                                <Path
                                    d="M5 12.5 9.5 9l3 3M3 17c1.5 0 1.5-1.2 3-1.2s1.5 1.2 3 1.2 1.5-1.2 3-1.2 1.5 1.2 3 1.2 1.5-1.2 3-1.2 1.5 1.2 3 1.2"
                                    {...s}
                                />
                            </>
                        )
                    default:
                        return (
                            <>
                                <Path d="M6 4v16" {...s} />
                                <Path d="M18 4v16" {...s} />
                                <Path d="M3 8v8" {...s} />
                                <Path d="M21 8v8" {...s} />
                                <Path d="M6 12h12" {...s} />
                            </>
                        )
                }
            })()}
        </Svg>
    )
}
