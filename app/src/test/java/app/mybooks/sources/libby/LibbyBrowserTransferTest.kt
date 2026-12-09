package app.mybooks.sources.libby

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.After

class LibbyBrowserTransferTest {
    @After fun clearTransientState() { LibbyBrowserTransfer.purge() }
    private val loan = LibbyLoan("42", "card", "Fixture voyage", "Author", null, libraryKey = "deichman")
    private fun snapshot() = JSONObject("""{"page":"https://fixture.listen.libbyapp.com/player","titleId":"42","loanKey":"card-42","title":"Fixture voyage","book":{"spine":[{"path":"one.mp3?sig=one","-odread-original-path":"one.mp3","audio-duration":10,"-odread-spine-position":0,"-odread-file-bytes":100},{"path":"two.mp3?sig=two","-odread-original-path":"two.mp3","audio-duration":20,"-odread-spine-position":1,"-odread-file-bytes":200}],"nav":{"toc":[{"title":"One","path":"one.mp3#0"},{"title":"Two","path":"two.mp3#1"}]}}}""")
    @Test fun exactAuthorizedLoanKeepsOrderedPartsAndChapters() {
        val (_, plan) = LibbyBrowserTransfer.parse(snapshot(), loan, "https://fixture.listen.libbyapp.com/player".toHttpUrl())
        assertEquals(listOf("/one.mp3", "/two.mp3"), plan.parts.map { it.url.encodedPath })
        assertEquals(listOf(0L, 11_000L), plan.chapters.map { it.startMs })
        assertEquals(listOf(100L, 200L), plan.parts.map { it.bytes })
    }
    @Test fun refusesTitleOnlyMatchAndOtherCardOrTitleIdentity() {
        listOf(snapshot().put("loanKey", "other-card-42"), snapshot().put("titleId", "43"), snapshot().put("titleId", ""), snapshot().put("title", "Another title")).forEach {
            assertThrows(IllegalStateException::class.java) { LibbyBrowserTransfer.parse(it, loan, "https://fixture.listen.libbyapp.com/player".toHttpUrl()) }
        }
    }
    @Test fun refusesForeignPageAndAudioHostAndIncompleteSpine() {
        assertThrows(java.io.IOException::class.java) { LibbyBrowserTransfer.parse(snapshot().put("page", "https://untrusted.example/player"), loan, "https://fixture.listen.libbyapp.com/player".toHttpUrl()) }
        val foreign = snapshot().apply { getJSONObject("book").getJSONArray("spine").getJSONObject(0).put("path", "https://untrusted.example/audio.mp3") }
        assertThrows(java.io.IOException::class.java) { LibbyBrowserTransfer.parse(foreign, loan, "https://fixture.listen.libbyapp.com/player".toHttpUrl()) }
        val missing = snapshot().apply { getJSONObject("book").getJSONArray("spine").getJSONObject(1).put("-odread-spine-position", 2) }
        assertThrows(IllegalStateException::class.java) { LibbyBrowserTransfer.parse(missing, loan, "https://fixture.listen.libbyapp.com/player".toHttpUrl()) }
    }
    @Test fun authenticEditionUuidWorksWithoutUnsupportedCodexFields() {
        val edition = "12345678-1234-4abc-8abc-1234567890ab"
        val actual = snapshot().apply { remove("titleId"); remove("loanKey"); put("reserveId", edition.uppercase()) }
        val (web, plan) = LibbyBrowserTransfer.parse(actual, loan.copy(reserveId = edition), "https://fixture.listen.libbyapp.com/player".toHttpUrl())
        assertEquals(2, plan.parts.size)
        assertTrue(LibbyBrowserTransfer.mediaHost("https://audioclips.cdn.overdrive.com/audio.mp3?sig=fixture".toHttpUrl(), web))
        assertFalse(LibbyBrowserTransfer.mediaHost("https://untrusted.example/audio.mp3".toHttpUrl(), web))
        assertFalse(LibbyBrowserTransfer.mediaHost("http://audioclips.cdn.overdrive.com/audio.mp3".toHttpUrl(), web))
        assertThrows(IllegalStateException::class.java) { LibbyBrowserTransfer.parse(actual, loan.copy(reserveId = "ffffffff-1234-4abc-8abc-1234567890ab"), web) }
        assertThrows(IllegalStateException::class.java) { LibbyBrowserTransfer.parse(actual, loan, web) }
    }

