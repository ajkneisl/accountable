// A spotlight tour over the real UI: the screen dims, a hole opens over one
// element at a time, and a card beside it says what it's for. The hole glides
// from one element to the next and a ring pulses round it.
//
// Wrap anything a tour may point at in <SpotlightTarget id="…">; a step names
// it by that id. A step whose target isn't mounted, or isn't on screen (a tab
// paged out of view), is left out when the tour starts, so a tour can list
// every step it might want and show only those that make sense right now.

import {
    createContext,
    type ReactNode,
    type RefObject,
    useCallback,
    useContext,
    useEffect,
    useMemo,
    useRef,
    useState
} from "react"
import {
    BackHandler,
    Pressable,
    type StyleProp,
    StyleSheet,
    Text,
    useWindowDimensions,
    View,
    type ViewStyle
} from "react-native"
import Animated, {
    Easing,
    FadeIn,
    FadeInDown,
    FadeInUp,
    FadeOut,
    useAnimatedProps,
    useAnimatedStyle,
    useSharedValue,
    withRepeat,
    withSpring,
    withTiming
} from "react-native-reanimated"
import Svg, { Path } from "react-native-svg"
import { useColors } from "../theme"
import { Button, Card, Display } from "./primitives"

/** One stop on a tour. */
export type SpotlightStep = {
    /** What it points at, a {@link SpotlightTarget}'s id; none for a card in the middle. */
    target?: string
    /** A circle for round buttons and pills, a rounded rectangle otherwise. */
    shape?: "circle" | "rounded"
    title: string
    body: string
    /** On the last step, what the main button says and does after the tour closes. */
    action?: { label: string; run: () => void }
}

type Rect = { x: number; y: number; width: number; height: number }

/** How a tour ended: seen to the end, or skipped partway. */
export type SpotlightEnd = "finished" | "skipped"

type Tour = {
    steps: (SpotlightStep & { rect: Rect | null })[]
    onEnd?: (end: SpotlightEnd) => void
}

type Spotlight = {
    register: (id: string, ref: RefObject<View | null>) => () => void
    /** Start a tour; a running one is replaced. */
    run: (steps: SpotlightStep[], onEnd?: (end: SpotlightEnd) => void) => void
    running: boolean
}

const SpotlightContext = createContext<Spotlight | null>(null)

/** How long to wait before measuring targets that weren't on screen yet. */
const RETRY_MS = 350

export function useSpotlight(): Spotlight {
    const spotlight = useContext(SpotlightContext)
    if (!spotlight) throw new Error("useSpotlight needs a SpotlightProvider")
    return spotlight
}

/** Something a tour can point at. Outside a provider it's a plain view. */
export function SpotlightTarget({
    id,
    style,
    children
}: {
    id: string
    style?: StyleProp<ViewStyle>
    children: ReactNode
}) {
    const spotlight = useContext(SpotlightContext)
    const ref = useRef<View>(null)
    const register = spotlight?.register
    useEffect(() => register?.(id, ref), [id, register])
    return (
        <View ref={ref} collapsable={false} style={style}>
            {children}
        </View>
    )
}

/** Where [ref] is on screen, or null if it isn't laid out there. */
function measure(
    ref: RefObject<View | null> | undefined,
    screen: { width: number; height: number }
): Promise<Rect | null> {
    return new Promise((resolve) => {
        const view = ref?.current
        if (!view) return resolve(null)
        view.measureInWindow((x, y, width, height) => {
            const onScreen =
                width > 0 &&
                height > 0 &&
                x >= -1 &&
                y >= -1 &&
                x + width <= screen.width + 1 &&
                y + height <= screen.height + 1
            resolve(onScreen ? { x, y, width, height } : null)
        })
    })
}

