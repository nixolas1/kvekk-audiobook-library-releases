package app.mybooks.downloads.audible

import app.mybooks.playback.AudioChapter
import app.mybooks.sources.auth.SecretStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class AudibleOfflinePackageStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val id = "c3a154be-4fe2-4f41-b24f-b485c0a85182"
    private val other = "8581b380-9b0f-4326-8d7f-c1ac94105c6e"
    private val payload = byteArrayOf(2, 3, 5, 7, 11)
    private class Memory : SecretStore {
        val values = mutableMapOf<String, String>()
        var failPackageWrite = false
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) {
            if (failPackageWrite && key.startsWith("audible.offline.package.")) throw IOException("Injected pointer write failure")
            values[key] = value
        }
        override fun delete(key: String) { values.remove(key) }
    }
    private fun record(id: String = this.id, completed: Boolean = true) = AudibleOfflinePackageStore.Record(
        id, "B012345678", "opaque-account-scope", "opaque-recording", "mp4a.40.42", byteArrayOf(13, 17, 19),
        1000, listOf(AudioChapter("One", 0, 0, 1000)), if (completed) payload.size.toLong() else 0,
        if (completed) 44_100 else 0, if (completed) 2 else 0)
    private fun stage(store: AudibleOfflinePackageStore, id: String = this.id) = store.stage(id).apply { File(this, "media.mp4").writeBytes(payload) }
    private fun assertInvalidStage(block: () -> Unit) {
        val error = assertThrows(RuntimeException::class.java) { block() }
        assertTrue(error is IllegalArgumentException || error is IllegalStateException)
    }
    private fun assertRecord(expected: AudibleOfflinePackageStore.Record, actual: AudibleOfflinePackageStore.Record?) {
        assertNotNull(actual); actual!!
        assertEquals(expected.id, actual.id); assertEquals(expected.accountScope, actual.accountScope)
        assertEquals(expected.identity, actual.identity); assertEquals(expected.codec, actual.codec)
        assertArrayEquals(expected.keySetId, actual.keySetId); assertEquals(expected.chapters, actual.chapters)
        assertEquals(expected.bytes, actual.bytes); assertEquals(expected.decodedSampleRate, actual.decodedSampleRate)
        assertEquals(expected.decodedChannels, actual.decodedChannels)
    }

    @Test fun nativeGrantIsPersistedBeforeMediaButDoesNotExposeAReadyPackage() {
        val memory = Memory(); val root = temporary.newFolder("packages")
        val store = AudibleOfflinePackageStore(root, memory)
        val stage = store.stage(id); val pending = record(completed = false)
        store.savePending(stage, pending)
        assertRecord(pending, AudibleOfflinePackageStore(root, memory).pending(stage))
        assertNull(store.read(id))
        assertEquals(listOf(stage), store.pendingStages(id))
        assertFalse(File(stage, "lease").readText().contains("opaque-account-scope"))
        assertFalse(File(stage, "lease").readText().contains("B012345678"))
        assertTrue(memory.values.keys.all { it.length <= 100 })
    }

    @Test fun completedCommitPublishesVerifiedMediaAndEncryptedMetadataTogether() {
        val memory = Memory(); val store = AudibleOfflinePackageStore(temporary.newFolder(), memory)
        val stage = stage(store); val record = record()
        store.commit(stage, record)
        assertFalse(stage.exists()); assertArrayEquals(payload, store.media(id).readBytes())
        assertRecord(record, store.read(id))
        assertTrue(store.pendingStages(id).isEmpty())
        assertFalse(File(store.folder(id), "lease").exists())
        assertEquals(listOf("media.mp4"), store.folder(id).list()!!.toList())
        assertFalse(record.toString().contains("opaque-account-scope"))
    }

    @Test fun pointerWriteFailureAfterAtomicRenameRecoversWithoutDownloadingAgain() {
        val memory = Memory(); val root = temporary.newFolder(); val store = AudibleOfflinePackageStore(root, memory)
        val stage = stage(store); val record = record()
        memory.failPackageWrite = true
        assertThrows(IOException::class.java) { store.commit(stage, record) }
        assertFalse(stage.exists()); assertArrayEquals(payload, store.media(id).readBytes())
        assertTrue(File(store.folder(id), "lease").exists())
        memory.failPackageWrite = false
        val reopened = AudibleOfflinePackageStore(root, memory)
        assertRecord(record, reopened.read(id))
        assertArrayEquals(payload, reopened.media(id).readBytes())
        assertFalse(File(reopened.folder(id), "lease").exists())
        assertTrue(memory.values.keys.none { it.startsWith("audible.offline.pending.") })
    }

    @Test fun corruptCompletedOrPendingMetadataFailsClosedWithoutDeletingAudio() {
        val memory = Memory(); val root = temporary.newFolder(); val store = AudibleOfflinePackageStore(root, memory)
        store.commit(stage(store), record())
        memory.values["audible.offline.package.$id"] = "invalid metadata"
        assertNull(AudibleOfflinePackageStore(root, memory).read(id))
        assertArrayEquals(payload, store.media(id).readBytes())
        val pending = stage(store, other); store.savePending(pending, record(other, completed = false))
        memory.values[File(pending, "lease").readText()] = "invalid metadata"
        assertNull(store.pending(pending))
        assertArrayEquals(payload, File(pending, "media.mp4").readBytes())
    }

    @Test fun replacementAndSizeMismatchPreserveExistingCompletedAudio() {
        val memory = Memory(); val store = AudibleOfflinePackageStore(temporary.newFolder(), memory)
        val original = record(); store.commit(stage(store), original)
        val replacement = stage(store)
        assertThrows(IllegalStateException::class.java) { store.commit(replacement, original) }
        assertRecord(original, store.read(id)); assertArrayEquals(payload, store.media(id).readBytes())
        assertTrue(replacement.exists())
        val mismatched = stage(store, other)
        assertThrows(IllegalStateException::class.java) { store.commit(mismatched, record(other).copy(bytes = payload.size + 1L)) }
        assertFalse(store.folder(other).exists()); assertTrue(mismatched.exists())
    }

    @Test fun changedMediaLengthCannotBecomeReadyButIsPreservedForRecovery() {
        val memory = Memory(); val store = AudibleOfflinePackageStore(temporary.newFolder(), memory)
        store.commit(stage(store), record())
        store.media(id).appendBytes(byteArrayOf(23))
        assertNull(store.read(id))
        assertArrayEquals(payload + byteArrayOf(23), store.media(id).readBytes())
    }

    @Test fun foreignAndOtherJobStagesCannotBeMutated() {
        val memory = Memory(); val store = AudibleOfflinePackageStore(temporary.newFolder("packages"), memory)
        val outside = temporary.newFolder("outside"); val sentinel = File(outside, "keep").apply { writeText("untouched") }
        assertInvalidStage { store.discard(outside) }
        assertInvalidStage { store.savePending(outside, record(completed = false)) }
        assertInvalidStage { store.commit(outside, record()) }
        val wrongJob = stage(store, other)
        assertInvalidStage { store.commit(wrongJob, record()) }
        assertTrue(wrongJob.exists()); assertEquals("untouched", sentinel.readText())
        assertTrue(memory.values.isEmpty())
    }

    @Test fun symlinkStageCannotDeleteOrAdoptFilesOutsideThePrivateDirectory() {
        val memory = Memory(); val root = temporary.newFolder("packages")
        val store = AudibleOfflinePackageStore(root, memory)
        val outside = temporary.newFolder("outside"); val sentinel = File(outside, "keep").apply { writeText("untouched") }
        val link = File(root, "$id.pending-$other")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        assertInvalidStage { store.discard(link) }
        assertInvalidStage { store.savePending(link, record(completed = false)) }
        assertEquals("untouched", sentinel.readText())
    }
}
