// Profile pictures for the home screen widgets. A widget can't fetch anything
// itself, so each sync saves the pictures it'll show where the widget can read
// them (see photoDirectory) and hands it their file URIs. A file is named by
// the picture's version, so each new picture is downloaded once, and ones no
// longer shown are deleted.

import { File } from "expo-file-system"
import { type ApiConfig, avatarUrl } from "@shared/index"
import { photoDirectory } from "./photoDirectory"

/**
 * User ID → the file URI of their saved picture, for everyone in [people] who
 * has one that could be saved. Anyone missing gets their initial or rank.
 */
export async function saveWidgetPhotos(
    api: ApiConfig,
    people: { userID: string; avatarVersion?: number | null }[]
): Promise<Record<string, string>> {
    const dir = photoDirectory()
    if (!dir) return {}

    // File name → whose picture, from where.
    const wanted = new Map<string, { userID: string; url: string }>()
    for (const p of people) {
        const url = avatarUrl(api, p.userID, p.avatarVersion)
        if (url)
            wanted.set(`${p.userID}-${p.avatarVersion}.jpg`, {
                userID: p.userID,
                url
            })
    }

    const photos: Record<string, string> = {}
    try {
        if (!dir.exists) dir.create({ intermediates: true })
        await Promise.all(
            [...wanted].map(async ([name, { userID, url }]) => {
                const file = new File(dir, name)
                try {
                    // Idempotent: two syncs can overlap.
                    if (!file.exists)
                        await File.downloadFileAsync(url, file, {
                            idempotent: true
                        })
                    photos[userID] = file.uri
                } catch {
                    // Offline, or gone since: they get their initial this time.
                }
            })
        )
        // Pictures since replaced or removed, or of people no longer shown.
        for (const entry of dir.list())
            if (entry instanceof File && !wanted.has(entry.name)) entry.delete()
    } catch {
        // Widget pictures are best effort and must never break a sync.
    }
    return photos
}

/** Delete every saved picture, e.g. on signing out. */
export function clearWidgetPhotos(): void {
    try {
        const dir = photoDirectory()
        if (dir?.exists) dir.delete()
    } catch {
        // Best effort.
    }
}
