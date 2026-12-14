// A vertical list whose items can be put in a new order by holding their grip
// handle and dragging them. The held item lifts with a tap of haptics and
// follows the finger; the others slide out of its way as it passes their
// middle, each with a tick; on release it settles into its new slot and
// onReorder gets the new order. The page underneath is held still meanwhile
// (see scrollHost), so the drag moves the item and not the page, but holding
// the item near the page's top or bottom edge scrolls it, faster nearer the
// edge, with the item staying under the finger.
//
// Positions are measured as the items lay out, so they can be any height. All
// of it runs on the UI thread: React only hears about the start (to hold the
// page still), the haptics and the drop.

import { type ReactNode, useEffect, useLayoutEffect, useRef } from "react"
import { type LayoutChangeEvent, View } from "react-native"
import { Gesture, GestureDetector } from "react-native-gesture-handler"
import * as Haptics from "expo-haptics"
import Animated, {
    Easing,
    measure,
    scrollTo,
    type SharedValue,
    useAnimatedReaction,
    useAnimatedStyle,
    useFrameCallback,
    useReducedMotion,
    useSharedValue,
    withSpring,
    withTiming
} from "react-native-reanimated"
import { scheduleOnRN } from "react-native-worklets"
import { useColors } from "../theme"
import { GripIcon } from "./icons"
import { useScrollHost } from "./scrollHost"

/** How long the handle is held before the item comes loose. */
const HOLD_MS = 180
/** How much a held item lifts. */
const LIFT = 1.02
/** How close to the page's top or bottom edge, in points, starts it scrolling. */
const EDGE = 80
/** The fastest it scrolls, right at the edge: points per 60th of a second. */
const MAX_SCROLL = 14
const EASE_OUT = Easing.bezier(0.23, 1, 0.32, 1)
const EASE_IN_OUT = Easing.bezier(0.77, 0, 0.175, 1)

/** Where an item sits in the list, from its layout. */
type Slot = { y: number; height: number }

/** The drag state every item reads, shared on the UI thread. */
type Drag = {
    /** Each item's slot, by key. */
    slots: SharedValue<Record<string, Slot>>
    /** The keys in their order before the drag. */
    order: SharedValue<string[]>
    /** The key being dragged, or null. */
    held: SharedValue<string | null>
    /** Where the held item would go if let go now. */
    target: SharedValue<number>
    /** How far the held item has moved from its slot, scrolling included. */
    moved: SharedValue<number>
    /** How far the finger has moved since it picked the item up. */
    finger: SharedValue<number>
    /** How far the page has been scrolled since then, to keep up with it. */
    scrolled: SharedValue<number>
    /** Where the page is scrolled to, as this drag scrolls it. */
    scrollY: SharedValue<number>
    /** How fast to scroll the page, per 60th of a second; 0 to stay put. */
    speed: SharedValue<number>
    /** The page's top and height on screen, as the drag began. */
    view: SharedValue<{ top: number; height: number }>
    /** The held item's scale. */
    lift: SharedValue<number>
}

