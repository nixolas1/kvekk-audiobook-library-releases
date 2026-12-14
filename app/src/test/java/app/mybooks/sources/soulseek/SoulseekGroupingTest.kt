package app.mybooks.sources.soulseek

import app.mybooks.sources.CatalogBook
import app.mybooks.sources.sameDetailWork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoulseekGroupingTest {

    @Test
    fun filtersNonAudioAndSortsMultiFileFolderNaturally() {
        val response = SoulseekSearchResponse(
            username = "reader1",
            token = 1,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\cover.jpg", 40_000L),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\book.epub", 900_000L),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\Dune.cue", 2_000L),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\readme.txt", 500L),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\Chapter 10.mp3", 12_000_000L, bitrateKbps = 128, durationSeconds = 600),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\Chapter 2.mp3", 11_000_000L, bitrateKbps = 128, durationSeconds = 550),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\Chapter 1.mp3", 10_000_000L, bitrateKbps = 128, durationSeconds = 500),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 500_000L,
            queueLength = 0,
        )

        val offers = SoulseekGrouping.group("Dune", listOf(response))
        assertEquals(1, offers.size)
        val offer = offers.single()
        assertEquals(listOf("Chapter 1.mp3", "Chapter 2.mp3", "Chapter 10.mp3"), offer.files.map { it.fileName })
        assertEquals("Dune", offer.inferredTitle)
        assertEquals("Frank Herbert", offer.inferredAuthor)
        assertEquals("MP3", offer.format)
        assertEquals(128, offer.bitrateKbps)
        assertEquals(33_000_000L, offer.totalBytes)
        assertEquals(1_650_000L, offer.totalDurationMs)
        assertFalse(offer.abridged)

        val book = offer.toCatalogBook()
        assertEquals(SoulseekSource.ID, book.sourceId)
        assertEquals(offer.id, book.id)
        assertEquals("Dune", book.title)
        assertEquals("Frank Herbert", book.author)
        assertEquals("", book.description)
        assertNull(book.coverUrl)
        assertNull(book.narrator)
        assertNull(book.series)
        assertNull(book.releaseDate)
        assertEquals(1_650_000L, book.durationMs)
        assertEquals(33_000_000L, book.sizeBytes)
        assertEquals("MP3 · 128 kbps · 3 files · Ready now", book.availabilityLabel)
    }

    @Test
    fun durationIsZeroWhenAnyTrackLacksDuration() {
        val response = SoulseekSearchResponse(
            username = "reader2",
            token = 2,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Project Hail Mary\\01.mp3", 5_000_000L, bitrateKbps = 64, durationSeconds = 300),
                SoulseekSearchFile("@@share\\Audiobooks\\Project Hail Mary\\02.mp3", 5_000_000L, bitrateKbps = 64, durationSeconds = null),
            ),
            slotAvailable = false,
            uploadSpeedBytesPerSec = 200_000L,
            queueLength = 4,
        )

        val offer = SoulseekGrouping.group("Project Hail Mary", listOf(response)).single()
        assertEquals(0L, offer.totalDurationMs)
        assertEquals("", offer.inferredAuthor)
        assertEquals("Project Hail Mary", offer.inferredTitle)
        assertEquals("MP3 · 64 kbps · 2 files · 4 in queue", offer.toCatalogBook().availabilityLabel)
        assertEquals(
            "MP3 · 64 kbps · 2 files · Queued",
            offer.copy(queueLength = 0).toCatalogBook().availabilityLabel,
        )
    }

    @Test
    fun mergesMultiDiscSubfoldersNaturallyWhileKeepingSeriesBooksSeparate() {
        val multiDisc = SoulseekSearchResponse(
            username = "discpair",
            token = 10,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 10\\01.mp3", 10_000_000L, bitrateKbps = 64, durationSeconds = 600),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 2\\02.mp3", 10_000_000L, bitrateKbps = 64, durationSeconds = 600),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 2\\01.mp3", 10_000_000L, bitrateKbps = 64, durationSeconds = 600),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 1\\10.mp3", 10_000_000L, bitrateKbps = 64, durationSeconds = 600),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 1\\02.mp3", 10_000_000L, bitrateKbps = 64, durationSeconds = 600),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 1\\01.mp3", 10_000_000L, bitrateKbps = 64, durationSeconds = 600),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 800_000L,
            queueLength = 0,
        )
        val mergedOffers = SoulseekGrouping.group("Frank Herbert Dune", listOf(multiDisc))
        assertEquals(1, mergedOffers.size)
        val merged = mergedOffers.single()
        assertEquals("@@share/Audiobooks/Frank Herbert/Dune", merged.folderPath)
        assertEquals("Dune", merged.inferredTitle)
        assertEquals("Frank Herbert", merged.inferredAuthor)
        assertEquals(
            listOf(
                "@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 1\\01.mp3",
                "@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 1\\02.mp3",
                "@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 1\\10.mp3",
                "@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 2\\01.mp3",
                "@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 2\\02.mp3",
                "@@share\\Audiobooks\\Frank Herbert\\Dune\\CD 10\\01.mp3",
            ),
            merged.files.map { it.remotePath },
        )

        val separateSeriesBooks = SoulseekSearchResponse(
            username = "seriespeer",
            token = 11,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\Book 1\\Dune.m4b", 500_000_000L, bitrateKbps = 64),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\Book 2\\Dune Messiah.m4b", 350_000_000L, bitrateKbps = 64),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 500_000L,
            queueLength = 0,
        )
        val seriesOffers = SoulseekGrouping.group("Frank Herbert Dune", listOf(separateSeriesBooks))
        assertEquals(2, seriesOffers.size)
        assertEquals(
            setOf(
                "@@share/Audiobooks/Frank Herbert/Dune/Book 1",
                "@@share/Audiobooks/Frank Herbert/Dune/Book 2",
            ),
            seriesOffers.map { it.folderPath }.toSet(),
        )
    }

    @Test
    fun filtersSoundtracksTinySingleTrackSongsAndLowRelevanceJunkWhileKeepingRealAudiobooks() {
        val soundtrack = SoulseekSearchResponse(
            username = "ostpeer",
            token = 20,
            files = listOf(
                SoulseekSearchFile("@@share\\Music\\Hans Zimmer\\Dune OST\\01 - Dream of Arrakis.mp3", 12_000_000L, bitrateKbps = 320, durationSeconds = 210),
                SoulseekSearchFile("@@share\\Music\\Hans Zimmer\\Dune OST\\02 - Paul's Dream.mp3", 14_000_000L, bitrateKbps = 320, durationSeconds = 240),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 2_000_000L,
            queueLength = 0,
        )
        val tinySong = SoulseekSearchResponse(
            username = "songpeer",
            token = 20,
            files = listOf(
                SoulseekSearchFile("@@share\\Downloads\\Frank Herbert Dune\\dune_song.mp3", 3_000_000L, bitrateKbps = 128, durationSeconds = 210),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 2_000_000L,
            queueLength = 0,
        )
        val tinyUnknownDuration = SoulseekSearchResponse(
            username = "tinypeer",
            token = 20,
            files = listOf(
                SoulseekSearchFile("@@share\\Downloads\\Frank Herbert Dune\\clip.mp3", 1_200_000L, bitrateKbps = 64, durationSeconds = null),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 2_000_000L,
            queueLength = 0,
        )
        val lowRelevance = SoulseekSearchResponse(
            username = "unrelated",
            token = 20,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Miller\\Sin City\\book.m4b", 300_000_000L, bitrateKbps = 64),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 2_000_000L,
            queueLength = 0,
        )
        val realM4b = SoulseekSearchResponse(
            username = "goodm4b",
            token = 20,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\Dune.m4b", 600_000_000L, bitrateKbps = 64, durationSeconds = 75_000),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 1_500_000L,
            queueLength = 0,
        )
        val realMultiFile = SoulseekSearchResponse(
            username = "goodmp3",
            token = 20,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\01.mp3", 40_000_000L, bitrateKbps = 96, durationSeconds = 3_600),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\02.mp3", 40_000_000L, bitrateKbps = 96, durationSeconds = 3_600),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 900_000L,
            queueLength = 0,
        )

        val offers = SoulseekGrouping.group(
            "Frank Herbert Dune",
            listOf(soundtrack, tinySong, tinyUnknownDuration, lowRelevance, realM4b, realMultiFile),
        )
        assertEquals(listOf("goodm4b", "goodmp3"), offers.map { it.username })
    }

    @Test
    fun stripsSampleAndPreviewFilesFromMultiFileAudiobookFolder() {
        val response = SoulseekSearchResponse(
            username = "samplepeer",
            token = 21,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\sample.mp3", 1_000_000L, bitrateKbps = 64, durationSeconds = 60),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\dune_preview.mp3", 1_000_000L, bitrateKbps = 64, durationSeconds = 60),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\trailer_clip.mp3", 1_000_000L, bitrateKbps = 64, durationSeconds = 45),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\Chapter 01.mp3", 25_000_000L, bitrateKbps = 96, durationSeconds = 2_000),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\Chapter 02.mp3", 25_000_000L, bitrateKbps = 96, durationSeconds = 2_000),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 500_000L,
            queueLength = 0,
        )

        val offer = SoulseekGrouping.group("Dune", listOf(response)).single()
        assertEquals(listOf("Chapter 01.mp3", "Chapter 02.mp3"), offer.files.map { it.fileName })
        assertEquals(50_000_000L, offer.totalBytes)
    }

    @Test
    fun ranksHighQualityFreeSlotM4bAboveLowBitrateQueuedMp3AbridgedBloatedWavAndBundle() {
        val lowBitrateQueued = SoulseekSearchResponse(
            username = "slowmp3",
            token = 30,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\01.mp3", 80_000_000L, bitrateKbps = 24, durationSeconds = 36_000),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\02.mp3", 80_000_000L, bitrateKbps = 24, durationSeconds = 36_000),
            ),
            slotAvailable = false,
            uploadSpeedBytesPerSec = 50_000L,
            queueLength = 20,
        )
        val abridgedM4b = SoulseekSearchResponse(
            username = "abridgedpeer",
            token = 30,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune (Abridged)\\Dune.m4b", 180_000_000L, bitrateKbps = 64, durationSeconds = 22_000),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 1_500_000L,
            queueLength = 0,
        )
        val bloatedWav = SoulseekSearchResponse(
            username = "wavpeer",
            token = 30,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\01.wav", 2_000_000_000L, durationSeconds = 36_000),
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\02.wav", 2_000_000_000L, durationSeconds = 36_000),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 1_500_000L,
            queueLength = 0,
        )
        val bundle = SoulseekSearchResponse(
            username = "bundlepeer",
            token = 30,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune Complete Series Books 1-6\\Dune.m4b", 3_500_000_000L, bitrateKbps = 64, durationSeconds = 300_000),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 1_500_000L,
            queueLength = 0,
        )
        val strongM4b = SoulseekSearchResponse(
            username = "fastm4b",
            token = 30,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert - Dune (Unabridged) [M4B]\\Dune.m4b", 600_000_000L, bitrateKbps = 64, durationSeconds = 75_000),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 2_000_000L,
            queueLength = 0,
        )

        val offers = SoulseekGrouping.group(
            "Frank Herbert Dune",
            listOf(lowBitrateQueued, abridgedM4b, bloatedWav, bundle, strongM4b),
        )
        assertEquals(5, offers.size)
        assertEquals("fastm4b", offers[0].username)
        assertEquals("M4B · 64 kbps · Ready now", offers[0].toCatalogBook().availabilityLabel)
        assertFalse(offers[0].abridged)

        val abridgedOffer = offers.single { it.username == "abridgedpeer" }
        assertTrue(abridgedOffer.abridged)
        assertEquals("M4B · 64 kbps · Abridged · Ready now", abridgedOffer.toCatalogBook().availabilityLabel)
        assertTrue(offers.indexOfFirst { it.username == "fastm4b" } < offers.indexOfFirst { it.username == "abridgedpeer" })
        assertTrue(offers.indexOfFirst { it.username == "fastm4b" } < offers.indexOfFirst { it.username == "wavpeer" })
        assertTrue(offers.indexOfFirst { it.username == "fastm4b" } < offers.indexOfFirst { it.username == "bundlepeer" })
        assertTrue(offers.indexOfFirst { it.username == "fastm4b" } < offers.indexOfFirst { it.username == "slowmp3" })
    }

    @Test
    fun flipsLastFirstAuthorAndMatchesCanonicalSameDetailWork() {
        val response = SoulseekSearchResponse(
            username = "orgpeer",
            token = 40,
            files = listOf(
                SoulseekSearchFile("@@share\\Audiobooks\\Herbert, Frank\\Dune (Narrated by Scott Brick)\\Dune.m4b", 550_000_000L, bitrateKbps = 64),
            ),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 1_000_000L,
            queueLength = 0,
        )
        val offer = SoulseekGrouping.group("Dune Frank Herbert", listOf(response)).single()
        assertEquals("Dune", offer.inferredTitle)
        assertEquals("Frank Herbert", offer.inferredAuthor)
        val catalogBook = offer.toCatalogBook()
        assertNull(catalogBook.narrator)

        val canonicalSeed = CatalogBook(
            sourceId = "audible",
            id = "B002V1OF70",
            title = "Dune",
            author = "Frank Herbert",
        )
        assertTrue(sameDetailWork(canonicalSeed, catalogBook))

        val leGuin = SoulseekGrouping.inferTitleAndAuthor(
            "@@share/Audiobooks/Le Guin, Ursula K./The Left Hand of Darkness [Read by George Guidall]",
            listOf(SoulseekRemoteFile("p", "book.m4b", 100L)),
        )
        assertEquals("The Left Hand of Darkness" to "Ursula K. Le Guin", leGuin)
    }

    @Test
    fun parsesTitleByAuthorAndQueryGuidedTitleDashAuthor() {
        val byAuthor = SoulseekGrouping.inferTitleAndAuthor(
            "@@share/Audiobooks/Dune by Frank Herbert (Unabridged)",
            listOf(SoulseekRemoteFile("p", "Dune.m4b", 100L)),
        )
        assertEquals("Dune" to "Frank Herbert", byAuthor)

        val titleDashAuthor = SoulseekGrouping.inferTitleAndAuthor(
            "@@share/Audiobooks/Project Hail Mary - Andy Weir [M4B]",
            listOf(SoulseekRemoteFile("p", "book.m4b", 100L)),
            query = "Project Hail Mary Andy Weir",
        )
        assertEquals("Project Hail Mary" to "Andy Weir", titleDashAuthor)

        val defaultAuthorDashTitle = SoulseekGrouping.inferTitleAndAuthor(
            "@@share/Audiobooks/Andy Weir - Project Hail Mary (2021) [M4B]",
            listOf(SoulseekRemoteFile("p", "book.m4b", 100L)),
            query = "Project Hail Mary Andy Weir",
        )
        assertEquals("Project Hail Mary" to "Andy Weir", defaultAuthorDashTitle)
    }

    @Test
    fun infersTitleAndAuthorWithoutInventingMissingAuthors() {
        val dash = SoulseekGrouping.inferTitleAndAuthor(
            "@@share/Audiobooks/Andy Weir - Project Hail Mary (2021) [M4B]",
            listOf(SoulseekRemoteFile("@@share\\Audiobooks\\Andy Weir - Project Hail Mary (2021) [M4B]\\book.m4b", "book.m4b", 100L)),
        )
        assertEquals("Project Hail Mary" to "Andy Weir", dash)

        val nestedSeries = SoulseekGrouping.inferTitleAndAuthor(
            "@@share/Audiobooks/Brandon Sanderson/Mistborn/01 - The Final Empire [64kbps]",
            listOf(SoulseekRemoteFile("p", "01.mp3", 100L)),
        )
        assertEquals("The Final Empire" to "Brandon Sanderson", nestedSeries)

        val genericOnlySingleFile = SoulseekGrouping.inferTitleAndAuthor(
            "@@share/Audiobooks",
            listOf(SoulseekRemoteFile("@@share\\Audiobooks\\Dune (Unabridged).m4b", "Dune (Unabridged).m4b", 100L)),
        )
        assertEquals("Dune" to "", genericOnlySingleFile)

        val numericTitle = SoulseekGrouping.inferTitleAndAuthor(
            "@@share/Shared/1984",
            listOf(SoulseekRemoteFile("p", "01.mp3", 100L)),
        )
        assertEquals("1984" to "", numericTitle)
    }

    @Test
    fun sanitizesSearchQueriesAndBuildsBoundedFallbackQueries() {
        assertEquals("Enders Game Special", SoulseekGrouping.sanitizeSearchQuery("Ender's Game: Special"))
        assertEquals(
            "Enders Game Authors Definitive Edition",
            SoulseekGrouping.sanitizeSearchQuery("Ender’s Game: Author’s Definitive Edition"),
        )
        assertEquals("Dune Frank Herbert", SoulseekGrouping.sanitizeSearchQuery("Dune / [Frank Herbert]"))

        assertEquals(
            "Way of Kings Sanderson",
            SoulseekGrouping.fallbackSearchQuery("The Way of Kings Brandon Sanderson"),
        )
        assertEquals("Dune Herbert", SoulseekGrouping.fallbackSearchQuery("Dune Frank Herbert"))
        assertNull(SoulseekGrouping.fallbackSearchQuery("The Lord of the Rings"))
        assertNull(SoulseekGrouping.fallbackSearchQuery("Dune"))
    }

    @Test
    fun bundleRangesKeepOrdinaryNamesAndStayBoundedOnWhitespaceRuns() {
        fun peer(name: String, folder: String) = SoulseekSearchResponse(
            username = name,
            token = 60,
            files = listOf(SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\$folder\\Dune.m4b", 600_000_000L, bitrateKbps = 64)),
            slotAvailable = true,
            uploadSpeedBytesPerSec = 1_000_000L,
            queueLength = 0,
        )
        // 254 characters: the keyword and digit are followed by whitespace runs that never reach a second digit.
        val crafted = "Dune Books 1" + " ".repeat(120) + "to" + " ".repeat(120)
        val offers = SoulseekGrouping.group(
            "Frank Herbert Dune",
            listOf(
                peer("dashbundle", "Dune Books 1-6"),
                peer("tobundle", "Dune Books 1 to 6"),
                peer("seriesrange", "Dune 01-03"),
                peer("crafted", crafted),
                peer("plain", "Dune"),
            ),
        )
        assertEquals(5, offers.size)
        assertEquals(setOf("crafted", "plain"), offers.take(2).map { it.username }.toSet())
        assertEquals(setOf("dashbundle", "tobundle", "seriesrange"), offers.drop(2).map { it.username }.toSet())
    }

    @Test(timeout = 30_000)
    fun groupsAMaximumBudgetOfWhitespaceCraftedFoldersInBoundedTime() {
        val responses = (1..SoulseekLimits.MAX_RESPONSES).map { peerIndex ->
            SoulseekSearchResponse(
                username = "peer$peerIndex",
                token = 70,
                files = (1..56).map { folderIndex ->
                    val folder = "Dune $folderIndex Books " + "1".repeat(50) + " ".repeat(90) + "to" + " ".repeat(90)
                    SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\$folder\\Dune.m4b", 600_000_000L, bitrateKbps = 64)
                },
                slotAvailable = true,
                uploadSpeedBytesPerSec = 1_000_000L,
                queueLength = 0,
            )
        }
        val offers = SoulseekGrouping.group("Frank Herbert Dune", responses)
        assertEquals(SoulseekGrouping.MAX_OFFERS, offers.size)
        assertEquals(SoulseekGrouping.MAX_OFFERS, offers.map { it.id }.toSet().size)
    }

    @Test
    fun capsGroupedOffersAtMaxOffers() {
        val responses = (1..35).map { idx ->
            SoulseekSearchResponse(
                username = "peer$idx",
                token = 50,
                files = listOf(
                    SoulseekSearchFile("@@share\\Audiobooks\\Frank Herbert\\Dune\\Dune.m4b", 500_000_000L, bitrateKbps = 64),
                ),
                slotAvailable = true,
                uploadSpeedBytesPerSec = idx * 100_000L,
                queueLength = 0,
            )
        }
        val offers = SoulseekGrouping.group("Dune", responses)
        assertEquals(SoulseekGrouping.MAX_OFFERS, offers.size)
    }

    @Test
    fun stableOfferIdIs24LowercaseHexAndDeterministic() {
        val id1 = SoulseekGrouping.stableOfferId("alice", "@@share/Audiobooks/Dune")
        val id2 = SoulseekGrouping.stableOfferId("alice", "@@share/Audiobooks/Dune")
        assertEquals(id1, id2)
        assertEquals(24, id1.length)
        assertTrue(id1.all { it in '0'..'9' || it in 'a'..'f' })
    }
}
