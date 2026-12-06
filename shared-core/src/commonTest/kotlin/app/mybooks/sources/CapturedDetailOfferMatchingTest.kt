package app.mybooks.sources

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

/** Public Audible/ABB title and author fields captured 2026-11-18; no fabricated provider positives. */
class CapturedDetailOfferMatchingTest {
    @Test fun capturedAudibleSearchTitlesRemoveMarketingWithoutChangingDisplayTitles() {
        CatalogBook("audible", "B08V8B2CGV", "Dungeon Crawler Carl: Dungeon Crawler Carl, Book 1", "Matt Dinniman", series = "Dungeon Crawler Carl #1").let {
            assertEquals("Dungeon Crawler Carl", detailSearchTitle(it))
            assertEquals("Dungeon Crawler Carl: Dungeon Crawler Carl, Book 1", it.title)
        }
        CatalogBook("audible", "1774248182", "He Who Fights with Monsters: A LitRPG Adventure: He Who Fights with Monsters, Book 1", "Shirtaloon, Travis Deverell", series = "He Who Fights with Monsters #1").let {
            assertEquals("He Who Fights with Monsters", detailSearchTitle(it))
            assertEquals("He Who Fights with Monsters: A LitRPG Adventure: He Who Fights with Monsters, Book 1", it.title)
        }
        CatalogBook("audible", "1774249162", "He Who Fights with Monsters 2: A LitRPG Adventure (He Who Fights with Monsters, Book 2)", "Shirtaloon, Travis Deverell", series = "He Who Fights with Monsters #2").let {
            assertEquals("He Who Fights with Monsters 2", detailSearchTitle(it))
            assertEquals("He Who Fights with Monsters 2: A LitRPG Adventure (He Who Fights with Monsters, Book 2)", it.title)
        }
        CatalogBook("audible", "B0BLZNZ47B", "Azarinth Healer: Book One: A LitRPG Adventure", "Rhaegar", series = "Azarinth Healer #1").let {
            assertEquals("Azarinth Healer 1", detailSearchTitle(it))
            assertEquals("Azarinth Healer: Book One: A LitRPG Adventure", it.title)
        }
        CatalogBook("audible", "B0C2QQNGWT", "Azarinth Healer: Book Two", "Rhaegar", series = "Azarinth Healer #2").let {
            assertEquals("Azarinth Healer 2", detailSearchTitle(it))
            assertEquals("Azarinth Healer: Book Two", it.title)
        }
        CatalogBook("audible", "B08V4MTZTP", "Shadeslinger: The Ripple System, Book 1 (A Fantasy LitRPG Series)", "Kyle Kirrin, Portal Books", series = "The Ripple System #1").let {
            assertEquals("Shadeslinger", detailSearchTitle(it))
            assertEquals("Shadeslinger: The Ripple System, Book 1 (A Fantasy LitRPG Series)", it.title)
        }
        CatalogBook("audible", "B09XY39B53", "Dissonance: A LitRPG Adventure (Unbound Book 1)", "Nicoli Gonnella", series = "Unbound #1").let {
            assertEquals("Dissonance", detailSearchTitle(it))
            assertEquals("Dissonance: A LitRPG Adventure (Unbound Book 1)", it.title)
        }
    }

