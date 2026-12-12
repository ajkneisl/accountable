// What a tab shows when its data couldn't be loaded: the reason in plain words
// (no internet reads as such, see NetworkError) and a way to try again without
// knowing about pull-to-refresh.

import { Text } from "react-native"
import { Button, Card } from "./primitives"

export function LoadError({
    message,
    onRetry,
    busy = false
}: {
    message: string
    onRetry: () => void
    busy?: boolean
}) {
    return (
        <Card className="gap-3 p-5">
            <Text className="text-[15px] font-semibold text-ink">
                Couldn't load this
            </Text>
            <Text className="text-[13px] leading-[18px] text-ink-3">
                {message}
            </Text>
            <Button
                label="Try again"
                variant="line"
                size="sm"
                className="self-start"
                busy={busy}
                onPress={onRetry}
            />
        </Card>
    )
}