export function SpotlightProvider({ children }: { children: ReactNode }) {
    const targets = useRef(new Map<string, RefObject<View | null>>())
    const window = useWindowDimensions()
    const [tour, setTour] = useState<Tour | null>(null)

    const register = useCallback((id: string, ref: RefObject<View | null>) => {
        targets.current.set(id, ref)
        return () => {
            if (targets.current.get(id) === ref) targets.current.delete(id)
        }
    }, [])

    const run = useCallback(
        (steps: SpotlightStep[], onEnd?: (end: SpotlightEnd) => void) => {
            const measureAll = () =>
                Promise.all(
                    steps.map((s) =>
                        s.target
                            ? measure(targets.current.get(s.target), window)
                            : Promise.resolve(null)
                    )
                )
            void (async () => {
                let rects = await measureAll()
                // A screen still sliding into place measures off to the side,
                // so give it one more moment before leaving its steps out.
                if (steps.some((s, i) => s.target && !rects[i])) {
                    await new Promise((done) => setTimeout(done, RETRY_MS))
                    rects = await measureAll()
                }
                const shown = steps
                    .map((s, i) => ({ ...s, rect: rects[i] }))
                    .filter((s) => !s.target || s.rect)
                if (shown.length > 0) setTour({ steps: shown, onEnd })
            })()
        },
        [window]
    )

    const value = useMemo(
        () => ({ register, run, running: tour !== null }),
        [register, run, tour]
    )

    return (
        <SpotlightContext.Provider value={value}>
            <View style={{ flex: 1 }}>
                {children}
                {tour && (
                    <Overlay
                        tour={tour}
                        onEnd={(end) => {
                            setTour(null)
                            tour.onEnd?.(end)
                        }}
                    />
                )}
            </View>
        </SpotlightContext.Provider>
    )
}

const AnimatedPath = Animated.createAnimatedComponent(Path)

/** Room between an element and the edge of its hole. */
const PAD = 6
/** Gap between the hole and its card. */
const GAP = 16
const MOVE = { duration: 450, dampingRatio: 0.85 }