export function ReorderList<T>({
    items,
    keyOf,
    gap = 0,
    enabled,
    onReorder,
    renderItem
}: {
    items: T[]
    keyOf: (item: T) => string
    /** Space between items, in points; the list lays them out with it. */
    gap?: number
    /** Whether the handles show and can be dragged. */
    enabled: boolean
    /** The keys in their new order, after an item is dropped somewhere new. */
    onReorder: (keys: string[]) => void
    /**
     * Draws one item. [handle] is the grip to put in it, or null while the list
     * can't be reordered.
     */
    renderItem: (item: T, index: number, handle: ReactNode | null) => ReactNode
}) {
    const keys = items.map(keyOf)
    const joined = keys.join("\n")
    const drag: Drag = {
        slots: useSharedValue<Record<string, Slot>>({}),
        order: useSharedValue<string[]>(keys),
        held: useSharedValue<string | null>(null),
        target: useSharedValue(-1),
        moved: useSharedValue(0),
        finger: useSharedValue(0),
        scrolled: useSharedValue(0),
        scrollY: useSharedValue(0),
        speed: useSharedValue(0),
        view: useSharedValue({ top: 0, height: 0 }),
        lift: useSharedValue(1)
    }
    const measured = useRef<Record<string, Slot>>({})

    useEffect(() => {
        drag.order.set(joined === "" ? [] : joined.split("\n"))
    }, [joined])
    // The new order has been laid out: the items are in their new places, so
    // the offsets that put them there by hand go.
    useLayoutEffect(() => {
        drag.held.set(null)
        drag.target.set(-1)
        drag.moved.set(0)
    }, [joined])

    // Scrolls the page while the held item is near its edge, every frame
    // until it's moved away or let go: holding still there keeps scrolling.
    const host = useScrollHost()
    const page = host?.ref
    const content = host?.content
    const viewport = host?.viewport
    const { scrolled, scrollY, speed, finger, moved } = drag
    const scrolling = useFrameCallback((frame) => {
        const by = speed.get()
        if (by === 0 || !page || !content || !viewport) return
        const frames = (frame.timeSincePreviousFrame ?? 16.67) / 16.67
        const end = Math.max(0, content.get() - viewport.get())
        const from = scrollY.get()
        const to = Math.min(end, Math.max(0, from + by * frames))
        if (to === from) return
        scrollTo(page, 0, to, false)
        scrollY.set(to)
        scrolled.set(scrolled.get() + to - from)
        moved.set(finger.get() + scrolled.get())
        retarget(drag)
    }, false)
    const setScrolling = scrolling.setActive

    const keysRef = useRef(keys)
    keysRef.current = keys
    function move(from: number, to: number) {
        const next = [...keysRef.current]
        const [key] = next.splice(from, 1)
        next.splice(to, 0, key)
        onReorder(next)
    }

    function measureSlot(key: string, e: LayoutChangeEvent) {
        const { y, height } = e.nativeEvent.layout
        measured.current = { ...measured.current, [key]: { y, height } }
        drag.slots.set(measured.current)
    }

    return (
        <View style={{ gap }}>
            {items.map((item, index) => {
                const key = keys[index]
                return (
                    <ReorderItem
                        key={key}
                        itemKey={key}
                        index={index}
                        gap={gap}
                        drag={drag}
                        enabled={enabled}
                        first={index === 0}
                        last={index === items.length - 1}
                        onLayout={(e) => measureSlot(key, e)}
                        onMove={(to) => move(index, to)}
                        onDrop={move}
                        setScrolling={setScrolling}
                    >
                        {(handle) => renderItem(item, index, handle)}
                    </ReorderItem>
                )
            })}
        </View>
    )
}

/**
 * Where the held item goes now: after every other item whose middle it has
 * passed. A tick when that changes.
 */
function retarget(drag: Drag) {
    "worklet"
    const key = drag.held.get()
    if (key === null) return
    const all = drag.slots.get()
    const mine = all[key]
    if (!mine) return
    const middle = mine.y + drag.moved.get() + mine.height / 2
    let to = 0
    for (const other of drag.order.get()) {
        if (other === key) continue
        const slot = all[other]
        if (slot && slot.y + slot.height / 2 < middle) to++
    }
    if (to === drag.target.get()) return
    drag.target.set(to)
    scheduleOnRN(ticked)
}

/** The page's scroll speed for a finger at [y] on screen: toward the edge it's near. */
function edgeSpeed(y: number, view: { top: number; height: number }): number {
    "worklet"
    if (view.height <= 0) return 0
    const fromTop = y - view.top
    const fromBottom = view.top + view.height - y
    if (fromTop < EDGE) return -MAX_SCROLL * Math.min(1, 1 - fromTop / EDGE)
    if (fromBottom < EDGE)
        return MAX_SCROLL * Math.min(1, 1 - fromBottom / EDGE)
    return 0
}

/** The tap as an item comes loose. */
function lifted() {
    void Haptics.impactAsync(Haptics.ImpactFeedbackStyle.Light)
}

/** The tick as the held item passes into another slot. */
function ticked() {
    void Haptics.selectionAsync()
}

