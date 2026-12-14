// What something inside a scrolling screen needs to drag within it, e.g. a card
// being put in a new order: a way to hold the page still, so the finger moves
// the card and not the page, and the page's scroll view, to scroll it from the
// UI thread when the card is held near its top or bottom edge. Screen and
// SwipePages provide it; outside them there's none.

import {
    createContext,
    useCallback,
    useContext,
    useMemo,
    useState
} from "react"
import type { LayoutChangeEvent } from "react-native"
import type Animated from "react-native-reanimated"
import {
    type AnimatedRef,
    type SharedValue,
    useAnimatedRef,
    useScrollOffset,
    useSharedValue
} from "react-native-reanimated"

export type ScrollHost = {
    /** Stops (true) or restarts (false) the scroll view, and any it sits in. */
    lock: (locked: boolean) => void
    /** The scroll view, for `scrollTo` and `measure` from a worklet. */
    ref: AnimatedRef<Animated.ScrollView>
    /** How far it's scrolled. */
    offset: SharedValue<number>
    /** Its visible height. */
    viewport: SharedValue<number>
    /** The height of what's in it. */
    content: SharedValue<number>
}

const ScrollHostContext = createContext<ScrollHost | null>(null)

export const ScrollHostProvider = ScrollHostContext.Provider

/** The scroll view this sits in, or null outside one that provides it. */
export function useScrollHost(): ScrollHost | null {
    return useContext(ScrollHostContext)
}

/**
 * A scroll view's side of [ScrollHost]: the host to provide, and the props to
 * put on the `Animated.ScrollView`. [onLock] is told too, for a scroll view
 * that sits in another one which has to hold still as well.
 */
export function useProvideScrollHost(onLock?: (locked: boolean) => void) {
    const ref = useAnimatedRef<Animated.ScrollView>()
    const offset = useScrollOffset(ref)
    const viewport = useSharedValue(0)
    const content = useSharedValue(0)
    const [locked, setLocked] = useState(false)
    const lock = useCallback(
        (next: boolean) => {
            setLocked(next)
            onLock?.(next)
        },
        [onLock]
    )
    const host = useMemo<ScrollHost>(
        () => ({ lock, ref, offset, viewport, content }),
        [lock, ref, offset, viewport, content]
    )
    return {
        host,
        scrollProps: {
            ref,
            scrollEnabled: !locked,
            onLayout: (e: LayoutChangeEvent) =>
                viewport.set(e.nativeEvent.layout.height),
            onContentSizeChange: (_width: number, height: number) =>
                content.set(height)
        }
    }
}
