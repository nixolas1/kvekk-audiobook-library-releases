package app.mybooks.data

import java.net.URI

/** A deletion target must be one audio row, never a MediaStore collection or query. */
internal fun mediaAudioItemId(value: String): Long? = runCatching {
    val uri = URI(value)
    if (uri.scheme != "content" || uri.rawAuthority != "media" || uri.rawQuery != null || uri.rawFragment != null) return@runCatching null
    val parts = Regex("^/[A-Za-z0-9_-]+/audio/media/([1-9][0-9]*)$").matchEntire(uri.rawPath ?: "") ?: return@runCatching null
    parts.groupValues[1].toLongOrNull()
}.getOrNull()
