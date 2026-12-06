package app.mybooks.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable

/** Time away, rather than the age of a query: active browsing never expires a search. */
internal class ExploreSearchSession(var awaySinceMs: Long? = null) {
    var destinationOpen by mutableStateOf(false)
    var activeQuery by mutableStateOf("")
    var clearRequest by mutableIntStateOf(0)
    fun clear() { activeQuery = ""; clearRequest++ }

    fun leave(nowMs: Long) {
        // Backgrounding and disposal can both arrive; retain the beginning of the absence.
        if (awaySinceMs == null) awaySinceMs = nowMs
    }

    fun resume(nowMs: Long): Boolean {
        val since = awaySinceMs
        awaySinceMs = null
        // elapsedRealtime resets on reboot; a restored timestamp from that boot is stale too.
        return since != null && (nowMs < since || nowMs - since >= INACTIVITY_MS)
    }

    companion object { const val INACTIVITY_MS = 15 * 60 * 1000L }
}

@Composable internal fun rememberExploreSearchSession() = rememberSaveable(saver = Saver(
    save = { session: ExploreSearchSession -> listOf(session.awaySinceMs ?: -1L, if (session.destinationOpen) 1L else 0L) },
    restore = { saved -> ExploreSearchSession(saved[0].takeIf { time -> time >= 0L }).also { it.destinationOpen = saved[1] == 1L } },
)) { ExploreSearchSession() }
