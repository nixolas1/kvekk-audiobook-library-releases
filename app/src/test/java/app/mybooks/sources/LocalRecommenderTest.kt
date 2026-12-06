package app.mybooks.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalRecommenderTest {
    private fun rec(c: List<BookProfile>, fb: List<Feedback> = emptyList(), f: Follows = Follows(), owned: List<BookProfile> = emptyList()) =
        LocalRecommender.recommend(c, fb, f, owned)

    @Test fun noEvidenceMeansNoRecommendations() {
        assertEquals(emptyList<Recommendation>(), rec(listOf(book("A", "X", tags = listOf("Fantasy")))))
    }

    @Test fun followedAuthorBeatsTagOverlap() {
        val r = rec(
            listOf(book("Tag only", "Y", tags = listOf("fantasy")), book("By followed", "Will Wight")),
            fb = listOf(Feedback(book("Liked", "Z", tags = listOf("Fantasy")), FeedbackKind.LIKED)),
            f = Follows(authors = setOf("will wight")),
        )
        assertEquals(listOf("By followed", "Tag only"), r.map { it.book.title })
        assertTrue(r[0].reasons.single().startsWith("You follow"))
    }

    @Test fun identityIsSourceIndependentAndCaseInsensitive() {
        val seen = Feedback(book("Dungeon Crawler Carl", "Matt Dinniman", id = "abc", sourceId = "audiobookdb", tags = listOf("Litrpg")), FeedbackKind.NOT_INTERESTED)
        val sameElsewhere = book("dungeon crawler carl!", "MATT DINNIMAN", id = "zzz", sourceId = "other", tags = listOf("Litrpg"))
        val r = rec(listOf(sameElsewhere), fb = listOf(seen), f = Follows(authors = setOf("Matt Dinniman")))
        assertTrue("a rejected book must not return via another source", r.isEmpty())
    }

    @Test fun ownedBooksAreNotSuggested() {
        val c = book("Owned", "Will Wight")
        assertTrue(rec(listOf(c), f = Follows(authors = setOf("Will Wight")), owned = listOf(c.copy(sourceId = "x", id = "9"))).isEmpty())
    }

    @Test fun duplicateCandidatesCollapseToBest() {
        val a = book("Same", "Will Wight", id = "1", sourceId = "s1")
        val b = book("Same", "Will Wight", id = "2", sourceId = "s2", tags = listOf("Epic"))
        val r = rec(listOf(a, b), f = Follows(authors = setOf("Will Wight"), tags = setOf("Epic")))
        assertEquals(1, r.size)
        assertEquals("2", r[0].book.id)
    }

    @Test fun negativeFeedbackSuppressesSimilarAuthorAndTags() {
        val bad = Feedback(book("Bad", "Same Author", tags = listOf("Romance")), FeedbackKind.DISLIKED)
        val r = rec(
            listOf(book("Another", "Same Author", tags = listOf("Romance")), book("Fine", "Other", series = "S", tags = listOf("Fantasy"))),
            fb = listOf(bad, Feedback(book("Good", "Q", tags = listOf("Fantasy")), FeedbackKind.LIKED)),
        )
        assertEquals(listOf("Fine"), r.map { it.book.title })
    }

    @Test fun sameSeriesAsLikedBookIgnoresVolumeNumber() {
        val liked = Feedback(book("Cradle 1", "Will Wight", series = "Cradle #1"), FeedbackKind.LIKED)
        val r = rec(listOf(book("Cradle 2", "Someone Else", series = "Cradle #2")), fb = listOf(liked))
        assertEquals("Same series as a book you liked", r.single().reasons.single())
    }

    @Test fun noisyTagsAreCapped() {
        val tags = (1..30).map { "t$it" }
        val fb = (1..5).map { Feedback(book("L$it", "A$it", tags = tags), FeedbackKind.LIKED) }
        val r = rec(listOf(book("Cand", "Z", tags = tags)), fb = fb)
        assertTrue(r.single().score <= LocalRecommender.TAG_CAP + 1e-9)
    }

    @Test fun multipleAuthorsAndSeparatorsMatch() {
        assertEquals(setOf("travis deverell", "shirtaloon"), LocalRecommender.authorsOf("Travis Deverell, Shirtaloon"))
        assertEquals(LocalRecommender.identityOf("T", "B & A"), LocalRecommender.identityOf("t", "A, B"))
    }

    @Test fun deterministicOrderAndLimit() {
        val cands = listOf("b", "a", "c").map { book(it, "Followed") }
        val r1 = LocalRecommender.recommend(cands, emptyList(), Follows(authors = setOf("Followed")), limit = 2)
        assertEquals(listOf("a", "b"), r1.map { it.book.title })
        assertEquals(0, LocalRecommender.recommend(cands, emptyList(), Follows(authors = setOf("Followed")), limit = -1).size)
    }

    @Test fun repeatedFeedbackOnSameBookCountsOnce() {
        val b = book("B", "Auth", tags = listOf("x"))
        val once = rec(listOf(book("C", "Auth")), fb = listOf(Feedback(b, FeedbackKind.LIKED)))
        val twice = rec(listOf(book("C", "Auth")), fb = listOf(Feedback(b, FeedbackKind.LIKED), Feedback(b, FeedbackKind.LIKED)))
        assertEquals(once.single().score, twice.single().score, 1e-9)
    }
}