function Overlay({
    tour,
    onEnd
}: {
    tour: Tour
    onEnd: (end: SpotlightEnd) => void
}) {
    const colors = useColors()
    const screen = useWindowDimensions()
    const [index, setIndex] = useState(0)
    const step = tour.steps[index]
    const last = index === tour.steps.length - 1

    // The hole, padded; a point in the middle of the screen when there's no target.
    const hole = step.rect
        ? {
              x: step.rect.x - PAD,
              y: step.rect.y - PAD,
              width: step.rect.width + PAD * 2,
              height: step.rect.height + PAD * 2
          }
        : { x: screen.width / 2, y: screen.height / 2, width: 0, height: 0 }
    const radius =
        step.shape === "circle"
            ? Math.min(hole.width, hole.height) / 2
            : Math.min(16, hole.height / 2)

    const x = useSharedValue(hole.x)
    const y = useSharedValue(hole.y)
    const w = useSharedValue(0)
    const h = useSharedValue(0)
    const r = useSharedValue(radius)
    const pulse = useSharedValue(0)
    const W = screen.width
    const H = screen.height

    useEffect(() => {
        x.set(withSpring(hole.x, MOVE))
        y.set(withSpring(hole.y, MOVE))
        w.set(withSpring(hole.width, MOVE))
        h.set(withSpring(hole.height, MOVE))
        r.set(withSpring(radius, MOVE))
    }, [hole.x, hole.y, hole.width, hole.height, radius, x, y, w, h, r])

    useEffect(() => {
        pulse.set(0)
        pulse.set(
            withRepeat(
                withTiming(1, {
                    duration: 1400,
                    easing: Easing.out(Easing.quad)
                }),
                -1
            )
        )
    }, [index, pulse])

    // The whole screen, less a rounded rectangle: the even-odd rule cuts it out.
    const cutout = useAnimatedProps(() => {
        const left = x.get()
        const top = y.get()
        const width = Math.max(0, w.get())
        const height = Math.max(0, h.get())
        const rr = Math.max(0, Math.min(r.get(), width / 2, height / 2))
        const right = left + width
        const bottom = top + height
        return {
            d:
                `M0 0H${W}V${H}H0Z` +
                `M${left + rr} ${top}H${right - rr}` +
                `A${rr} ${rr} 0 0 1 ${right} ${top + rr}V${bottom - rr}` +
                `A${rr} ${rr} 0 0 1 ${right - rr} ${bottom}H${left + rr}` +
                `A${rr} ${rr} 0 0 1 ${left} ${bottom - rr}V${top + rr}` +
                `A${rr} ${rr} 0 0 1 ${left + rr} ${top}Z`
        }
    })

    const ring = useAnimatedStyle(() => ({
        left: x.get(),
        top: y.get(),
        width: w.get(),
        height: h.get(),
        borderRadius: r.get(),
        opacity: w.get() < 1 ? 0 : 0.9 * (1 - pulse.get()),
        transform: [{ scale: 1 + pulse.get() * 0.18 }]
    }))

    const next = useCallback(() => {
        if (last) onEnd("finished")
        else setIndex((i) => i + 1)
    }, [last, onEnd])

    // Android's back button skips the tour, as there's nothing behind it to go back to.
    useEffect(() => {
        const sub = BackHandler.addEventListener("hardwareBackPress", () => {
            onEnd("skipped")
            return true
        })
        return () => sub.remove()
    }, [onEnd])

    // The card goes on whichever side of the hole has more room.
    const below = !step.rect || hole.y + hole.height / 2 < H / 2
    const place: ViewStyle = !step.rect
        ? { top: 0, bottom: 0, justifyContent: "center" }
        : below
          ? { top: hole.y + hole.height + GAP }
          : { bottom: H - hole.y + GAP }

    return (
        <Animated.View
            entering={FadeIn.duration(250)}
            exiting={FadeOut.duration(200)}
            style={StyleSheet.absoluteFill}
            accessibilityViewIsModal
        >
            {/* Swallows touches meant for the app behind. */}
            <Pressable
                style={StyleSheet.absoluteFill}
                accessible={false}
                onPress={() => {}}
            >
                <Svg width={W} height={H}>
                    <AnimatedPath
                        animatedProps={cutout}
                        fill="#0b0806"
                        fillOpacity={0.66}
                        fillRule="evenodd"
                    />
                </Svg>
            </Pressable>

            <Animated.View
                pointerEvents="none"
                style={[
                    {
                        position: "absolute",
                        borderWidth: 2,
                        borderColor: colors.lime
                    },
                    ring
                ]}
            />

            {/* Tapping what's lit moves on, like Next. */}
            {step.rect && (
                <Pressable
                    accessible={false}
                    onPress={next}
                    style={{
                        position: "absolute",
                        left: hole.x,
                        top: hole.y,
                        width: hole.width,
                        height: hole.height,
                        borderRadius: radius
                    }}
                />
            )}

            <View
                pointerEvents="box-none"
                style={[{ position: "absolute", left: 20, right: 20 }, place]}
            >
                <Animated.View
                    key={index}
                    entering={(below ? FadeInDown : FadeInUp)
                        .delay(120)
                        .duration(320)}
                >
                    <Card className="gap-3 p-5">
                        <Progress count={tour.steps.length} index={index} />
                        <View className="gap-1.5">
                            <Display size={24}>{step.title}</Display>
                            <Text className="text-[15px] leading-[21px] text-ink-2">
                                {step.body}
                            </Text>
                        </View>
                        <View className="flex-row items-center gap-2 pt-1">
                            {!last && (
                                <Pressable
                                    accessibilityRole="button"
                                    onPress={() => onEnd("skipped")}
                                    hitSlop={8}
                                    className="mr-auto py-2 pr-2 active:opacity-60"
                                >
                                    <Text className="text-[14px] font-medium text-ink-3">
                                        Skip tour
                                    </Text>
                                </Pressable>
                            )}
                            {last && <View className="mr-auto" />}
                            {index > 0 && (
                                <Button
                                    label="Back"
                                    variant="line"
                                    size="sm"
                                    onPress={() => setIndex((i) => i - 1)}
                                />
                            )}
                            {last && step.action ? (
                                <Button
                                    label={step.action.label}
                                    size="sm"
                                    onPress={() => {
                                        onEnd("finished")
                                        step.action?.run()
                                    }}
                                />
                            ) : (
                                <Button
                                    label={
                                        last
                                            ? "Done"
                                            : index === 0
                                              ? "Show me"
                                              : "Next"
                                    }
                                    size="sm"
                                    onPress={next}
                                />
                            )}
                        </View>
                        {last && step.action && (
                            <Pressable
                                accessibilityRole="button"
                                onPress={() => onEnd("finished")}
                                hitSlop={8}
                                className="self-end active:opacity-60"
                            >
                                <Text className="text-[13px] font-medium text-ink-3">
                                    Maybe later
                                </Text>
                            </Pressable>
                        )}
                    </Card>
                </Animated.View>
            </View>
        </Animated.View>
    )
}

/**
 * A segment per step, filled up to this one. Extra room below it, as the
 * title's tight line height puts its letters right at the top of its box.
 */
function Progress({ count, index }: { count: number; index: number }) {
    return (
        <View
            className="mb-2 flex-row items-center gap-1"
            accessible
            accessibilityLabel={`Step ${index + 1} of ${count}`}
        >
            {Array.from({ length: count }, (_, i) => (
                <View
                    key={i}
                    className={`h-1 flex-1 rounded-full ${
                        i <= index ? "bg-lime" : "bg-bg-sunken"
                    }`}
                />
            ))}
        </View>
    )
}
