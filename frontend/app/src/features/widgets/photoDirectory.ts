// Where the home screen widgets read profile pictures from (see photos.ts):
// the iOS and Android versions are photoDirectory.ios.ts and
// photoDirectory.android.ts. There's no widget elsewhere.

import type { Directory } from "expo-file-system"

export function photoDirectory(): Directory | null {
    return null
}
