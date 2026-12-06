package app.mybooks.support

/** The only facts a support report may carry: no logs, identifiers, paths, library titles or account details. */
internal data class DiagnosticsPreview(val appVersion: String, val versionCode: Int, val androidRelease: String, val sdkInt: Int, val abis: List<String>, val model: String = "", val plugins: List<PluginDiagnostic> = emptyList(), val pluginLoadFailures: Int = 0, val libbyLending: LibbyLendingDiagnostic? = null)

/** The last Libby circulation request that was refused: HTTP status and OverDrive's reason code only. */
internal data class LibbyLendingDiagnostic(val action: String, val status: Int?, val result: String?)

/** Localized field names, supplied by the UI so the report text stays plain data here. */
/** Local configuration/authentication only; no provider connectivity claim. */
internal data class PluginDiagnostic(val sourceId: String, val enabled: Boolean = true, val signedIn: Boolean? = null)

internal fun diagnosticPluginName(sourceId: String): String = when (sourceId) {
    "audible" -> "Audible"
    "audiobookbay" -> "ABB"
    "audiobookdb" -> "AudiobookDB"
    "goodreads" -> "Goodreads"
    "com.audiobookguild.store" -> "Audiobook Guild"
    "no.deichman.libby" -> "Libby"
    "org.archive.librivox" -> "LibriVox"
    "org.openlibrary.metadata" -> "Open Library"
    "soulseek" -> "Soulseek"
    else -> sourceId.takeIf { it.length <= 64 && SAFE_PLUGIN_ID.matches(it) } ?: "Unknown plugin"
}

internal data class DiagnosticsLabels(val app: String, val android: String, val abis: String)

private val SAFE_PLUGIN_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")
private val SAFE = Regex("[A-Za-z0-9._+ -]+")
private const val MAX_FIELD = 96

/** Accepts only short platform/version tokens; rejects path, URL or address shaped values rather than partially exposing them. */
internal fun safeDiagnosticValue(raw: String?): String = raw.orEmpty().trim().takeIf { it.length <= MAX_FIELD && SAFE.matches(it) }.orEmpty()

internal fun diagnosticsPreview(versionName: String, versionCode: Int, androidRelease: String?, sdkInt: Int, abis: Array<String>?, model: String? = null, plugins: List<PluginDiagnostic> = emptyList(), pluginLoadFailures: Int = 0, libbyLending: LibbyLendingDiagnostic? = null): DiagnosticsPreview =
    DiagnosticsPreview(
        appVersion = safeDiagnosticValue(versionName), versionCode = versionCode, androidRelease = safeDiagnosticValue(androidRelease),
        pluginLoadFailures = pluginLoadFailures.coerceAtLeast(0), model = safeDiagnosticValue(model), plugins = plugins.map { it.copy(sourceId = safeDiagnosticValue(it.sourceId)) },
        sdkInt = sdkInt, abis = abis.orEmpty().map(::safeDiagnosticValue).filter { it.isNotEmpty() },
        libbyLending = libbyLending?.let { LibbyLendingDiagnostic(it.action.takeIf { action -> action == "hold" || action == "borrow" }.orEmpty(), it.status?.takeIf { s -> s in 100..599 }, it.result?.takeIf { result -> result.matches(Regex("[A-Za-z0-9_]{1,64}")) }) }
            ?.takeIf { it.action.isNotEmpty() },
    )

internal fun diagnosticsText(d: DiagnosticsPreview, labels: DiagnosticsLabels): String = buildString {
    appendLine("${labels.app}: ${d.appVersion} (${d.versionCode})")
    appendLine("${labels.android}: ${d.androidRelease} (API ${d.sdkInt})")
    if (d.model.isNotEmpty()) appendLine("Device: ${d.model}")
    append("${labels.abis}: ${d.abis.joinToString(", ").ifEmpty { "-" }}")
    if (d.plugins.isNotEmpty() || d.pluginLoadFailures > 0) append("\n\nPlugins")
    d.plugins.forEach { plugin ->
        val state = when {
            !plugin.enabled -> "disabled"
            plugin.signedIn == true -> "signed in"
            plugin.signedIn == false -> "signed out"
            else -> "enabled"
        }
        append("\n${diagnosticPluginName(plugin.sourceId)} · $state")
    }
    if (d.pluginLoadFailures > 0) append("\nFailed to load: ${d.pluginLoadFailures}")
    d.libbyLending?.let { append("\n\nLibby\nLast ${it.action} request rejected: HTTP ${it.status ?: "none"}, result ${it.result ?: "unclassified"}") }
}
