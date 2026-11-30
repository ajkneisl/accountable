// The Android widgets are drawn by the app itself (see render.android.tsx), so
// their pictures can live in its own documents.

import { Directory, Paths } from "expo-file-system"

export function photoDirectory(): Directory | null {
    return new Directory(Paths.document, "widget-avatars")
}
