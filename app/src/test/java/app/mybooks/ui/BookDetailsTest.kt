package app.mybooks.ui

import app.mybooks.data.Book
import app.mybooks.sources.*
import org.junit.Assert.*
import org.junit.Test

class BookDetailsTest {
    private fun title(id: String = "one", source: String = "audible", name: String = "First Light", position: String? = "Saga #1", author: String = "Jane Writer") =
        CatalogBook(source, id, name, author, series = position)

    @Test fun customSourceGroupsKeepAcquisitionOrderAndMetadataSeparate() {
        val sources = listOf("audible", "goodreads", "librofm", "kobo").map { SourceInfo(it, it, "", true) }
        val (audio, metadata) = detailSourceGroups(sources, listOf("kobo", "librofm"))
        assertEquals(listOf("kobo", "librofm", "audible"), audio.map { it.id })
        assertEquals(listOf("goodreads"), metadata.map { it.id })
    }

    @Test fun sourceGroupsKeepMetadataSeparateAndAudioOrderStable() {
        val ids = listOf("goodreads", "other-first", "libby.branch", "librarything", "audiobookbay", "no.deichman.libby",
            "org.openlibrary.metadata", "other-second", AudiobookDbSource.ID)
        val sources = ids.map { SourceInfo(it, it, "", true) }
        val (audio, metadata) = detailSourceGroups(sources)
        assertEquals(listOf("audiobookbay", "libby.branch", "no.deichman.libby", "other-first", "other-second"), audio.map { it.id })
        assertEquals(ids.filter(::isMetadataOnly), metadata.map { it.id })
        assertTrue(audio.none { isMetadataOnly(it.id) })
        assertEquals(sources.toSet(), (audio + metadata).toSet())
        assertEquals(emptyList<SourceInfo>() to emptyList<SourceInfo>(), detailSourceGroups(emptyList()))
        assertTrue(detailSourceGroups(metadata).first.isEmpty())
        assertTrue(detailSourceGroups(audio).second.isEmpty())
    }

    @Test fun onlyMatchingWorksBecomeAlternativeRecordings() {
        val seed = title()
        val alternate = title(source = "other").copy(narrator = "Another Reader", durationMs = 500)
        val wrongVolume = title(source = "wrong", position = "Saga #2")
        val wrongAuthor = title(source = "different", author = "Other Writer")
        val sequel = title(id = "two", name = "Second Light", position = "Saga #2")
        val bundle = title(id = "set", name = "First Light Omnibus")
        assertEquals(listOf(alternate), matchingDetailOffers(seed, listOf(alternate, wrongVolume, wrongAuthor, sequel, bundle)))
        assertEquals("Another Reader", matchingDetailOffers(seed, listOf(alternate)).single().narrator)
        assertEquals(500L, matchingDetailOffers(seed, listOf(alternate)).single().durationMs)
    }

    @Test fun abbPrimaryAuthorCreditIsShownAutomaticallyWithoutChangingRecordingFacts() {
        val seed = title(name = "The Maelstrom", author = "Always RollsAOne, Erick Thiemke", position = "World Sphere #3")
        val abb = title(source = "abb", name = "The Maelstrom", author = "AlwaysRollsAOne", position = null)
            .copy(durationMs = 1234, narrator = "ABB Reader", sizeBytes = 456)
        val unrelated = abb.copy(id = "other", author = "Henry H Neff")
        val sequel = abb.copy(id = "sequel", title = "The Maelstrom Returns")
        val wrongVolume = abb.copy(id = "volume", series = "World Sphere #4")
        assertEquals(listOf(abb), matchingDetailOffers(seed, listOf(abb, unrelated, sequel, wrongVolume)))
    }

    @Test fun godokAbbOffersAreIncludedAutomatically() {
        val seed = title(name = "Adventures in Godok", author = "Always RollsAOne, Erick Thiemke", position = "A Soldier’s Life #6")
        val offers = listOf(
            CatalogBook("audiobookbay", "named", "Adventures in Godok (A Soldier’s Life #6)", "Erik Thiemke"),
            CatalogBook("audiobookbay", "series", "A Soldier’s Life Book 6", "Always RollsAOne, Erick Thiemke"),
        )
        assertEquals(offers, matchingDetailOffers(seed, offers))
    }

