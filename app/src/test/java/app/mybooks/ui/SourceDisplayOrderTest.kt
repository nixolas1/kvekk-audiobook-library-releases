package app.mybooks.ui

import app.mybooks.sources.SourceAccount
import app.mybooks.sources.SourceInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceDisplayOrderTest {
    @Test fun establishedAudiobookSourcesPrecedeOthersInTheRequestedOrder() {
        val ids = listOf("kobo", "other-community", "org.archive.librivox", "no.deichman.libby", "audiobookshelf", "audible", "downpour", "audiobookbay")
        assertEquals(listOf("audible", "audiobookbay", "audiobookshelf", "no.deichman.libby", "downpour", "kobo", "org.archive.librivox", "other-community"),
            ids.sortedBy(::sourceDisplayPriority))
    }

    @Test fun savedOrderWithMetadataBeforeNewAudiobookSourceEmitsSingleSectionEach() {
        val sources = listOf(
            source("hoopla"),
            source("org.openlibrary.metadata"),
            source("audible"),
            source("goodreads"),
            source("no.deichman.libby"),
            source("audiobookdb"),
        )
        val preferredOrder = listOf(
            "no.deichman.libby",
            "org.openlibrary.metadata",
            "goodreads",
            "audible",
        )

        val entries = orderSourcesForDisplay(
            sources = sources,
            preferredOrder = preferredOrder,
            sourceKinds = mapOf("org.openlibrary.metadata" to "metadata"),
            sortRanks = mapOf("audiobookdb" to 2),
        )

        assertEquals(
            listOf("no.deichman.libby", "audible", "hoopla", "org.openlibrary.metadata", "goodreads", "audiobookdb"),
            entries.map { it.source.id },
        )
        assertEquals(
            listOf("Audiobook sources", "Metadata & recommendations"),
            entries.mapNotNull { it.sectionHeading },
        )
        assertEquals("Audiobook sources", entries.first().sectionHeading)
        assertEquals("Metadata & recommendations", entries[3].sectionHeading)
        assertEquals(emptyList<String>(), entries.mapNotNull { it.groupHeading })
    }

    @Test fun groupedLayoutKeepsGroupsContiguousWithoutMetadataSubheadings() {
        val sources = listOf(
            source("addon.beta", builtIn = false),
            source("public.archive", builtIn = true),
            source("account.custom", builtIn = false),
            source("hoopla", builtIn = true),
            source("goodreads", builtIn = true),
            source("addon.alpha", builtIn = false),
            source("managed.custom", builtIn = false),
            source("audible", builtIn = true),
            source("public.extra", builtIn = true),
            source("addon.metadata", builtIn = false),
            source("org.openlibrary.metadata", builtIn = true),
        )
        val preferredOrder = listOf(
            "addon.alpha",
            "public.extra",
            "managed.custom",
            "addon.metadata",
            "audible",
            "addon.beta",
            "public.archive",
            "account.custom",
            "org.openlibrary.metadata",
            "goodreads",
        )

        val entries = orderSourcesForDisplay(
            sources = sources,
            preferredOrder = preferredOrder,
            sourceKinds = mapOf("addon.metadata" to "Metadata catalog"),
            layout = SourcesLayout.GROUPED,
            accounts = listOf(SourceAccount("account.custom", signedIn = true)),
            managedSourceIds = setOf("managed.custom"),
        )

        assertEquals(
            listOf(
                "audible",
                "hoopla",
                "managed.custom",
                "account.custom",
                "public.extra",
                "public.archive",
                "addon.alpha",
                "addon.beta",
                "addon.metadata",
                "org.openlibrary.metadata",
                "goodreads",
            ),
            entries.map { it.source.id },
        )
        assertEquals(
            listOf("Audiobook sources", "Metadata & recommendations"),
            entries.mapNotNull { it.sectionHeading },
        )
        assertEquals(
            listOf("Your accounts", "Public catalogs", "Installed add-ons"),
            entries.mapNotNull { it.groupHeading },
        )
        assertEquals("Your accounts", entries[2].groupHeading)
        assertEquals("Public catalogs", entries[4].groupHeading)
        assertEquals("Installed add-ons", entries[6].groupHeading)
        assertEquals(emptyList<String>(), entries.filter { it.metadata }.mapNotNull { it.groupHeading })
    }

    private fun source(id: String, builtIn: Boolean = true) = SourceInfo(id, id, "", builtIn)
}