function ReorderItem({
    itemKey,
    index,
    gap,
    drag,
    enabled,
    first,
    last,
    onLayout,
    onMove,
    onDrop,
    setScrolling,
    children
}: {
    itemKey: string
    index: number
    gap: number
    drag: Drag
    enabled: boolean
    first: boolean
    last: boolean
    onLayout: (e: LayoutChangeEvent) => void
    /** Moves this item to [to], for the screen reader's move actions. */
    onMove: (to: number) => void
    /** Moves the item at [from] to [to], once a drag settles. */
    onDrop: (from: number, to: number) => void
    /** Starts or stops scrolling the page near its edges. */
    setScrolling: (active: boolean) => void
    children: (handle: ReactNode | null) => ReactNode
}) {
    const colors = useColors()
    const reduced = useReducedMotion()
    const host = useScrollHost()
    const lock = host?.lock ?? noLock
    const page = host?.ref
    const pageOffset = host?.offset
    const { slots, order, held, target, moved, finger, scrolled, scrollY } =
        drag
    const { speed, view, lift } = drag
    // How far this item has slid out of the held one's way.
    const shift = useSharedValue(0)

    useAnimatedReaction(
        () => {
            const key = held.get()
            if (key === null || key === itemKey) return 0
            const keys = order.get()
            const from = keys.indexOf(key)
            const mine = keys.indexOf(itemKey)
            const slot = slots.get()[key]
            if (!slot || from < 0 || mine < 0) return 0
            const to = target.get()
            const by = slot.height + gap
            if (from < mine && mine <= to) return -by
            if (to <= mine && mine < from) return by
            return 0
        },
        (now, previous) => {
            if (now === previous) return
            // After a drop the new layout puts it there; no slide back.
            if (held.get() === null) shift.set(0)
            else
                shift.set(
                    withTiming(now, {
                        duration: reduced ? 0 : 200,
                        easing: EASE_IN_OUT
                    })
                )
        }
    )

    const style = useAnimatedStyle(() => {
        const holding = held.get() === itemKey
        return {
            zIndex: holding ? 10 : 0,
            transform: [
                { translateY: holding ? moved.get() : shift.get() },
                { scale: holding ? lift.get() : 1 }
            ]
        }
    })

    const pan = Gesture.Pan()
        .enabled(enabled)
        .activateAfterLongPress(HOLD_MS)
        .onStart(() => {
            held.set(itemKey)
            target.set(order.get().indexOf(itemKey))
            moved.set(0)
            finger.set(0)
            scrolled.set(0)
            speed.set(0)
            scrollY.set(pageOffset ? pageOffset.get() : 0)
            const frame = page ? measure(page) : null
            view.set(
                frame
                    ? { top: frame.pageY, height: frame.height }
                    : { top: 0, height: 0 }
            )
            lift.set(
                withTiming(reduced ? 1 : LIFT, {
                    duration: 150,
                    easing: EASE_OUT
                })
            )
            scheduleOnRN(lifted)
            scheduleOnRN(lock, true)
            scheduleOnRN(setScrolling, true)
        })
        .onUpdate((e) => {
            finger.set(e.translationY)
            moved.set(e.translationY + scrolled.get())
            speed.set(page ? edgeSpeed(e.absoluteY, view.get()) : 0)
            retarget(drag)
        })
        .onEnd((e) => {
            speed.set(0)
            scheduleOnRN(setScrolling, false)
            const keys = order.get()
            const all = slots.get()
            const from = keys.indexOf(itemKey)
            const to = target.get()
            // The distance to its new slot: past the items it moved over.
            let offset = 0
            if (to > from)
                for (let i = from + 1; i <= to; i++)
                    offset += (all[keys[i]]?.height ?? 0) + gap
            else
                for (let i = to; i < from; i++)
                    offset -= (all[keys[i]]?.height ?? 0) + gap
            lift.set(withTiming(1, { duration: 150, easing: EASE_OUT }))
            scheduleOnRN(lock, false)
            const settled = (finished?: boolean) => {
                "worklet"
                if (!finished) return
                if (to === from || from < 0) {
                    held.set(null)
                    target.set(-1)
                } else scheduleOnRN(onDrop, from, to)
            }
            moved.set(
                reduced
                    ? withTiming(offset, { duration: 0 }, settled)
                    : withSpring(
                          offset,
                          {
                              duration: 400,
                              dampingRatio: 0.8,
                              velocity: e.velocityY
                          },
                          settled
                      )
            )
        })

    const handle = enabled ? (
        <GestureDetector gesture={pan}>
            <View
                hitSlop={8}
                accessible
                accessibilityLabel="Reorder"
                accessibilityHint="Hold and drag to move it"
                accessibilityActions={[
                    ...(first ? [] : [{ name: "moveUp", label: "Move up" }]),
                    ...(last ? [] : [{ name: "moveDown", label: "Move down" }])
                ]}
                onAccessibilityAction={(e) => {
                    if (e.nativeEvent.actionName === "moveUp") onMove(index - 1)
                    if (e.nativeEvent.actionName === "moveDown")
                        onMove(index + 1)
                }}
                className="h-8 w-8 items-center justify-center"
            >
                <GripIcon color={colors.ink3} size={20} />
            </View>
        </GestureDetector>
    ) : null

    return (
        <Animated.View style={style} onLayout={onLayout}>
            {children(handle)}
        </Animated.View>
    )
}

function noLock() {}