    @Test fun williamOhShowsOnlyItsFirstBookOffer() {
        val seed = title(name = "The Legend of William Oh", author = "Macronomicon", position = null)
        val first = CatalogBook("audiobookbay", "one", "The Legend of William Oh Book 1", "Macronomicon")
        val second = first.copy(id = "two", title = "The City of Akul The Legend of William Oh, Book 2")
        val unrelated = first.copy(id = "other", title = "Ice Dance Hockey - Heartbreak Hockey Series, Book Two", author = "S. Legend")
        assertEquals(listOf(first), matchingDetailOffers(seed, listOf(first, second, unrelated)))
    }

    @Test fun sylAbbVolumeSuffixIsShownUsingSavedSeriesPosition() {
        val seed = title(name = "Syl: Diffusion", author = "Lunadea", position = "Syl #3")
        val abb = CatalogBook("audiobookbay", "three", "Syl: Diffusion, Book 3", "Lunadea")
        assertEquals(listOf(abb), matchingDetailOffers(seed, listOf(abb)))
    }

    @Test fun unknownAuthorDoesNotMergeAcrossProviders() {
        val seed = title(author = "Unknown author")
        assertTrue(matchingDetailOffers(seed, listOf(seed.copy(sourceId = "other"))).isEmpty())
        assertEquals(listOf(seed), matchingDetailOffers(seed, listOf(seed)))
    }

    @Test fun missingPositionCanMatchButConflictingPositionCannot() {
        val seed = title()
        val unnumbered = title(source = "other", position = null)
        assertEquals(listOf(unnumbered), matchingDetailOffers(seed, listOf(unnumbered)))
        assertTrue(matchingDetailOffers(seed, listOf(title(source = "other", position = "Saga #3"))).isEmpty())
    }

    @Test fun nextMeansAfterTheOpenedBookAndSkipsFinishedBooks() {
        val first = title()
        val second = title("two", name = "Second Light", position = "Saga #2")
        val third = title("three", name = "Third Light", position = "Saga #3")
        val fourth = title("four", name = "Fourth Light", position = "Saga #4")
        val candidates = listOf(first, second, third, fourth)
        assertEquals(third.title, detailNextInSeries(second, candidates, emptyList())?.book?.title)
        val saved = listOf(Book(title = third.title, author = third.author, series = third.series, finished = true))
        assertEquals(fourth.title, detailNextInSeries(second, candidates, saved)?.book?.title)
    }

    @Test fun missingOrAmbiguousNextPositionIsNotGuessed() {
        val first = title()
        val second = title("two", name = "Second Light", position = "Saga #2")
        val otherSecond = title("other-two", name = "Different Second", position = "Saga #2")
        val third = title("three", name = "Third Light", position = "Saga #3")
        assertNull(detailNextInSeries(first, listOf(third), emptyList()))
        assertNull(detailNextInSeries(first, listOf(second, otherSecond), emptyList()))
        assertNull(detailNextInSeries(first, listOf(second.copy(title = "Saga Omnibus")), emptyList()))
        assertNull(detailNextInSeries(first, listOf(second.copy(author = "Other Writer")), emptyList()))
        assertNull(detailNextInSeries(first.copy(series = "Saga"), listOf(second), emptyList()))
    }

    @Test fun seriesMustMatchAndAlternateRecordingsDoNotCreateAmbiguity() {
        val first = title()
        val second = title("two", name = "Second Light", position = "Saga #2")
        assertNull(detailNextInSeries(first, listOf(second.copy(series = "Other Saga #2")), emptyList()))
        assertEquals(2, detailNextInSeries(first, listOf(second, second.copy(sourceId = "other")), emptyList())?.offers?.size)
    }

    @Test fun narratorBrowseRequiresReportedNarratorAndMatchesMultipleNames() {
        val book = title().copy(narrator = "First Reader, Second Reader")
        assertTrue(matchesDiscoveryTarget(book, DiscoveryTarget("narrator", "First Reader")))
        assertTrue(matchesDiscoveryTarget(book, DiscoveryTarget("narrator", "First Reader, Second Reader")))
        assertFalse(matchesDiscoveryTarget(book, DiscoveryTarget("narrator", "Other Reader")))
        assertFalse(matchesDiscoveryTarget(book.copy(narrator = null), DiscoveryTarget("narrator", "First Reader")))
    }

