package app.mybooks.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastSourceAllowListTest {
    private val files = java.nio.file.Files.createTempDirectory("cast").toFile().canonicalFile
    private val roots = listOf(files)
    private val denied = listOf(java.io.File(files, "sources"))
    private val tree = "content://com.android.externalstorage.documents/tree/primary%3ABooks"
    private val grants = listOf(tree)

    @Test fun appPrivateFilesAreAllowed() {
        val f = java.io.File(files, "transfers/a/data.audio")
        assertTrue(isCastableSource("file", f.path, "file://${f.path}", roots, denied, grants))
    }

    @Test fun foreignOrTraversingFilesAreRefused() {
        assertFalse(isCastableSource("file", "/data/data/other.app/secret", "file:///data/data/other.app/secret", roots, denied, grants))
        val sneaky = files.path + "/../outside"
        assertFalse(isCastableSource("file", sneaky, "file://$sneaky", roots, denied, grants))
        val cred = java.io.File(files, "sources/token").path
        assertFalse(isCastableSource("file", cred, "file://$cred", roots, denied, grants))
        assertFalse(isCastableSource("file", files.path + "x/a", "file://${files.path}x/a", roots, denied, grants))
    }

    @Test fun contentUrisNeedAPersistedGrant() {
        assertTrue(isCastableSource("content", null, "$tree/document/primary%3ABooks%2Fa.mp3", roots, denied, grants))
        assertTrue(isCastableSource("content", null, tree, roots, denied, grants))
        assertFalse(isCastableSource("content", null, "content://com.android.externalstorage.documents/tree/primary%3ABooksX/document/a", roots, denied, grants))
        assertFalse(isCastableSource("content", null, "content://sms/inbox", roots, denied, grants))
        assertFalse(isCastableSource("content", null, "$tree/../x", roots, denied, grants))
        assertFalse(isCastableSource("http", null, "http://x/y", roots, denied, grants))
    }
}
