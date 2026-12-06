package app.mybooks.sources.audiobookshelf

import java.security.MessageDigest

/** URL fallback is deliberately conservative: rotating URLs invalidate staging, never preserve uncertain bytes. */
internal fun audiobookshelfTrackKey(track: AudiobookshelfTrack): String = track.ino?.takeIf { it.isNotBlank() }
    ?: track.contentUrl.takeIf { it.isNotBlank() }?.let { "url-sha256:${audiobookshelfDigest(it)}" }
    ?: error("Server audio identity is missing. Refresh this recording.")

internal fun audiobookshelfMediaRevision(tracks: List<AudiobookshelfTrack>): String = audiobookshelfDigest(
    tracks.joinToString("|") { "${audiobookshelfTrackKey(it)}:${it.index}:${it.durationSeconds}:${it.startOffsetSeconds}" })

private fun audiobookshelfDigest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
