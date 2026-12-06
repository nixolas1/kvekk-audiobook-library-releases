package app.mybooks.playback

/** A chapter label describes an actual boundary; a lone file named for its book is not a chapter. */
internal fun sessionChapterLabel(
    chapters: List<AudioChapter>, trackIndex: Int, positionMs: Long,
    bookTitle: String, trackName: String?, trackCount: Int,
): String? {
    val index = ChapterNavigation.indexAt(chapters, trackIndex, positionMs)
    val chapter = chapters.getOrNull(index)?.title?.trim()?.takeIf { it.isNotEmpty() }
    if (chapter != null && !chapter.equals(bookTitle.trim(), ignoreCase = true)) return chapter
    val track = trackName?.trim()?.takeIf { it.isNotEmpty() && !it.equals(bookTitle.trim(), ignoreCase = true) }
    if (track != null) return track
    return if (trackCount > 1 && trackIndex in 0 until trackCount) "Track ${trackIndex + 1} of $trackCount" else null
}