    @Test fun multiLibraryLibbyOffersStaySeparateInEditionsAndSemanticsTags() {
        val deichman = title(id = "deichman:42", source = "no.deichman.libby")
            .copy(availabilityLabel = "Available · Deichman")
        val bergen = title(id = "bergen:42", source = "no.deichman.libby")
            .copy(availabilityLabel = "Wait list · Bergen Public Library")
        val audible = title(id = "B001", source = "audible")

        val matched = matchingDetailOffers(deichman, listOf(deichman, bergen, audible))
        assertEquals(listOf(deichman, bergen, audible), matched)

        val groups = detailSourceEditions(matched, emptySet())
        assertEquals(listOf(listOf(deichman), listOf(bergen), listOf(audible)), groups)
        assertEquals(
            "detail-source-card-no.deichman.libby",
            detailSourceCardTag(deichman.sourceId, detailLibbyCardTagSuffix(deichman, isFirstLibbyCard = true)),
        )
        assertEquals(
            "detail-source-card-no.deichman.libby-bergen:42",
            detailSourceCardTag(bergen.sourceId, detailLibbyCardTagSuffix(bergen, isFirstLibbyCard = false)),
        )
        assertEquals(
            "detail-source-card-audible",
            detailSourceCardTag(audible.sourceId, detailLibbyCardTagSuffix(audible, isFirstLibbyCard = false)),
        )
    }

    @Test fun detailLoanStatusLabelPreservesOriginatingLibbyLibrary() {
        val withLibrary = title(id = "bergen:42", source = "no.deichman.libby")
            .copy(availabilityLabel = "Available · Bergen Public Library")
        val withoutLibrary = title(id = "bergen:42", source = "no.deichman.libby")
            .copy(availabilityLabel = "Available")
        val nonLibby = title(id = "B001", source = "audible")
            .copy(availabilityLabel = "Available · Audible")

        assertEquals("In your loans · Bergen Public Library", detailLoanStatusLabel(withLibrary))
        assertEquals("In your loans", detailLoanStatusLabel(withoutLibrary))
        assertEquals("In your loans", detailLoanStatusLabel(withoutLibrary.copy(availabilityLabel = null)))
        assertEquals("In your loans", detailLoanStatusLabel(nonLibby))
    }

    @Test fun contributorListsKeepOrderWhileTrimmingBlanksAndExactDuplicates() {
        assertEquals(emptyList<String>(), parseContributors(null))
        assertEquals(emptyList<String>(), parseContributors(""))
        assertEquals(emptyList<String>(), parseContributors(" , ,,"))
        assertEquals(listOf("Jane Writer"), parseContributors("  Jane Writer  "))
        assertEquals(listOf("Jane Writer", "John Writer"), parseContributors("Jane Writer, John Writer ,Jane Writer"))
    }

    @Test fun unknownAuthorPlaceholderIsDroppedOnlyForAuthors() {
        assertEquals(listOf("Jane Writer"), parseContributors("Unknown Author, Jane Writer", filterUnknownAuthor = true))
        assertEquals(emptyList<String>(), parseContributors("unknown AUTHOR", filterUnknownAuthor = true))
        assertEquals(listOf("Unknown Author", "Jane Writer"), parseContributors("Unknown Author, Jane Writer"))
    }

    @Test fun multipleNarratorsParseIntoSeparateBrowseNames() {
        assertEquals(listOf("First Reader", "Second Reader"), parseContributors("First Reader, Second Reader"))
        assertEquals(listOf("Solo Reader"), parseContributors("Solo Reader"))
    }

    @Test fun threeOrFewerContributorsNeverCollapse() {
        for (count in listOf(0, 1, 3)) {
            val names = (1..count).map { "Name $it" }
            assertEquals(ContributorSlice(names, 0), contributorSlice(names, expanded = false))
            assertEquals(ContributorSlice(names, 0), contributorSlice(names, expanded = true))
        }
    }

    @Test fun fourOrMoreContributorsCollapseToTheFirstThreeWhileCollapsed() {
        assertEquals(3, COLLAPSED_CONTRIBUTOR_LIMIT)
        val four = (1..4).map { "Name $it" }
        assertEquals(ContributorSlice(four.take(3), 1), contributorSlice(four, expanded = false))
        assertEquals(ContributorSlice(four, 0), contributorSlice(four, expanded = true))
        val anthology = parseContributors((1..21).joinToString(", ") { "Author $it" })
        assertEquals(21, anthology.size)
        assertEquals(ContributorSlice(anthology.take(3), 18), contributorSlice(anthology, expanded = false))
        assertEquals(ContributorSlice(anthology, 0), contributorSlice(anthology, expanded = true))
    }

    @Test fun collapsedContributorToggleShowsTheWholeListCount() {
        val four = (1..4).map { "Name $it" }
        assertEquals("Show all (4)", contributorToggleLabel(four, expanded = false))
        assertEquals("Show all (9)", contributorToggleLabel((1..9).map { "Name $it" }, expanded = false))
        assertEquals("Show less", contributorToggleLabel(four, expanded = true))
    }
}
