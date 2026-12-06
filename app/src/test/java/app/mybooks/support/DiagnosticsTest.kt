package app.mybooks.support

import org.junit.Assert.*
import org.junit.Test

class DiagnosticsTest {
    private val labels = DiagnosticsLabels("App", "Android", "CPU")

    @Test fun reportContainsOnlyVersionAndPlatformFacts() {
        val preview = diagnosticsPreview("0.9.8", 22, "15", 35, arrayOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("App: 0.9.8 (22)\nAndroid: 15 (API 35)\nCPU: arm64-v8a, armeabi-v7a", diagnosticsText(preview, labels))
    }

    @Test fun unexpectedPathsAndAddressesAreRejected() {
        assertEquals("", safeDiagnosticValue("/data/user/0/books"))
        assertEquals("1.2.3", safeDiagnosticValue("1.2.3\n"))
        assertFalse(safeDiagnosticValue("a@b.example:8080/x?token=1").any { it in "@:/?=" })
        assertEquals("", safeDiagnosticValue("x".repeat(100)))
        assertEquals("", safeDiagnosticValue(null))
    }

    @Test fun compactPluginsUseOneHeaderAndLocalStateOnly() {
        val report = diagnosticsText(diagnosticsPreview("2026.10.28.1", 60, "17", 37, arrayOf("arm64-v8a"), "Pixel 10 Pro",
            listOf(PluginDiagnostic("audible", signedIn = true), PluginDiagnostic("audiobookbay", signedIn = false),
                PluginDiagnostic("no.deichman.libby"))), labels)
        assertEquals("App: 2026.10.28.1 (60)\nAndroid: 17 (API 37)\nDevice: Pixel 10 Pro\nCPU: arm64-v8a\n\nPlugins\nAudible · signed in\nABB · signed out\nLibby · enabled", report)
        listOf("Plugin:", "enabled=true", "Loaded", "No account required", "Failed to load").forEach { assertFalse(report.contains(it)) }
    }

    @Test fun disabledAndFailuresStayVisibleWithoutRawErrors() {
        val preview = diagnosticsPreview("1", 1, null, 26, null, plugins = listOf(PluginDiagnostic("org.example.source", false, true)), pluginLoadFailures = 2)
        val report = diagnosticsText(preview, labels)
        assertTrue(report.contains("org.example.source · disabled"))
        assertTrue(report.endsWith("Failed to load: 2"))
        assertFalse(diagnosticsText(preview.copy(pluginLoadFailures = 0), labels).contains("Failed to load"))
    }

    @Test fun namesAreStaticAndUnknownIdsRemainSafe() {
        assertEquals("Audiobook Guild", diagnosticPluginName("com.audiobookguild.store"))
        assertEquals("Libby", diagnosticPluginName("no.deichman.libby"))
        assertEquals("LibriVox", diagnosticPluginName("org.archive.librivox"))
        assertEquals("Open Library", diagnosticPluginName("org.openlibrary.metadata"))
        assertEquals("org.example.source", diagnosticPluginName("org.example.source"))
        listOf("Libby · My personal library", "https://example.org/?token=secret", "a\nb", "x".repeat(65)).forEach {
            assertEquals("Unknown plugin", diagnosticPluginName(it))
        }
    }

    @Test fun missingAbisRenderAsDash() {
        val preview = diagnosticsPreview("1", 1, null, 26, null)
        assertEquals("App: 1 (1)\nAndroid:  (API 26)\nCPU: -", diagnosticsText(preview, labels))
    }

    @Test fun lendingReportKeepsOnlyActionStatusAndReasonCode() {
        fun preview(diagnostic: LibbyLendingDiagnostic) = diagnosticsPreview("1", 1, null, 26, null, libbyLending = diagnostic)
        val report = diagnosticsText(preview(LibbyLendingDiagnostic("hold", 400, "PatronHasHoldOnTitle")), labels)
        assertTrue(report.endsWith("Last hold request rejected: HTTP 400, result PatronHasHoldOnTitle"))
        listOf("private title", "https://example.org/?token=secret", "x".repeat(65)).forEach { unsafe ->
            assertNull(preview(LibbyLendingDiagnostic("borrow", 400, unsafe)).libbyLending?.result)
        }
        assertNull(preview(LibbyLendingDiagnostic("personal card", 400, "UnknownError")).libbyLending)
        assertNull(preview(LibbyLendingDiagnostic("hold", 999, "UnknownError")).libbyLending?.status)
    }

}
