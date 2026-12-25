package app.mybooks.data

import app.mybooks.sources.CatalogBook
import org.junit.Assert.*
import org.junit.Test

class SeriesReadSelectionTest {
    private fun catalog(n: Int, source: String = "catalog", title: String = "Book $n", author: String = "Author", series: String = "Saga") =
        CatalogBook(source, "$source-$n", title, author, series = "$series #$n")

    @Test fun orderedDeduplicatedAndScopedToAuthorAndSeries() {
        val seed = catalog(1)
        val books = seriesReadBooks(seed, listOf(catalog(3), catalog(1), catalog(2), catalog(2, "another"),
            catalog(2, author = "Other author"), catalog(2, series = "Different saga")))
        assertEquals(listOf("Book 1", "Book 2", "Book 3"), books.map { it.title })
    }

    @Test fun selectedOnlyPlanPreservesExistingPlaybackAndRecording() {
        val stored = Book(id = "owned", title = "Book 1", author = "Author", series = "Saga #1",
            tracks = listOf(AudioTrack("file://book", "Chapter")), positionMs = 8765,
            durationMs = 10000, narrator = "Actual narrator", acquisitionId = "download")
        val unchecked = Book(id = "latest", title = "Book 3", author = "Author", series = "Saga #3")
        val plan = planSeriesRead(listOf(stored, unchecked), catalog(1), listOf(catalog(1), catalog(2)))
        assertEquals(setOf("owned"), plan.finishedIds)
        assertEquals(listOf("Book 2"), plan.additions.map { it.title })
        val added = plan.additions.single()
        assertTrue(added.finished)
        assertTrue(added.tracks.isEmpty())
        assertEquals(0L, added.durationMs)
        assertNull(added.narrator)
        assertEquals(8765L, stored.positionMs)
        assertFalse(unchecked.finished)
    }

    @Test fun sameTitleInOtherSeriesOrAuthorCannotBeFinished() {
        val others = listOf(Book(id = "series", title = "Book 1", author = "Author", series = "Other #1"),
            Book(id = "author", title = "Book 1", author = "Other", series = "Saga #1"))
        val plan = planSeriesRead(others, catalog(1), listOf(catalog(1), catalog(1, "duplicate")))
        assertTrue(plan.finishedIds.isEmpty())
        assertEquals(1, plan.additions.size)
    }

    @Test fun singleBookReadAddressesEverySavedEditionWithoutReplacingAudio() {
        val first = Book(id = "audio", title = "Book 1", author = "Author", series = "Saga #1",
            tracks = listOf(AudioTrack("file://book", "Chapter")), positionMs = 12345, narrator = "Recorded voice")
        val duplicate = first.copy(id = "import", title = "Book 1 (Unabridged)", finished = true)
        val other = first.copy(id = "other", author = "Other author")
        val plan = planBookRead(listOf(first, duplicate, other), catalog(1, "other-source"))
        assertEquals(setOf("audio", "import"), plan.finishedIds)
        assertTrue(plan.additions.isEmpty())
        assertEquals(12345L, first.positionMs)
        assertEquals("file://book", first.tracks.single().uri)
        assertEquals("Recorded voice", first.narrator)
    }

    @Test fun standaloneBookCanBeMarkedReadWithoutSeriesMetadata() {
        val candidate = catalog(1).copy(series = null)
        val plan = planBookRead(emptyList(), candidate)
        assertTrue(plan.finishedIds.isEmpty())
        assertTrue(plan.additions.single().finished)
        assertNull(plan.additions.single().series)
        assertTrue(plan.additions.single().tracks.isEmpty())
    }

