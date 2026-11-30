// The iOS widgets run in their own extension, so their pictures go in the App
// Group container the app shares with it, under expo-widgets' directory for
// exactly this.

import { isRunningInExpoGo } from "expo"
import { Directory } from "expo-file-system"

export function photoDirectory(): Directory | null {
    // Expo Go doesn't ship expo-widgets; requiring it there throws.
    if (isRunningInExpoGo()) return null
    try {
        const { widgetsDirectory } =
            require("expo-widgets") as typeof import("expo-widgets")
        return widgetsDirectory
            ? new Directory(widgetsDirectory, "avatars")
            : null
    } catch {
        return null
    }
}
