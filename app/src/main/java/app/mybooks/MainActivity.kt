package app.mybooks

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import app.mybooks.data.ListeningSettings
import app.mybooks.ui.LibraryRecoveryScreen
import app.mybooks.ui.NighttimeAppTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.mybooks.playback.PlaybackConnection
import app.mybooks.sources.marketplace.InstallLink
import app.mybooks.sources.marketplace.InstallLinkResult
import app.mybooks.ui.MyAudiobooks

class MainActivity : ComponentActivity() {
    private var uiStarted = false
    private val playbackDelegate = lazy { PlaybackConnection(this, initialUiActive = uiStarted) }
    private val playback by playbackDelegate
    /** A validated URL, or the raw link text if invalid so the marketplace can explain why. Preview only. */
    private var pendingInstall by mutableStateOf<String?>(null)
    private var pendingRelease by mutableStateOf<String?>(null)
    private var voiceSearch: Job? = null
    override fun onStart() {
        super.onStart()
        uiStarted = true
        if (playbackDelegate.isInitialized()) playback.setUiActive(true)
    }
    override fun onStop() {
        uiStarted = false
        if (playbackDelegate.isInitialized()) playback.setUiActive(false)
        super.onStop()
    }
    override fun onDestroy() { if (playbackDelegate.isInitialized()) playback.release(); super.onDestroy() }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingInstall?.let { outState.putString(STATE_PENDING, it) }
        pendingRelease?.let { outState.putString("pending-release", it) }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleInstallIntent(intent)
        handleReleaseIntent(intent)
        handleVoiceSearchIntent(intent)
    }
    private fun handleVoiceSearchIntent(intent: Intent?) {
        voiceSearch?.cancel()
        if (intent?.action != android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        val query = intent.getStringExtra(android.app.SearchManager.QUERY)?.take(256)
        voiceSearch = lifecycleScope.launch {
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
            val book = try {
                withContext(Dispatchers.IO) {
                    app.mybooks.playback.voiceSearchBook((application as AudiobookApp).library.dao.allBooks(), query)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { return@launch } // The existing library recovery screen owns storage failures.
            if (book != null) playback.play(book)
            else android.widget.Toast.makeText(this@MainActivity, "No downloaded book matches your search.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    private fun handleInstallIntent(intent: Intent?) {
        // Only our own VIEW links; the data is validated and only ever opens a preview.
        val data = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString ?: return
        pendingInstall = when (val r = InstallLink.parse(data)) {
            is InstallLinkResult.Valid -> r.url
            is InstallLinkResult.Invalid -> data.take(InstallLink.MAX_LINK_LENGTH)
        }
    }
    private fun handleReleaseIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(app.mybooks.releases.ReleaseAlarmReceiver.EXTRA_RELEASE_AGENDA, false) == true) {
            pendingRelease = intent.getStringExtra(app.mybooks.releases.ReleaseAlarmReceiver.EXTRA_RELEASE_KEY) ?: "agenda"
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        val theme = app.mybooks.data.effectiveTheme((application as AudiobookApp).preferences.state.value, java.time.LocalTime.now().hour)
        val dark = theme == app.mybooks.data.ThemeMode.DARK || theme == app.mybooks.data.ThemeMode.BLACK ||
            (theme == app.mybooks.data.ThemeMode.SYSTEM && resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES)
        setTheme(if (dark) R.style.Theme_MyAudiobooks_Dark else R.style.Theme_MyAudiobooks_Base)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // On recreation (rotation) restore what is still pending; never replay an already consumed launch intent.
        if (savedInstanceState != null) {
            pendingInstall = savedInstanceState.getString(STATE_PENDING)
            pendingRelease = savedInstanceState.getString("pending-release")
        } else if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            handleInstallIntent(intent)
            handleReleaseIntent(intent)
            handleVoiceSearchIntent(intent)
        }
        setContent {
            val app = application as AudiobookApp
            var retry by remember { mutableIntStateOf(0) }
            var readable by remember { mutableStateOf<Boolean?>(null) }
            LaunchedEffect(retry) {
                readable = null
                readable = try {
                    app.library.checkReadable(force = retry > 0)
                    true
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { false }
            }
            val readFailure by app.library.readFailure.collectAsStateWithLifecycle()
            MainActivityHost(
                ready = if (readFailure) false else readable,
                settings = { app.preferences.state.collectAsStateWithLifecycle().value },
                onRetry = { retry++ },
            ) {
                MyAudiobooks(app, playback, installUrl = pendingInstall, onInstallUrlConsumed = { pendingInstall = null }, releaseKey = pendingRelease, onReleaseConsumed = { pendingRelease = null })
            }
        }
    }
    private companion object { const val STATE_PENDING = "pending-install-url" }
}

/** Composes exactly one themed root branch: [appContent] owns its own [NighttimeAppTheme], while loading/recovery share one here. */
@Composable
internal fun MainActivityHost(
    ready: Boolean?,
    settings: @Composable () -> ListeningSettings,
    onRetry: () -> Unit,
    appContent: @Composable () -> Unit,
) {
    if (ready == true) {
        appContent()
    } else {
        NighttimeAppTheme(settings()) {
            if (ready == false) LibraryRecoveryScreen(onRetry)
            else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
    }
}