    @Test fun mediaHostAllowsCdnOverdriveSubdomainsAndRejectsUntrustedOrHttp() {
        val web = "https://fixture.listen.libbyapp.com/player".toHttpUrl()
        assertTrue(LibbyBrowserTransfer.mediaHost("https://fixture.listen.libbyapp.com/part.mp3".toHttpUrl(), web))
        assertTrue(LibbyBrowserTransfer.mediaHost("https://audioclips.cdn.overdrive.com/part.mp3?sig=1".toHttpUrl(), web))
        assertTrue(LibbyBrowserTransfer.mediaHost("https://audio-na.cdn.overdrive.com/part.mp3?sig=1".toHttpUrl(), web))
        assertTrue(LibbyBrowserTransfer.mediaHost("https://eu.audio.cdn.overdrive.com/part.mp3".toHttpUrl(), web))
        assertFalse(LibbyBrowserTransfer.mediaHost("http://audio-na.cdn.overdrive.com/part.mp3".toHttpUrl(), web))
        assertFalse(LibbyBrowserTransfer.mediaHost("https://audio-na.cdn.overdrive.com:8443/part.mp3".toHttpUrl(), web))
        assertFalse(LibbyBrowserTransfer.mediaHost("https://user@audio-na.cdn.overdrive.com/part.mp3".toHttpUrl(), web))
        assertFalse(LibbyBrowserTransfer.mediaHost("https://evilcdn.overdrive.com/part.mp3".toHttpUrl(), web))
        assertFalse(LibbyBrowserTransfer.mediaHost("https://cdn.overdrive.com.evil.example/part.mp3".toHttpUrl(), web))
        assertFalse(LibbyBrowserTransfer.mediaHost("https://untrusted.example/part.mp3".toHttpUrl(), web))
    }

    @Test fun shelfHostAdmitsOnlyOfficialLoanBanksOverHttps() {
        listOf("https://dewey-e8702da18217b3ebe7ceaaba3643417b.listen.libbyshelf.com/".toHttpUrl(),
            "https://fixture.listen.libbyapp.com/player".toHttpUrl(), "https://bank.listen.overdrive.com/".toHttpUrl()).forEach {
            assertTrue(LibbyBrowserTransfer.shelfHost(it)); assertTrue(LibbyBrowserTransfer.playerHost(it))
        }
        listOf("http://dewey-fixture.listen.libbyshelf.com/one.mp3", "https://dewey-fixture.listen.libbyshelf.com:8443/one.mp3",
            "https://user@dewey-fixture.listen.libbyshelf.com/one.mp3", "https://libbyshelf.com/one.mp3",
            "https://listen.libbyshelf.com.evil.example/one.mp3", "https://dewey-fixture.listen.overdrive.com.evil.example/").forEach {
            assertFalse(it, LibbyBrowserTransfer.shelfHost(it.toHttpUrl())); assertFalse(it, LibbyBrowserTransfer.playerHost(it.toHttpUrl()))
        }
    }
    @Test fun untrustedTopLevelCannotForgeOfficialPlayerSnapshot() {
        assertThrows(java.io.IOException::class.java) { LibbyBrowserTransfer.parse(snapshot(), loan, "https://identity.example/sign-in".toHttpUrl()) }
        assertThrows(java.io.IOException::class.java) { LibbyBrowserTransfer.parse(snapshot(), loan, "https://libbyapp.com/shelf".toHttpUrl()) }
        assertThrows(IllegalStateException::class.java) { LibbyBrowserTransfer.parse(snapshot(), loan, "https://different.listen.libbyapp.com/player".toHttpUrl()) }
    }

    @Test fun handoffIsOneShotAndBoundToExactLoan() {
        val (_, plan) = LibbyBrowserTransfer.parse(snapshot(), loan, "https://fixture.listen.libbyapp.com/player".toHttpUrl())
        val id = LibbyBrowserTransfer.begin(loan, "00000000-0000-0000-0000-000000000001")
        val request = requireNotNull(LibbyBrowserTransfer.request(id))
        LibbyBrowserTransfer.stage(request, "https://fixture.listen.libbyapp.com/player".toHttpUrl(), plan, mapOf(plan.parts.first().url.toString() to "media=fixture"))
        assertNull(LibbyBrowserTransfer.consume(loan.copy(cardId = "other")))
        val prepared = requireNotNull(LibbyBrowserTransfer.consume(loan))
        assertFalse(prepared.toString().contains("sig="))
        assertFalse(prepared.toString().contains("media=fixture"))
        assertNull(LibbyBrowserTransfer.consume(loan))
        LibbyBrowserTransfer.close(id)
    }
    @Test fun preparedAdmissionRequiresExactJobAndUnexpiredLoan() {
        val job = "00000000-0000-0000-0000-000000000001"
        val other = "00000000-0000-0000-0000-000000000002"
        stageFor(loan)
        assertTrue(LibbyBrowserTransfer.hasPreparedForJob(job, loan.cardId, loan.id))
        assertFalse(LibbyBrowserTransfer.hasPreparedForJob(other, loan.cardId, loan.id))
        assertNull(LibbyBrowserTransfer.consume(loan, other))
        assertNotNull(LibbyBrowserTransfer.consume(loan, job))
        assertFalse(LibbyBrowserTransfer.hasPreparedForJob(job, loan.cardId, loan.id))
        stageFor(loan.copy(dueAtEpochMs = 1L))
        assertFalse(LibbyBrowserTransfer.hasPreparedForJob(job, loan.cardId, loan.id))
        assertNull(LibbyBrowserTransfer.consume(loan.copy(dueAtEpochMs = 1L), job))
        stageFor(loan)
        LibbyBrowserTransfer.expire(Long.MAX_VALUE)
        assertFalse(LibbyBrowserTransfer.hasPreparedForJob(job, loan.cardId, loan.id))
    }

