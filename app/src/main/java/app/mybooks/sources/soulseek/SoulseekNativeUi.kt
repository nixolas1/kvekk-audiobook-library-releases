package app.mybooks.sources.soulseek

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.AudiobookApp
import app.mybooks.data.Book
import app.mybooks.data.hasAudio
import app.mybooks.downloads.TransferJob
import app.mybooks.downloads.TransferKind
import app.mybooks.downloads.TransferStates
import app.mybooks.sources.CatalogBook
import app.mybooks.sources.sourceEnabled
import app.mybooks.ui.DownloadProgressIndicator
import app.mybooks.ui.LocalDetailDownloads
import app.mybooks.ui.LocalDetailSnackbar
import app.mybooks.ui.SourceOfferActionLabel
import app.mybooks.ui.SourceCardFooter
import app.mybooks.ui.SourceLogo
import app.mybooks.ui.sources.NativeSourceUi
import app.mybooks.ui.sources.SourceCardPresentation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Injectable account & acquisition operations support deterministic UI tests without real credentials. */
internal interface SoulseekAccountUi {
    val accountState: StateFlow<SoulseekAccountState>
    val connectionState: StateFlow<SoulseekConnectionState>
    suspend fun signIn(username: String, password: String, host: String, port: Int)
    suspend fun checkConnection() {}
    fun disconnect()
    fun offer(offerId: String): SoulseekOffer?
    suspend fun acquire(offer: CatalogBook, targetBook: Book?): String
    fun isDiscoveryEnabled(): Boolean? = null
}

