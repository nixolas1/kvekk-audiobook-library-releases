package app.mybooks.releases

import app.mybooks.data.*
import app.mybooks.sources.*
import java.time.LocalDate
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class FollowReleaseNotificationsTest {
    private val today = LocalDate.of(2026, 11, 9)
    private val authorFollow = Follow("author", "Alice")
    private val seriesFollow = Follow("series", "The Archive")
    private val author = DiscoveryTarget("author", "Alice")
    private val series = DiscoveryTarget("series", "The Archive", "Alice")

    private fun book(
        id: String,
        date: String?,
        seriesName: String? = null,
        authorName: String = "Alice",
        title: String = "Book $id",
        language: String = "english",
    ) = CatalogBook(
        "audible", id, title, authorName, series = seriesName, releaseDate = date,
        sourceUrl = "https://www.audible.com/pd/$id", language = language)

    private fun entry(book: CatalogBook, follows: List<Follow> = listOf(authorFollow, seriesFollow)): ReleaseEntry =
        releaseEntries(listOf(book), emptyList(), follows, "us", 100).single()

    @Test fun oldReleaseStateJsonDecodesWithEmptySubscriptionFields() {
        val old = Json.decodeFromString<ReleaseState>("""{"entries":[],"reminders":[],"initialized":true}""")
        assertTrue(old.subscribedFollows.isEmpty())
        assertTrue(old.followAlertDelivered.isEmpty())
        assertTrue(old.initialized)
    }

    @Test fun subscribingSilentlyBaselinesKnownBooksAndLeavesReleaseDayEligible() {
        val past = entry(book("past", "2026-11-01"))
        val future = entry(book("future", "2026-11-20"))
        val state = subscribeFollow(ReleaseState(entries = listOf(past, future)), author, true, today)
        assertEquals(setOf(author.key), state.subscribedFollows)
        assertTrue(followAlertEventKey(past) in state.followAlertDelivered)
        assertTrue(followWorkAlertEventKey(past) in state.followAlertDelivered)
        assertTrue(followAlertEventKey(future) in state.followAlertDelivered)
        assertTrue(followWorkAlertEventKey(future) in state.followAlertDelivered)
        assertTrue(releaseNotificationEntries(state, LocalDate.parse("2026-11-20")).isNotEmpty())
        assertTrue(followAlertEntries(state, listOf(authorFollow), today).isEmpty())
    }

    @Test fun secondEditionOfBaselinedOrAlertedWorkDoesNotFireDuplicateAlert() {
        val firstEdition = entry(book("ASIN1", "2026-11-20", title = "Starfall"))
        val secondEdition = entry(book("ASIN2", "2026-11-20", title = "Starfall"))
        assertEquals(firstEdition.workKey, secondEdition.workKey)

        // Second edition of an already-baselined work must not alert.
        val baselined = subscribeFollow(ReleaseState(entries = listOf(firstEdition)), author, true, today)
        val afterBaselinedSecond = baselined.copy(entries = listOf(firstEdition, secondEdition))
        assertTrue(followAlertEntries(afterBaselinedSecond, listOf(authorFollow), today).isEmpty())

        // Second edition of an already-alerted work must not re-alert.
        val alertedState = ReleaseState(entries = listOf(firstEdition), subscribedFollows = setOf(author.key))
        val initialAlerts = followAlertEntries(alertedState, listOf(authorFollow), today)
        assertEquals(listOf(firstEdition), initialAlerts)
        val acknowledged = acknowledgeFollowDelivery(alertedState, initialAlerts)
        val afterAlertedSecond = acknowledged.copy(entries = listOf(firstEdition, secondEdition))
        assertTrue(followAlertEntries(afterAlertedSecond, listOf(authorFollow), today).isEmpty())
    }

    @Test fun newlyFoundUpcomingAndRecentBooksAlertOnceAndDeduplicateSameWork() {
        val upcoming = entry(book("new", "2026-11-20"))
        val recent = entry(book("recent", "2026-11-01"))
        val otherEdition = upcoming.copy(key = "another-edition", book = upcoming.book.copy(id = "edition2"))
        val state = ReleaseState(entries = listOf(upcoming, otherEdition, recent), subscribedFollows = setOf(author.key))
        val alerts = followAlertEntries(state, listOf(authorFollow), today)
        assertEquals(2, alerts.size)
        val acknowledged = acknowledgeFollowDelivery(state, alerts)
        assertTrue(followAlertEntries(acknowledged, listOf(authorFollow), today).isEmpty())
    }

    @Test fun followAlertEntriesRespectsLanguageFilter() {
        val german = entry(book("DE1", "2026-11-20", title = "Shared Work", language = "german"))
        val english = entry(book("EN1", "2026-11-20", title = "Shared Work", language = "english"))
        val frenchOnly = entry(book("FR1", "2026-11-21", title = "French Title", language = "french"))
        val state = ReleaseState(entries = listOf(german, english, frenchOnly), subscribedFollows = setOf(author.key))

        val englishOnly = LanguageFilter(allowed = setOf("en"), includeUnknown = false)
        val filtered = followAlertEntries(state, listOf(authorFollow), today, englishOnly)
        assertEquals(listOf(english), filtered)

        val noMatches = followAlertEntries(state, listOf(authorFollow), today, LanguageFilter(allowed = setOf("no"), includeUnknown = false))
        assertTrue(noMatches.isEmpty())
    }

    @Test fun partialSubscribedRefreshPreservesUnsubscribedListenedAndFailedTargets() {
        val bobFollow = Follow("author", "Bob")
        val daveFollow = Follow("author", "Dave")
        val dave = DiscoveryTarget("author", "Dave")
        val allFollows = listOf(authorFollow, bobFollow, daveFollow)
        val listenedBook = Book(id = "carol-1", title = "Old Carol Book", author = "Carol", positionMs = 120_000L, durationMs = 600_000L)

        val aliceOld = book("A1", "2026-11-15", authorName = "Alice", title = "Alice Existing")
        val bobExisting = book("B1", "2026-11-18", authorName = "Bob", title = "Bob Unsubscribed")
        val carolListened = book("C1", "2026-11-19", authorName = "Carol", title = "Carol Listened")
        val daveExisting = book("D1", "2026-11-22", authorName = "Dave", title = "Dave Failed Target")

        val initialEntries = releaseEntries(
            listOf(aliceOld, bobExisting, carolListened, daveExisting),
            listOf(listenedBook),
            allFollows,
            "us",
            100L,
        )
        var state = observeReleases(ReleaseState(), initialEntries, allFollows, today)
        state = subscribeFollow(state, author, true, today)
        state = subscribeFollow(state, dave, true, today)

        // Only Alice refreshed cleanly (Dave failed, Bob is unsubscribed, Carol is a listened author).
        val aliceNew = book("A2", "2026-11-25", authorName = "Alice", title = "Alice Brand New")
        val updated = observeSubscribedReleases(
            old = state,
            refreshedTargets = listOf(author),
            candidates = listOf(aliceOld, aliceNew),
            saved = listOf(listenedBook),
            follows = allFollows,
            region = "us",
            checkedAt = 200L,
            today = today,
        )

        val ids = updated.entries.map { it.book.id }.toSet()
        assertTrue("Alice existing kept", "A1" in ids)
        assertTrue("Alice new added", "A2" in ids)
        assertTrue("Unsubscribed Bob preserved", "B1" in ids)
        assertTrue("Listened author Carol preserved", "C1" in ids)
        assertTrue("Failed subscribed target Dave preserved", "D1" in ids)

        val alerts = followAlertEntries(updated, allFollows, today)
        assertEquals(listOf("A2"), alerts.map { it.book.id })
    }

    @Test fun followJobReconcileActionIsIdempotentWhenJobAlreadyPending() {
        val empty = ReleaseState()
        val subscribed = ReleaseState(subscribedFollows = setOf(author.key))

        assertEquals(FollowJobReconcileAction.CANCEL, followJobReconcileAction(empty, hasPendingJob = false))
        assertEquals(FollowJobReconcileAction.CANCEL, followJobReconcileAction(empty, hasPendingJob = true))
        assertEquals(FollowJobReconcileAction.SCHEDULE, followJobReconcileAction(subscribed, hasPendingJob = false))
        assertEquals(FollowJobReconcileAction.KEEP_EXISTING, followJobReconcileAction(subscribed, hasPendingJob = true))
    }

    @Test fun subscribedFollowDatesAreIncludedInReminderAlarmAndUnsubscribedDatesAreNot() {
        val releaseToday = entry(book("today", today.toString()))
        val state = ReleaseState(entries = listOf(releaseToday), subscribedFollows = setOf(author.key))
        assertEquals(listOf(releaseToday), releaseNotificationEntries(state, today))
        assertEquals(today, nextReleaseReminder(state, today))
        val off = subscribeFollow(state, author, false, today)
        assertTrue(releaseNotificationEntries(off, today).isEmpty())
        assertNull(nextReleaseReminder(off, today))
        val onlySeries = state.copy(subscribedFollows = setOf(series.key))
        assertTrue(releaseNotificationEntries(onlySeries, today).isEmpty())
        assertNull(nextReleaseReminder(onlySeries, today))
    }

    @Test fun unfollowingPrunesSubscriptionAndOldReleaseAlertsExpireAfterThirtyDays() {
        val stale = entry(book("stale", "2026-10-09"))
        val state = ReleaseState(entries = listOf(stale), subscribedFollows = setOf(author.key))
        assertTrue(followAlertEntries(state, listOf(authorFollow), today).isEmpty())
        val removed = reconcileReleaseScope(state, setOf("audible"), "us", emptyList())
        assertTrue(removed.subscribedFollows.isEmpty())
        assertFalse(shouldScheduleFollowJob(removed))
        assertTrue(shouldScheduleFollowJob(state))
        assertFalse(shouldRunFollowJob(state, notificationsAllowed = false))
        assertTrue(shouldRunFollowJob(state, notificationsAllowed = true))
        assertFalse(shouldRunFollowJob(removed, notificationsAllowed = true))
    }

    @Test fun monthPrecisionFutureCanAlertButPastMonthCannot() {
        val futureMonth = entry(book("month-future", "2026-12"))
        val pastMonth = entry(book("month-past", "2026-10"))
        val state = ReleaseState(entries = listOf(futureMonth, pastMonth), subscribedFollows = setOf(author.key))
        assertEquals(listOf(futureMonth), followAlertEntries(state, listOf(authorFollow), today))
    }

    @Test fun notificationTextIncludesAuthorDateAndMultipleTitles() {
        val one = entry(book("one", "2026-11-20", authorName = "Alice", title = "Starfall"))
        val (singleTitle, singleBody) = followAlertNotificationText(listOf(one))
        assertEquals("New release: Starfall", singleTitle)
        assertTrue(singleBody.startsWith("Alice · "))

        val two = entry(book("two", "2026-11-21", authorName = "Alice", title = "Moonrise"))
        val (pairTitle, pairBody) = followAlertNotificationText(listOf(one, two))
        assertEquals("2 new releases from your follows", pairTitle)
        assertEquals("Starfall, Moonrise", pairBody)

        val three = entry(book("three", "2026-11-22", authorName = "Alice", title = "Suncrest"))
        val four = entry(book("four", "2026-11-23", authorName = "Alice", title = "Skybound"))
        val (manyTitle, manyBody) = followAlertNotificationText(listOf(one, two, three, four))
        assertEquals("4 new releases from your follows", manyTitle)
        assertEquals("Starfall, Moonrise and 2 more", manyBody)
    }
}