    @Test fun noSelectionMakesNoChangesAndDifferentPositionsRemainDistinct() {
        assertEquals(SeriesReadPlan(emptySet(), emptyList()), planSeriesRead(emptyList(), catalog(1), emptyList()))
        assertEquals(2, seriesReadBooks(catalog(1), listOf(catalog(1, title = "Repeated"), catalog(2, title = "Repeated"))).size)
    }
    @Test fun undoAfterPlaybackNeverReplacesProgressOrDeletesPlayedAddedBooks() {
        val before = Book(id = "existing", title = "Book 1", author = "Author", positionMs = 100)
        val added = Book(id = "added", title = "Book 2", author = "Author", finished = true)
        val undo = SeriesReadUndo(listOf(before), listOf(added))
        val played = before.copy(finished = true, positionMs = 900, lastPlayedAt = 123)
        assertEquals(mapOf("added" to false), seriesReadUndoFlags(undo, listOf(played, added)))
        val flags = seriesReadUndoFlags(undo, listOf(before.copy(finished = true), added.copy(positionMs = 1000)))
        assertEquals(mapOf("existing" to false), flags)
        assertTrue(seriesReadUndoRemovals(undo, listOf(played, added.copy(positionMs = 1000))).isEmpty())
        assertEquals(900L, played.positionMs)
    }

    @Test fun undoRemovesPristineAddedRow() {
        val added = Book(id = "added", title = "Book", finished = true)
        assertEquals(setOf("added"), seriesReadUndoRemovals(SeriesReadUndo(emptyList(), listOf(added)), listOf(added)))
    }

    @Test fun undoNeverRemovesAddedRowWithLaterPlaybackAudioOrFinishDecision() {
        val added = Book(id = "added", title = "Book", finished = true)
        val undo = SeriesReadUndo(emptyList(), listOf(added))
        val changed = listOf(added.copy(positionMs = 1000), added.copy(trackIndex = 1),
            added.copy(lastPlayedAt = 123), added.copy(tracks = listOf(AudioTrack("file://book", "Chapter"))),
            added.copy(finished = false))
        changed.forEach { assertTrue(seriesReadUndoRemovals(undo, listOf(it)).isEmpty()) }
    }

    @Test fun undoNeverRemovesBeforeRowEvenIfAlsoListedAsAdded() {
        val before = Book(id = "existing", title = "Book")
        val added = before.copy(finished = true)
        assertTrue(seriesReadUndoRemovals(SeriesReadUndo(listOf(before), listOf(added)), listOf(added)).isEmpty())
    }

    @Test fun undoIgnoresMissingAddedRow() {
        val added = Book(id = "added", title = "Book", finished = true)
        assertTrue(seriesReadUndoRemovals(SeriesReadUndo(emptyList(), listOf(added)), emptyList()).isEmpty())
    }

    @Test fun undoUnreadRestoresOnlyFlagsAndSkipsLaterPlayback() {
        val before = Book(id = "listened", title = "Listened", finished = true, positionMs = 77)
        val undo = SeriesReadUndo(listOf(before), emptyList(), finishedAfter = false)
        assertEquals(mapOf("listened" to true), seriesReadUndoFlags(undo, listOf(before.copy(finished = false))))
        assertTrue(seriesReadUndoFlags(undo, listOf(before.copy(finished = false, positionMs = 88))).isEmpty())
    }

    @Test fun readOnlyStatusHasSeparateAdditionProvenanceAndExplicitSaveProtectsUndo() {
        val added = planBookRead(emptyList(), catalog(1)).additions.single()
        assertTrue(added.isReadStatusOnly)
        assertEquals(READ_STATUS_ADDED_AT, added.addedAt)
        val promoted = added.asLibraryAddition(1234)
        assertFalse(promoted.isReadStatusOnly)
        assertTrue(promoted.finished)
        assertEquals(1234L, promoted.addedAt)
        assertEquals(promoted, promoted.asLibraryAddition(9999))
        assertTrue(seriesReadUndoRemovals(SeriesReadUndo(emptyList(), listOf(added)), listOf(promoted)).isEmpty())
        assertFalse(Book(title = "Legacy", addedAt = 0).isReadStatusOnly)
        assertTrue(planSeriesRead(emptyList(), catalog(1), listOf(catalog(1), catalog(2))).additions.all { it.isReadStatusOnly })
    }