    private fun stageFor(loan: LibbyLoan): String {
        val id = LibbyBrowserTransfer.begin(loan, "00000000-0000-0000-0000-000000000001")
        val web = "https://fixture.listen.libbyapp.com/player".toHttpUrl()
        val (_, plan) = LibbyBrowserTransfer.parse(snapshot(), loan.copy(reserveId = null), web)
        LibbyBrowserTransfer.stage(requireNotNull(LibbyBrowserTransfer.request(id)), web, plan, mapOf(plan.parts.first().url.toString() to "fixture-cookie"))
        return id
    }
    @Test fun consumeRevalidatesEditionAndAccountScope() {
        val old = loan.copy(reserveId = "12345678-1234-4abc-8abc-1234567890ab")
        stageFor(old)
        assertNull(LibbyBrowserTransfer.consume(old.copy(reserveId = "ffffffff-1234-4abc-8abc-1234567890ab")))
        stageFor(old)
        LibbyBrowserTransfer.retainLoans(listOf(old.copy(cardId = "different-card")))
        assertNull(LibbyBrowserTransfer.consume(old))
    }
    @Test fun actualExpiryPurgeAndJobCancellationRemoveTransientHandoff() {
        var id = stageFor(loan)
        LibbyBrowserTransfer.expire(Long.MAX_VALUE)
        assertNull(LibbyBrowserTransfer.request(id)); assertNull(LibbyBrowserTransfer.consume(loan))
        id = stageFor(loan)
        LibbyBrowserTransfer.purge()
        assertNull(LibbyBrowserTransfer.request(id)); assertNull(LibbyBrowserTransfer.consume(loan))
        stageFor(loan)
        LibbyBrowserTransfer.cancelJob("00000000-0000-0000-0000-000000000001")
        assertNull(LibbyBrowserTransfer.consume(loan))
    }
    @Test fun cleanupDeletesOnlyOwnedFilesAndPreservesAssistedOriginals() {
        val root = java.nio.file.Files.createTempDirectory("libby-owned-test").toFile()
        val owned = java.io.File(root, "owned.mp3").apply { writeText("fixture") }
        val unrelated = java.io.File(root, "keep.txt").apply { writeText("keep") }
        val external = java.nio.file.Files.createTempFile("libby-assisted-test", ".mp3").toFile().apply { writeText("original") }
        try {
            val local = LibbyBrowserTransfer.VerifiedParts(loan, "job", LibbyAudio(listOf(owned, external), emptyList()), listOf(1000, 1000), 0, java.io.File(root, "."))
            LibbyBrowserTransfer.releaseVerifiedParts(local)
            assertFalse(owned.exists()); assertTrue(unrelated.exists()); assertTrue(external.exists())
            val assisted = LibbyBrowserTransfer.VerifiedParts(loan, "job", LibbyAudio(listOf(external), emptyList()), listOf(1000), 0)
            LibbyBrowserTransfer.releaseVerifiedParts(assisted)
            assertTrue(external.exists())
        } finally { root.deleteRecursively(); external.delete() }
    }
    @Test fun cleanupDoesNotFollowAnOwnedRootReplacedByAnOutsideSymlink() {
        val parent = java.nio.file.Files.createTempDirectory("libby-stage-parent").toFile().canonicalFile
        val root = java.io.File(parent, "stage").apply { mkdir() }
        val owned = java.io.File(root, "owned.mp3").apply { writeText("owned") }
        val external = java.nio.file.Files.createTempDirectory("libby-outside-stage").toFile().canonicalFile
        val original = java.io.File(external, "owned.mp3").apply { writeText("original") }
        val moved = java.io.File(parent, "moved-stage")
        try {
            val staged = LibbyBrowserTransfer.VerifiedParts(loan, "job", LibbyAudio(listOf(owned), emptyList()), listOf(1000), 0, root)
            check(root.renameTo(moved))
            java.nio.file.Files.createSymbolicLink(root.toPath(), external.toPath())
            LibbyBrowserTransfer.releaseVerifiedParts(staged)
            assertEquals("original", original.readText())
            assertTrue(java.io.File(moved, "owned.mp3").exists())
        } finally { root.delete(); parent.deleteRecursively(); external.deleteRecursively() }
    }
}
