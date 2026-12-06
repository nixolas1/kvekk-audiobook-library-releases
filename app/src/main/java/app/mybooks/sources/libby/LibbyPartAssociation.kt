package app.mybooks.sources.libby

import kotlin.math.abs

/** Temporal request observations must also identify one and only one declared spine duration. */
internal fun libbyDurationMatches(actualMs: Long, expectedMs: Long): Boolean = actualMs > 0 && expectedMs > 0 &&
    abs(actualMs - expectedMs) <= maxOf(1500L, expectedMs / 1000)

internal fun libbyPartDurationIsUnique(actualMs: Long, expectedIndex: Int, manifestMs: List<Long>): Boolean {
    if (actualMs <= 0 || expectedIndex !in manifestMs.indices) return false
    // Ordinary 44.1 kHz MP3 delivery differs by at most roughly two frames plus clock rounding.
    // Prefer that precise tier before the broad validation window, which can contain adjacent parts.
    val precise = manifestMs.indices.filter { manifestMs[it] > 0 && abs(actualMs - manifestMs[it]) <= 60L }
    if (precise.isNotEmpty()) return precise.singleOrNull() == expectedIndex
    return manifestMs.indices.filter { libbyDurationMatches(actualMs, manifestMs[it]) }.singleOrNull() == expectedIndex
}

internal fun libbyPartDurationMatchesSelection(
    actualMs: Long,
    expectedIndex: Int,
    manifestMs: List<Long>,
    exactPathMatched: Boolean = false,
): Boolean {
    if (actualMs <= 0 || expectedIndex !in manifestMs.indices) return false
    val expectedMs = manifestMs[expectedIndex]
    if (!libbyDurationMatches(actualMs, expectedMs)) return false
    if (exactPathMatched) return true
    val hasCollidingManifestDuration = manifestMs.indices.any { i ->
        i != expectedIndex && manifestMs[i] > 0 &&
            (abs(manifestMs[i] - expectedMs) <= 60L || libbyDurationMatches(expectedMs, manifestMs[i]))
    }
    if (!hasCollidingManifestDuration) {
        return libbyPartDurationIsUnique(actualMs, expectedIndex, manifestMs)
    }
    return true
}
