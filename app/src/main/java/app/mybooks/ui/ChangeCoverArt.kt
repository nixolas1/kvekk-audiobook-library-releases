package app.mybooks.ui

import androidx.compose.foundation.combinedClickable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import app.mybooks.data.LibraryDao
import app.mybooks.data.UserCoverStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Keep this launcher mounted at the app root while sheets and the selected player change. */
@Composable
internal fun rememberChangeCoverArt(dao: LibraryDao, onMessage: (String) -> Unit): (String) -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    val message by rememberUpdatedState(onMessage)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = target
        target = null
        if (uri != null && id != null) scope.launch {
            try {
                UserCoverStore(context, dao).replace(id, uri)
                message("Cover art changed")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { message(failure.message ?: "Could not change cover art") }
        }
    }
    return { id ->
        if (target == null) {
            target = id
            try { launcher.launch(arrayOf("image/*")) }
            catch (_: Exception) { target = null; message("No image picker available") }
        }
    }
}

/** One gesture recognizer ensures a completed long press never also toggles playback. */
internal fun androidx.compose.ui.Modifier.playerCoverActions(
    enabled: Boolean, onToggle: () -> Unit, onChangeCover: () -> Unit,
): androidx.compose.ui.Modifier = combinedClickable(
    enabled = enabled, onLongClickLabel = "Cover options",
    onLongClick = onChangeCover, onClick = onToggle,
)
