package api

import java.util.UUID

/** [this] as a UUID, or null if it isn't one. */
fun String.toUUIDOrNull(): UUID? = runCatching { UUID.fromString(this) }.getOrNull()
