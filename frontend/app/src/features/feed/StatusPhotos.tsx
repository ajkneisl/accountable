// The photos on a written update or a comment, across its width: one shows
// whole, more sit in a grid of two across. Pressing one opens them all full
// screen, swiping between them, where someone else's can be reported.

import { useState } from "react"
import {
    FlatList,
    Image,
    Modal,
    Pressable,
    Text,
    useWindowDimensions,
    View
} from "react-native"
import { useSafeAreaInsets } from "react-native-safe-area-context"
import { statusPhotoUrl, useApi } from "@shared/index"

const GAP = 4

export function StatusPhotos({
    photoIDs,
    username,
    mine,
    onReport,
    onLongPress = onReport
}: {
    photoIDs: string[]
    username: string
    mine: boolean
    /** Offered full screen, for someone else's update or comment. */
    onReport?: () => void
    /** By default, reports it. */
    onLongPress?: () => void
}) {
    const api = useApi()
    const [open, setOpen] = useState<number | null>(null)
    if (photoIDs.length === 0) return null
    const uris = photoIDs.map((id) => statusPhotoUrl(api, id))
    const owner = mine ? "Your" : `${username}'s`

    // Rows of two; an odd one out at the end takes the whole row.
    const rows: number[][] = []
    for (let i = 0; i < uris.length; i += 2)
        rows.push(i + 1 < uris.length ? [i, i + 1] : [i])

    return (
        <>
            <View style={{ gap: GAP }}>
                {rows.map((row) => (
                    <View
                        key={row[0]}
                        className="flex-row"
                        style={{ gap: GAP }}
                    >
                        {row.map((i) => (
                            <Pressable
                                key={photoIDs[i]}
                                accessibilityRole="imagebutton"
                                accessibilityLabel={`${owner} photo, ${i + 1} of ${uris.length}`}
                                accessibilityHint="Opens it full screen"
                                onPress={() => setOpen(i)}
                                onLongPress={onLongPress}
                                className="flex-1 active:opacity-80"
                            >
                                <Image
                                    source={{ uri: uris[i] }}
                                    accessibilityIgnoresInvertColors
                                    resizeMode="cover"
                                    style={{
                                        width: "100%",
                                        // Alone, a photo gets the card's
                                        // width at 4:3; in a pair, squares.
                                        aspectRatio:
                                            uris.length === 1
                                                ? 4 / 3
                                                : row.length === 1
                                                  ? 2
                                                  : 1,
                                        borderRadius: 12
                                    }}
                                    className="bg-bg-sunken"
                                />
                            </Pressable>
                        ))}
                    </View>
                ))}
            </View>
            {open !== null && (
                <PhotoViewer
                    uris={uris}
                    start={open}
                    onClose={() => setOpen(null)}
                    onReport={
                        onReport
                            ? () => {
                                  setOpen(null)
                                  onReport()
                              }
                            : undefined
                    }
                />
            )}
        </>
    )
}

function PhotoViewer({
    uris,
    start,
    onClose,
    onReport
}: {
    uris: string[]
    start: number
    onClose: () => void
    onReport?: () => void
}) {
    const insets = useSafeAreaInsets()
    const { width } = useWindowDimensions()
    const [index, setIndex] = useState(start)

    return (
        <Modal
            visible
            animationType="fade"
            presentationStyle="fullScreen"
            onRequestClose={onClose}
        >
            <View className="flex-1 bg-black">
                <FlatList
                    data={uris}
                    keyExtractor={(uri) => uri}
                    horizontal
                    pagingEnabled
                    showsHorizontalScrollIndicator={false}
                    initialScrollIndex={start}
                    getItemLayout={(_, i) => ({
                        length: width,
                        offset: width * i,
                        index: i
                    })}
                    onMomentumScrollEnd={(e) =>
                        setIndex(
                            Math.round(e.nativeEvent.contentOffset.x / width)
                        )
                    }
                    renderItem={({ item }) => (
                        <Image
                            source={{ uri: item }}
                            accessibilityIgnoresInvertColors
                            resizeMode="contain"
                            style={{ width, flex: 1 }}
                        />
                    )}
                />
                <View
                    style={{
                        position: "absolute",
                        top: insets.top + 8,
                        left: 0,
                        right: 0
                    }}
                    className="flex-row items-center justify-between px-5"
                >
                    <Pressable
                        accessibilityRole="button"
                        onPress={onClose}
                        hitSlop={12}
                        className="active:opacity-60"
                    >
                        <Text className="text-[17px] font-semibold text-white">
                            Done
                        </Text>
                    </Pressable>
                    {uris.length > 1 && (
                        <Text className="text-[15px] text-white/80">
                            {index + 1} of {uris.length}
                        </Text>
                    )}
                    {onReport ? (
                        <Pressable
                            accessibilityRole="button"
                            onPress={onReport}
                            hitSlop={12}
                            className="active:opacity-60"
                        >
                            <Text className="text-[17px] text-white">
                                Report
                            </Text>
                        </Pressable>
                    ) : (
                        // Keeps the count centred.
                        <View style={{ width: 44 }} />
                    )}
                </View>
            </View>
        </Modal>
    )
}
