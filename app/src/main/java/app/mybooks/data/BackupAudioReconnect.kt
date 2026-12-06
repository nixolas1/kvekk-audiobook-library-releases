package app.mybooks.data

/** Only complete, unambiguous track signatures reconnect automatically; never match by title. */
internal fun planBackupAudioReconnect(books: List<Book>, groups: List<List<AudioTrack>>): Map<String, List<AudioTrack>> {
    val proposed = books.filter { it.tracks.isNotEmpty() && it.tracks.all { track -> track.uri.startsWith("missing://audio/") } }
        .mapNotNull { book ->
            val matches = groups.filter { it.size == book.tracks.size }.mapNotNull candidate@{ available ->
                val tracks = book.tracks.map { original ->
                    if (original.sizeBytes <= 0) return@candidate null
                    available.filter { candidate ->
                        candidate.name == original.name && candidate.sizeBytes == original.sizeBytes &&
                            (original.durationMs <= 0 || candidate.durationMs <= 0 || original.durationMs == candidate.durationMs)
                    }.singleOrNull()?.copy(managed = false, offlinePackage = false) ?: return@candidate null
                }
                tracks.takeIf { it.map(AudioTrack::uri).distinct().size == it.size }
            }
            matches.singleOrNull()?.let { book.id to it }
        }
    val uses = proposed.flatMap { it.second.map(AudioTrack::uri) }.groupingBy { it }.eachCount()
    return proposed.filter { (_, tracks) -> tracks.all { uses[it.uri] == 1 } }.toMap()
}