    @Test fun capturedAbbVariantsMatchButBarePrimalTitleDoesNotBecomeVolumeTwo() {
        CatalogBook("audible", "1774248182", "He Who Fights with Monsters: A LitRPG Adventure: He Who Fights with Monsters, Book 1", "Shirtaloon, Travis Deverell", series = "He Who Fights with Monsters #1").let { seed ->
            CatalogBook("audiobookbay", "/abss/he-bwho-fights-with-monsters-a-litrpg-adventure-book-1-shirtaloon/", "He Who Fights with Monsters - A LitRPG Adventure, Book 1", "Shirtaloon").let { candidate ->
                assertEquals(true, sameDetailWork(seed, candidate), candidate.title)
                assertEquals(true, sameDetailWork(candidate, seed), candidate.title)
            }
        }
        CatalogBook("audible", "1774249162", "He Who Fights with Monsters 2: A LitRPG Adventure (He Who Fights with Monsters, Book 2)", "Shirtaloon, Travis Deverell", series = "He Who Fights with Monsters #2").let { seed ->
            CatalogBook("audiobookbay", "/abss/he-who-rfights-with-monsters-2-a-litrpg-adventure-he-who-fights-with-monsters-book-2-shirtaloon/", "He Who Fights with Monsters 2: A LitRPG Adventure (He Who Fights with Monsters, Book 2)", "Shirtaloon").let { candidate ->
                assertEquals(true, sameDetailWork(seed, candidate), candidate.title)
                assertEquals(true, sameDetailWork(candidate, seed), candidate.title)
            }
            CatalogBook("audiobookbay", "/abss/hee-who-fights-with-monsters-2-a-litrpg-adventure-shirtaloon/", "He Who Fights with Monsters 2: A LitRPG Adventure", "Shirtaloon").let { candidate ->
                assertEquals(true, sameDetailWork(seed, candidate), candidate.title)
                assertEquals(true, sameDetailWork(candidate, seed), candidate.title)
            }
        }
        CatalogBook("audible", "B09V5RZFDG", "The Primal Hunter 2: A LitRPG Adventure", "Zogarth", series = "The Primal Hunter #2").let { seed ->
            CatalogBook("audiobookbay", "/abss/the-pjrimal-hunter-2-zogarth/", "The Primal Hunter 2", "Zogarth").let { candidate ->
                assertEquals(true, sameDetailWork(seed, candidate), candidate.title)
                assertEquals(true, sameDetailWork(candidate, seed), candidate.title)
            }
            CatalogBook("audiobookbay", "/abss/tkhe-primal-hunter-zogarth/", "The Primal Hunter", "Zogarth").let { candidate ->
                assertEquals(false, sameDetailWork(seed, candidate), candidate.title)
                assertEquals(false, sameDetailWork(candidate, seed), candidate.title)
            }
        }
    }
    @Test fun finalCapturedRepeatedWorkAndPlainSeriesSuffixesMatchConservatively() {
        CatalogBook("audible", "B0FXYG2KS5", "Life Reset: New Era Online: Life Reset, Book 1", "Shemer Kuznits", series = "New Era Online #1").let { seed ->
            assertEquals("Life Reset: New Era Online: Life Reset, Book 1", detailSearchTitle(seed))
            CatalogBook("audiobookbay", "/abss/lxife-reset-new-era-online-book-1-shemer-kuznits/", "Life Reset: New Era Online, Book 1 ", "Shemer Kuznits").let { candidate ->
                assertTrue(sameDetailWork(seed, candidate), candidate.title)
                assertTrue(sameDetailWork(candidate, seed), candidate.title)
                assertFalse(sameDetailWork(seed, candidate.copy(author = "Another Author")))
                assertFalse(sameDetailWork(seed.copy(series = "Different Series #1"), candidate))
                assertFalse(sameDetailWork(seed, candidate.copy(title = candidate.title + " Omnibus")))
                assertFalse(sameDetailWork(seed.copy(series = seed.series!!.substringBeforeLast('#') + "#9"), candidate))
            }
        }
        CatalogBook("audible", "B0FY3PSSBP", "Life Reset: EvP: (Environment vs. Player): New Era Online: Life Reset, Book 2", "Shemer Kuznits", series = "New Era Online #2").let { seed ->
            assertEquals("Life Reset: EvP: (Environment vs. Player): New Era Online: Life Reset, Book 2", detailSearchTitle(seed))
            CatalogBook("audiobookbay", "/abss/lifeo-reset-evp-environment-vs-player-new-era-online-book-2-shemer-kuznits/", "Life Reset: EvP (Environment vs. Player): New Era Online, Book 2  ", "Shemer Kuznits").let { candidate ->
                assertTrue(sameDetailWork(seed, candidate), candidate.title)
                assertTrue(sameDetailWork(candidate, seed), candidate.title)
                assertFalse(sameDetailWork(seed, candidate.copy(author = "Another Author")))
                assertFalse(sameDetailWork(seed.copy(series = "Different Series #1"), candidate))
                assertFalse(sameDetailWork(seed, candidate.copy(title = candidate.title + " Omnibus")))
                assertFalse(sameDetailWork(seed.copy(series = seed.series!!.substringBeforeLast('#') + "#9"), candidate))
            }
        }
        CatalogBook("audible", "B09XY39B53", "Dissonance: A LitRPG Adventure (Unbound Book 1)", "Nicoli Gonnella", series = "Unbound #1").let { seed ->
            assertEquals("Dissonance", detailSearchTitle(seed))
            CatalogBook("audiobookbay", "/abss/discsonance-unbound-1-nicoli-gonnella/", "Dissonance, Unbound #1", "Nicoli Gonnella").let { candidate ->
                assertTrue(sameDetailWork(seed, candidate), candidate.title)
                assertTrue(sameDetailWork(candidate, seed), candidate.title)
                assertFalse(sameDetailWork(seed, candidate.copy(author = "Another Author")))
                assertFalse(sameDetailWork(seed.copy(series = "Different Series #1"), candidate))
                assertFalse(sameDetailWork(seed, candidate.copy(title = candidate.title + " Omnibus")))
                assertFalse(sameDetailWork(seed.copy(series = seed.series!!.substringBeforeLast('#') + "#9"), candidate))
            }
            CatalogBook("audiobookbay", "/abss/dissosnance-unbound-book-1-nicoli-gonnella/", "Dissonance Unbound, Book 1 ", "Nicoli Gonnella").let { candidate ->
                assertTrue(sameDetailWork(seed, candidate), candidate.title)
                assertTrue(sameDetailWork(candidate, seed), candidate.title)
                assertFalse(sameDetailWork(seed, candidate.copy(author = "Another Author")))
                assertFalse(sameDetailWork(seed.copy(series = "Different Series #1"), candidate))
                assertFalse(sameDetailWork(seed, candidate.copy(title = candidate.title + " Omnibus")))
                assertFalse(sameDetailWork(seed.copy(series = seed.series!!.substringBeforeLast('#') + "#9"), candidate))
            }
        }
    }

    @Test fun knownSeriesLeadingArticlesAndBracketedCreditsKeepTheirExistingDecoders() {
        val godok = CatalogBook("audible", "godok", "Adventures in Godok", "Always RollsAOne, Erick Thiemke", series = "A Soldier’s Life #6")
        val onlySeries = CatalogBook("audiobookbay", "six", "A Soldier’s Life Book 6", godok.author)
        val bracketed = onlySeries.copy(title = "Adventures in Godok (A Soldier’s Life #6)", author = "Erik Thiemke")
        listOf(onlySeries, bracketed).forEach {
            assertTrue(sameDetailWork(godok, it))
            assertTrue(sameDetailWork(it, godok))
        }
        val owned = CatalogBook("audible", "12", "The Player Who Reached the Top, Book 12", "Rick Scar", series = "The Player Who Reached the Top #12")
        val variant = owned.copy(sourceId = "goodreads", title = "The Player Who Reached the Top: A LitRPG Adventure")
        assertTrue(sameDetailWork(owned, variant))
        assertTrue(sameDetailWork(variant, owned))
        assertFalse(sameDetailWork(owned, variant.copy(series = "The Player Who Reached the Top #11")))
    }

}
