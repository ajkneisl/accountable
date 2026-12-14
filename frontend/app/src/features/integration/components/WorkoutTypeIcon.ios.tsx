// A workout type's SF Symbol, drawn by SwiftUI. Elsewhere WorkoutTypeIcon.tsx
// stands in with line glyphs.

import type { ComponentProps } from "react"
import { Host, Image } from "@expo/ui/swift-ui"
import type { WorkoutType } from "@shared/index"
import { useColors } from "../../../theme"
import type { WorkoutTypeIconProps } from "./WorkoutTypeIcon"

export type { WorkoutTypeIconProps } from "./WorkoutTypeIcon"

type SFSymbol = NonNullable<ComponentProps<typeof Image>["systemName"]>

const SYMBOL: Record<WorkoutType, SFSymbol> = {
    RUN: "figure.run",
    WALK: "figure.walk",
    HIKE: "figure.hiking",
    CYCLING: "figure.outdoor.cycle",
    SWIM: "figure.pool.swim",
    WEIGHTLIFTING: "figure.strengthtraining.traditional",
    CORE: "figure.core.training",
    HIIT: "figure.highintensity.intervaltraining",
    YOGA: "figure.yoga",
    PILATES: "figure.pilates",
    ROWING: "figure.rower",
    ELLIPTICAL: "figure.elliptical",
    STAIRS: "figure.stair.stepper",
    DANCE: "figure.dance",
    BOXING: "figure.boxing",
    CLIMBING: "figure.climbing",
    TENNIS: "figure.tennis",
    SOCCER: "figure.soccer",
    BASKETBALL: "figure.basketball",
    PICKLEBALL: "figure.pickleball",
    VOLLEYBALL: "figure.volleyball",
    GOLF: "figure.golf",
    SNOW_SPORTS: "figure.skiing.downhill",
    OTHER: "figure.mixed.cardio"
}

export function WorkoutTypeIcon({ type, size = 24 }: WorkoutTypeIconProps) {
    const colors = useColors()
    return (
        // A fixed frame, as SymbolIcon does: a fitted Host can sit off-center.
        <Host style={{ width: size, height: size }} ignoreSafeArea="all">
            <Image
                systemName={SYMBOL[type] ?? "figure.mixed.cardio"}
                size={size * 0.9}
                color={colors.ink}
            />
        </Host>
    )
}
