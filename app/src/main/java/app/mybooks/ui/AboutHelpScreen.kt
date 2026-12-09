package app.mybooks.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mybooks.BuildConfig
import app.mybooks.DistributionChannel
import app.mybooks.R
import app.mybooks.support.*
import app.mybooks.updates.UpdateSection

/** Plain scrollable About & Help page: privacy, support, limits, attribution, safe diagnostics and offline licence notices. */
@Composable internal fun AboutHelpScreen(plugins: List<PluginDiagnostic> = emptyList(), pluginLoadFailures: Int = 0, libbyLending: LibbyLendingDiagnostic? = null, onWelcome: () -> Unit = {}) {
    val gameAction = stringResource(R.string.frog_game_version_action)
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    var gameOpen by rememberSaveable { mutableStateOf(false) }
    if (gameOpen) FrogGameDialog(onDismiss = { gameOpen = false })
    var licenseOpen by rememberSaveable { mutableStateOf(false) }
    if (licenseOpen) AlertDialog(onDismissRequest = { licenseOpen = false }, title = { Text("App license") },
        text = { Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            Body(R.string.about_app_license_body)
            LicenseText(context, "app-license.txt")
        } }, confirmButton = { TextButton(onClick = { licenseOpen = false }) { Text("Close") } })
    var linkFailed by remember { mutableStateOf(false) }
    val open = { url: String -> linkFailed = runCatching { uri.openUri(url) }.isFailure }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            FrogArtwork(Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.about_app_name), style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = { gameOpen = true }, contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.heightIn(min = 48.dp).semantics { onClick(label = gameAction, action = null) }) {
                    Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Body(R.string.about_tagline)
        HorizontalDivider()
        UpdateSection(open = open)
        AboutActionRow(Icons.Rounded.WavingHand, stringResource(R.string.frog_run_welcome), onClick = onWelcome)
        AboutActionRow(Icons.Rounded.Description, "App license", "GNU GPL v3.0", onClick = { licenseOpen = true })
        AboutActionRow(Icons.Rounded.LibraryBooks, "Third-party notices", onClick = { open(SupportLinks.NOTICES_URL) })

        if (DistributionChannel.isPlayDistribution) {
            AboutActionRow(Icons.Rounded.PrivacyTip, "Privacy policy", onClick = { open(SupportLinks.PLAY_PRIVACY_URL) })
        }
        Heading(R.string.about_privacy_heading)
        Body(R.string.about_privacy_no_account)
        Body(R.string.about_privacy_stored)
        Text(stringResource(R.string.about_privacy_network_heading), style = MaterialTheme.typography.titleSmall)
        Body(R.string.about_privacy_network_search)
        Body(R.string.about_privacy_network_accounts)
        Body(R.string.about_privacy_network_downloads)
        Body(R.string.about_privacy_network_github)
        Body(R.string.about_privacy_third_parties, muted = true)

        Heading(R.string.about_help_heading)
        Body(R.string.about_help_body)
        FilledTonalButton(onClick = { open(SupportLinks.helpUrl()) }) { Text(if (DistributionChannel.isPlayDistribution) "Contact support" else stringResource(R.string.about_help_open_project)) }
        if (!DistributionChannel.isPlayDistribution) TextButton(onClick = { open(SupportLinks.SOURCES_URL) }) { Text(stringResource(R.string.about_help_open_sources)) }
        if (linkFailed) Text(stringResource(R.string.about_link_failed, if (DistributionChannel.isPlayDistribution) SupportLinks.PLAY_SUPPORT_URL else SupportLinks.PROJECT_URL), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

        if (!DistributionChannel.isPlayDistribution) {
            Heading(R.string.about_contribute_heading)
            Body(R.string.about_contribute_body)
            TextButton(onClick = { open(SupportLinks.PROJECT_URL + "/blob/main/CONTRIBUTING.md") }) { Text(stringResource(R.string.about_contribute_open)) }
        }

        Heading(R.string.about_limits_heading)
        Body(R.string.about_limit_autoplay)
        Body(R.string.about_limit_unofficial)
        Body(R.string.about_limit_series)
        Body(R.string.about_limit_affiliation, muted = true)

        Heading(R.string.about_credits_heading)
        Body(R.string.about_credits_body)
        TextButton(onClick = { open(SupportLinks.LOOT_TABLE_URL) }) { Text(stringResource(R.string.about_credits_open_upstream)) }
        // The existing series picks asset stays the single copy of the upstream notice.
        Collapsible(stringResource(R.string.about_credits_show_license), stringResource(R.string.about_credits_hide_license)) { LicenseText(context, "series-picks/LICENSE.txt") }

        DiagnosticsSection(context, plugins, pluginLoadFailures, libbyLending)

        Spacer(Modifier.height(24.dp))
    }
}

@Composable private fun DiagnosticsSection(context: Context, plugins: List<PluginDiagnostic>, pluginLoadFailures: Int, libbyLending: LibbyLendingDiagnostic?) {
    val preview = remember(plugins, pluginLoadFailures, libbyLending) { diagnosticsPreview(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, Build.VERSION.RELEASE, Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS, Build.MODEL, plugins, pluginLoadFailures, libbyLending) }
    val labels = DiagnosticsLabels(stringResource(R.string.about_diag_label_app), stringResource(R.string.about_diag_label_android), stringResource(R.string.about_diag_label_abis))
    val text = remember(preview, labels) { diagnosticsText(preview, labels) }
    val clipLabel = stringResource(R.string.about_diag_clipboard_label)
    val shareTitle = stringResource(R.string.about_diag_share_title)
    var copied by remember { mutableStateOf(false) }
    Heading(R.string.about_diag_heading)
    Body(R.string.about_diag_body)
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Text(text, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(16.dp))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(onClick = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(clipLabel, text))
            copied = true
        }) { Text(stringResource(R.string.about_diag_copy)) }
        OutlinedButton(onClick = {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            runCatching { context.startActivity(Intent.createChooser(send, shareTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }) { Text(stringResource(R.string.about_diag_share)) }
        if (copied) Text(stringResource(R.string.about_diag_copied), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable private fun LicenseText(context: Context, assetPath: String) {
    val text = remember(assetPath) { context.readNoticeAsset(assetPath) }
    Text(text ?: stringResource(R.string.about_text_unavailable), style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 15.sp),
        fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 8.dp))
}

@Composable private fun Heading(id: Int) {
    Text(stringResource(id), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 16.dp))
}

@Composable private fun Body(id: Int, muted: Boolean = false) {
    Text(stringResource(id), style = MaterialTheme.typography.bodyMedium,
        color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
}

@Composable private fun Collapsible(showTitle: String, hideTitle: String = showTitle, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable(showTitle) { mutableStateOf(false) }
    val action = stringResource(if (open) R.string.about_collapse else R.string.about_expand)
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = action) { open = !open },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(if (open) hideTitle else showTitle, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.primary)
        }
        if (open) content()
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable private fun AboutActionRow(icon: ImageVector, title: String, subtitle: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider()
}