    @Test fun seriesReadBooksDeduplicatesAudibleAndAbbAliasVolumesWithConciseTitle() {
        val series = "This Used to Be About Dungeons"
        val author = "Alexander Wales"
        val audible1 = CatalogBook("audible", "aud-1", "This Used to Be About Dungeons: Volume 1: This Used to Be About Dungeons, Book 1",
            author, coverUrl = "https://cdn.example/vol1.jpg", series = "$series #1")
        val abb1 = CatalogBook("abb", "abb-1", "This Used to Be about Dungeons: Volume 1",
            author, coverUrl = null, series = "$series #1")
        val audible2 = CatalogBook("audible", "aud-2", "This Used to Be About Dungeons: Volume 2: This Used to Be About Dungeons, Book 2",
            author, coverUrl = "https://cdn.example/vol2.jpg", series = "$series #2")
        val abb2 = CatalogBook("abb", "abb-2", "This Used to Be about Dungeons: Volume 2",
            author, coverUrl = null, series = "$series #2")

        val books = seriesReadBooks(audible1, listOf(audible2, abb1, audible1, abb2))
        assertEquals(listOf("This Used to Be about Dungeons: Volume 1", "This Used to Be about Dungeons: Volume 2"), books.map { it.title })
        assertEquals(listOf("https://cdn.example/vol1.jpg", "https://cdn.example/vol2.jpg"), books.map { it.coverUrl })
    }

    @Test fun planSeriesReadMarksExistingAliasEditionFinishedWithoutAddingDuplicate() {
        val series = "This Used to Be About Dungeons"
        val author = "Alexander Wales"
        val audible1 = CatalogBook("audible", "aud-1", "This Used to Be About Dungeons: Volume 1: This Used to Be About Dungeons, Book 1",
            author, coverUrl = "https://cdn.example/vol1.jpg", series = "$series #1")
        val abb1 = CatalogBook("abb", "abb-1", "This Used to Be about Dungeons: Volume 1",
            author, series = "$series #1")
        val audible2 = CatalogBook("audible", "aud-2", "This Used to Be About Dungeons: Volume 2: This Used to Be About Dungeons, Book 2",
            author, coverUrl = "https://cdn.example/vol2.jpg", series = "$series #2")
        val abb2 = CatalogBook("abb", "abb-2", "This Used to Be about Dungeons: Volume 2",
            author, series = "$series #2")
        val ownedAbb = Book(id = "owned-abb", title = abb1.title, author = author, series = "$series #1",
            sourceId = "abb", sourceBookId = "abb-1", tracks = listOf(AudioTrack("file://vol1", "Ch 1")),
            positionMs = 4321, narrator = "Actual voice")

        val plan = planSeriesRead(listOf(ownedAbb), audible1, listOf(audible1, audible2, abb2))
        assertEquals(setOf("owned-abb"), plan.finishedIds)
        assertEquals(listOf("This Used to Be about Dungeons: Volume 2"), plan.additions.map { it.title })
        assertTrue(plan.additions.single().isReadStatusOnly)
        assertEquals(4321L, ownedAbb.positionMs)
        assertEquals("Actual voice", ownedAbb.narrator)

        val ownedAudible = Book(id = "owned-audible", title = audible1.title, author = author, series = "$series #1",
            sourceId = "audible", sourceBookId = "aud-1", positionMs = 999)
        val reversePlan = planSeriesRead(listOf(ownedAudible), abb1, listOf(abb1))
        assertEquals(setOf("owned-audible"), reversePlan.finishedIds)
        assertTrue(reversePlan.additions.isEmpty())
    }

    @Test fun competingNamedWorksAtSamePositionNeverMerge() {
        val crimson = catalog(1, source = "audible", title = "The Crimson Blade")
        val emerald = catalog(1, source = "abb", title = "The Emerald Shield")

        assertEquals(listOf("The Crimson Blade", "The Emerald Shield"),
            seriesReadBooks(crimson, listOf(emerald, crimson)).map { it.title })

        val existing = Book(id = "owned-crimson", title = "The Crimson Blade", author = "Author", series = "Saga #1")
        val plan = planSeriesRead(listOf(existing), emerald, listOf(emerald))
        assertTrue(plan.finishedIds.isEmpty())
        assertEquals(listOf("The Emerald Shield"), plan.additions.map { it.title })
    }

}
