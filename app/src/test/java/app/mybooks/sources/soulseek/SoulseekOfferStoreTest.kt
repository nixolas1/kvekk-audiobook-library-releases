package app.mybooks.sources.soulseek

import app.mybooks.sources.auth.SecretStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SoulseekOfferStoreTest {

    private fun sampleOffer(index: Int, abridged: Boolean = false): SoulseekOffer = SoulseekOffer(
        id = "offer%04d".format(index),
        username = "peer$index",
        folderPath = "@@share/Audiobooks/Book $index",
        folderLabel = "Book $index",
        inferredTitle = "Book $index",
        inferredAuthor = "Author $index",
        format = "M4B",
        bitrateKbps = 64,
        totalBytes = 100_000_000L + index,
        totalDurationMs = 3_600_000L,
        slotAvailable = true,
        uploadSpeedBytesPerSec = 500_000L,
        queueLength = 0,
        files = listOf(
            SoulseekRemoteFile(
                remotePath = "@@share\\Audiobooks\\Book $index\\book.m4b",
                fileName = "book.m4b",
                sizeBytes = 100_000_000L + index,
                bitrateKbps = 64,
                durationSeconds = 3600,
            ),
        ),
        abridged = abridged,
    )

    @Test
    fun persistsAndReloadsOffersAndPins() {
        val dir = Files.createTempDirectory("soulseek-store-test").toFile()
        try {
            val store = SoulseekOfferStore(dir, maxRecent = 10, loadAsync = false)
            val o1 = sampleOffer(1, abridged = true)
            val o2 = sampleOffer(2, abridged = false)
            store.putAll(listOf(o1, o2))
            store.pin(o1.id)

            val reloaded = SoulseekOfferStore(dir, maxRecent = 10, loadAsync = false)
            assertEquals(o1, reloaded.get(o1.id))
            assertEquals(o2, reloaded.get(o2.id))
            assertTrue(reloaded.get(o1.id)!!.abridged)
            assertFalse(reloaded.get(o2.id)!!.abridged)
            assertTrue(reloaded.isPinned(o1.id))
            assertFalse(reloaded.isPinned(o2.id))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun prunesOldestUnpinnedOffersWhileRetainingPinned() {
        val dir = Files.createTempDirectory("soulseek-prune-test").toFile()
        try {
            val store = SoulseekOfferStore(dir, maxRecent = 3, loadAsync = false)
            store.putAll((1..3).map { sampleOffer(it) })
            store.pin("offer0001")

            // Add 3 more offers -> unpinned offer0002 and offer0003 should be evicted, offer0001 retained!
            store.putAll((4..6).map { sampleOffer(it) })

            assertNotNull(store.get("offer0001"))
            assertNull(store.get("offer0002"))
            assertNull(store.get("offer0003"))
            assertNotNull(store.get("offer0004"))
            assertNotNull(store.get("offer0005"))
            assertNotNull(store.get("offer0006"))

            // Unpinning offer0001 now exceeds maxRecent=3 and prunes it as the oldest unpinned entry.
            store.unpin("offer0001")
            assertNull(store.get("offer0001"))
            assertEquals(3, store.all().size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun refusesOversizedCacheAndInvalidOfferFields() = kotlinx.coroutines.runBlocking {
        val dir = Files.createTempDirectory("soulseek-bounded-store").toFile()
        try {
            java.io.RandomAccessFile(java.io.File(dir, "offers.json"), "rw").use {
                it.setLength(SoulseekLimits.MAX_STORE_BYTES.toLong() + 1)
            }
            val store = SoulseekOfferStore(dir)
            store.awaitLoaded()
            assertTrue(store.all().isEmpty())
            val invalid = sampleOffer(1).copy(inferredTitle = "x".repeat(SoulseekLimits.MAX_PATH + 1))
            store.putAll(listOf(invalid, sampleOffer(2)))
            assertNull(store.get(invalid.id))
            assertNotNull(store.get(sampleOffer(2).id))
            assertTrue(java.io.File(dir, "offers.json").length() <= SoulseekLimits.MAX_STORE_BYTES)
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun accountStoreSavesReadsAndClearsCredentials() {
        val memory = LinkedHashMap<String, String>()
        val secrets = object : SecretStore {
            override fun read(key: String): String? = memory[key]
            override fun write(key: String, value: String) {
                memory[key] = value
            }

            override fun delete(key: String) {
                memory.remove(key)
            }
        }

        val account = SoulseekAccount(secrets)
        assertFalse(account.isSignedIn())
        assertNull(account.credentials())
        assertEquals(0L, account.state.value.generation)

        account.save(SoulseekCredentials("listener", "pw123", "slsk.example.org", 2242))
        assertTrue(account.isSignedIn())
        assertEquals("listener", account.state.value.username)
        assertEquals("slsk.example.org", account.state.value.serverHost)
        assertEquals(1L, account.state.value.generation)
        assertEquals("pw123", account.credentials()?.password)

        account.clear()
        assertFalse(account.isSignedIn())
        assertNull(account.credentials())
        assertEquals(2L, account.state.value.generation)
    }
}