internal class SoulseekNativeUi(
    private val app: AudiobookApp,
    private val repository: SoulseekLibraryRepository,
    private val account: SoulseekAccount = SoulseekAccount.get(app),
    private val testAccount: SoulseekAccountUi? = null,
) : NativeSourceUi {

    override val sourceId = SoulseekSource.ID
    override val title = SoulseekSource.NAME

    private val accountAdapter: SoulseekAccountUi by lazy {
        testAccount ?: object : SoulseekAccountUi {
            override val accountState: StateFlow<SoulseekAccountState> get() = account.state
            override val connectionState: StateFlow<SoulseekConnectionState> get() = repository.connectionState
            override suspend fun signIn(username: String, password: String, host: String, port: Int) =
                repository.signIn(username, password, host, port)
            override suspend fun checkConnection() = repository.checkConnection()
            override fun disconnect() = repository.disconnect()
            override fun offer(offerId: String): SoulseekOffer? = repository.offer(offerId)
            override suspend fun acquire(offer: CatalogBook, targetBook: Book?): String =
                repository.acquire(offer, targetBook)
        }
    }

    @Composable
    override fun card(): SourceCardPresentation {
        val state by accountAdapter.accountState.collectAsStateWithLifecycle()
        val username = state.username
        return SourceCardPresentation(
            icon = Icons.Rounded.Hub,
            description = SoulseekSource.DESCRIPTION,
            kind = "Peer-to-peer downloads",
            status = if (state.signedIn && !username.isNullOrBlank()) "Connected as $username" else null,
            managementLabel = "Manage Soulseek",
        )
    }

    override fun hasCatalogActions(book: CatalogBook): Boolean = book.sourceId == SoulseekSource.ID

    @Composable
    override fun CatalogActions(book: CatalogBook) {
        CatalogAcquisition(book, targetBook = null)
    }

    @Composable
    override fun CatalogAcquisition(book: CatalogBook, targetBook: Book?) {
        if (book.sourceId != SoulseekSource.ID) return
        val jobs by app.transfers.jobs.collectAsStateWithLifecycle()
        val localBooks by app.library.books.collectAsStateWithLifecycle(initialValue = emptyList())
        val accountState by accountAdapter.accountState.collectAsStateWithLifecycle()
        val downloads = LocalDetailDownloads.current
        val snackbar = LocalDetailSnackbar.current
        val scope = rememberCoroutineScope()

        val locator = SoulseekLibraryRepository.locatorFor(book.id)
        val activeJob = jobs.firstOrNull {
            it.kind == TransferKind.SOULSEEK && it.source == locator && it.state !in TransferStates.terminal
        }
        val savedBook = targetBook ?: localBooks.firstOrNull {
            it.acquisitionUri == locator || (it.sourceId == SoulseekSource.ID && it.sourceBookId == book.id)
        }
        val statusLine = remember(book.availabilityLabel) {
            book.availabilityLabel?.takeIf(String::isNotBlank) ?: "Peer-to-peer audio"
        }

        var busy by remember(book.id) { mutableStateOf(false) }
        var errorMessage by remember(book.id) { mutableStateOf<String?>(null) }

        when {
            savedBook?.hasAudio == true -> {
                SourceCardFooter(null, statusLine) {
                    FilledTonalButton(onClick = { downloads.onPlayBook?.invoke(savedBook) }) {
                        Text("Play")
                    }
                }
            }
            activeJob != null -> {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SourceCardFooter(null, activeJob.detail?.takeIf(String::isNotBlank) ?: soulseekJobStatusText(activeJob, statusLine)) {
                        TextButton(onClick = downloads.openDownloads) {
                            Text("Downloads", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (activeJob.state in TransferStates.active) {
                        DownloadProgressIndicator(activeJob.progress.takeIf { activeJob.progressKnown })
                    }
                }
            }
            !accountState.signedIn -> {
                SourceCardFooter(null, "Sign in to Soulseek in Sources") {}
            }
            else -> {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SourceCardFooter(null, statusLine) {
                        FilledTonalButton(
                            enabled = !busy,
                            onClick = {
                                errorMessage = null
                                if (app.preferences.destination == null) {
                                    downloads.chooseDownloadFolder?.invoke()
                                    scope.launch { snackbar?.showSnackbar("Choose a download folder first.") }
                                    return@FilledTonalButton
                                }
                                busy = true
                                scope.launch {
                                    try {
                                        accountAdapter.acquire(book, targetBook)
                                        downloads.openDownloads()
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (e: Exception) {
                                        val msg = e.message?.takeIf(String::isNotBlank)
                                            ?: "Could not start Soulseek download."
                                        errorMessage = msg
                                        snackbar?.showSnackbar(msg)
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                        ) {
                            if (busy) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                            }
                            if (busy) Text("Starting…") else SourceOfferActionLabel("Download")
                        }
                    }
                    errorMessage?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    @Composable
    override fun Management(
        padding: PaddingValues,
        activeBookId: String?,
        onPlay: (Book) -> Unit,
        onDownload: (Book) -> Unit,
    ) {
        val accountState by accountAdapter.accountState.collectAsStateWithLifecycle()
        val connectionState by accountAdapter.connectionState.collectAsStateWithLifecycle()
        val discoverySelection by app.sources.discoverySelection.collectAsStateWithLifecycle()
        val discoveryEnabled = accountAdapter.isDiscoveryEnabled()
            ?: sourceEnabled(discoverySelection, SoulseekSource.ID)
        val scope = rememberCoroutineScope()
        val passwordFocus = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current

        var username by rememberSaveable { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var serverHost by rememberSaveable { mutableStateOf(SoulseekServerConfig.DEFAULT_HOST) }
        var serverPort by rememberSaveable { mutableStateOf(SoulseekServerConfig.DEFAULT_PORT.toString()) }
        var serverSettingsExpanded by rememberSaveable { mutableStateOf(false) }
        var aboutExpanded by rememberSaveable { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }

        var checkingConnection by remember(accountState.generation) { mutableStateOf(false) }
        var checkMessage by remember(accountState.generation) { mutableStateOf<String?>(null) }
        var checkError by remember(accountState.generation) { mutableStateOf<String?>(null) }

        val canSignIn = !busy && username.isNotBlank() && password.isNotBlank()
        fun submit() {
            if (!canSignIn) return
            val parsedPort = serverPort.trim().toIntOrNull()
            if (parsedPort == null || parsedPort !in 1..65535) {
                error = "Server port must be between 1 and 65535."
                return
            }
            val enteredUsername = username.trim()
            val enteredPassword = password
            val enteredHost = serverHost.trim().ifEmpty { SoulseekServerConfig.DEFAULT_HOST }
            keyboard?.hide()
            password = ""
            busy = true
            error = null
            scope.launch {
                try {
                    accountAdapter.signIn(enteredUsername, enteredPassword, enteredHost, parsedPort)
                    username = ""
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    error = e.message?.takeIf(String::isNotBlank)
                        ?: "Could not sign in to Soulseek. Check your credentials and connection."
                } finally {
                    busy = false
                }
            }
        }

        // Scaffold already applies its bar/system padding; consume it before applying the remaining IME inset.
        Column(Modifier.fillMaxSize().consumeWindowInsets(padding).imePadding()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth().testTag("soulseek-management-header"),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                SourceLogo(SoulseekSource.ID, Modifier.padding(8.dp))
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    "Soulseek",
                                    fontFamily = FontFamily.Serif,
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                val subtitle = if (accountState.signedIn && !accountState.username.isNullOrBlank()) {
                                    "Connected as ${accountState.username}"
                                } else {
                                    "Not connected"
                                }
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (!accountState.signedIn) {
                    item {
                        Text(
                            "Sign in with your Soulseek or Seeker account to download audiobooks from peers. " +
                                "Book metadata comes from your other sources.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it; error = null },
                                label = { Text("Username") },
                                keyboardOptions = KeyboardOptions(
                                    autoCorrectEnabled = false,
                                    capitalization = KeyboardCapitalization.None,
                                    imeAction = ImeAction.Next,
                                ),
                                keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }),
                                singleLine = true,
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it; error = null },
                                label = { Text("Password") },
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    autoCorrectEnabled = false,
                                    capitalization = KeyboardCapitalization.None,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(onDone = { submit() }),
                                singleLine = true,
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().focusRequester(passwordFocus),
                            )
                            Button(
                                enabled = canSignIn,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                onClick = ::submit,
                            ) {
                                Text(if (busy) "Signing in…" else "Sign in")
                            }
                            if (busy) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                            error?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }

                    item {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }

                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SoulseekDisclosureRow(
                                label = "Server settings",
                                expanded = serverSettingsExpanded,
                                onToggle = { serverSettingsExpanded = !serverSettingsExpanded },
                            )
                            if (serverSettingsExpanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    OutlinedTextField(
                                        value = serverHost,
                                        onValueChange = { serverHost = it; error = null },
                                        label = { Text("Host") },
                                        keyboardOptions = KeyboardOptions(
                                            autoCorrectEnabled = false,
                                            capitalization = KeyboardCapitalization.None,
                                        ),
                                        singleLine = true,
                                        enabled = !busy,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedTextField(
                                        value = serverPort,
                                        onValueChange = { serverPort = it.filter(Char::isDigit).take(5); error = null },
                                        label = { Text("Port") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        enabled = !busy,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }

                            SoulseekDisclosureRow(
                                label = "About Soulseek accounts",
                                expanded = aboutExpanded,
                                onToggle = { aboutExpanded = !aboutExpanded },
                            )
                            if (aboutExpanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "You can reuse your existing Soulseek or Seeker account.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        "Unused usernames are registered automatically on first sign-in. " +
                                            "Soulseek does not have password recovery, so save your password safely.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        "On mobile networks, Kvekk connects directly to peers with open listening ports.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "Server",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        "${accountState.serverHost}:${accountState.serverPort}",
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "Status",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    val (statusText, statusColor) = when (val conn = connectionState) {
                                        is SoulseekConnectionState.Connected ->
                                            "Connected" to MaterialTheme.colorScheme.primary
                                        SoulseekConnectionState.Connecting ->
                                            "Connecting…" to MaterialTheme.colorScheme.onSurface
                                        is SoulseekConnectionState.Error ->
                                            conn.message to MaterialTheme.colorScheme.error
                                        SoulseekConnectionState.Disconnected ->
                                            "Idle · connects when searching or downloading" to MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                    Text(statusText, style = MaterialTheme.typography.bodyMedium, color = statusColor)
                                }
                            }
                        }
                    }

                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                FilledTonalButton(
                                    enabled = !checkingConnection,
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    onClick = {
                                        checkingConnection = true
                                        checkMessage = null
                                        checkError = null
                                        scope.launch {
                                            try {
                                                accountAdapter.checkConnection()
                                                checkMessage = "Connected to ${accountState.serverHost}"
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (e: Exception) {
                                                checkError = e.message?.takeIf(String::isNotBlank)
                                                    ?: "Could not reach ${accountState.serverHost}."
                                            } finally {
                                                checkingConnection = false
                                            }
                                        }
                                    },
                                ) {
                                    if (checkingConnection) {
                                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text(
                                        if (checkingConnection) "Checking…" else "Check connection",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OutlinedButton(
                                    enabled = !checkingConnection,
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    onClick = {
                                        checkMessage = null
                                        checkError = null
                                        accountAdapter.disconnect()
                                    },
                                ) {
                                    Text(
                                        "Sign out",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            checkMessage?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            checkError
                                ?.takeIf { it != (connectionState as? SoulseekConnectionState.Error)?.message }
                                ?.let {
                                    Text(
                                        it,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                        }
                    }

                    if (!discoveryEnabled) {
                        item {
                            Text(
                                "Turn on Soulseek in Sources to check peers automatically on Book details.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SoulseekDisclosureRow(
    label: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = if (expanded) "Collapse $label" else "Expand $label", onClick = onToggle)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(
            if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun soulseekJobStatusText(job: TransferJob, fallback: String): String = when (job.state) {
    TransferStates.QUEUED -> "Queued in Downloads"
    TransferStates.RESOLVING -> "Preparing download…"
    TransferStates.DOWNLOADING -> "Downloading${if (job.progressKnown) " · ${(job.progress * 100).toInt().coerceIn(0, 100)}%" else "…"}"
    TransferStates.PROCESSING -> "Checking audio files…"
    TransferStates.PUBLISHING -> "Saving to library…"
    TransferStates.PAUSED -> "Download paused"
    TransferStates.NEEDS_STORAGE -> "Choose a download folder"
    else -> fallback
}
