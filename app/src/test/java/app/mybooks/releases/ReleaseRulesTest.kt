package app.mybooks.releases

import app.mybooks.data.*
import app.mybooks.sources.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReleaseRulesTest {
    private val today = LocalDate.of(2026, 11, 9)
    private val follows = listOf(Follow("author", "Writer"))
    private fun book(id: String = "ASIN1", date: String? = "2026-11-10", host: String = "com") = CatalogBook(
        "audible", id, "Title", "Writer", releaseDate = date, sourceUrl = "https://www.audible.$host/pd/$id", language = "english")
    private fun entries(vararg books: CatalogBook) = releaseEntries(books.toList(), emptyList(), follows, "us", 100)
    @Test fun exactMarketAndAudioAdapterRequired() {
        assertEquals(1, entries(book()).size)
        assertTrue(entries(book(host = "co.uk")).isEmpty())
        assertTrue(entries(book().copy(sourceId = "org.openlibrary.metadata")).isEmpty())
        assertTrue(entries(book().copy(sourceUrl = null)).isEmpty())
        assertFalse(entries(book()).single().available)
        assertNull(entries(book()).single().releaseZone)
    }
    @Test fun awaitedRecordingSurvivesBoundedDiscoveryAbsenceButDateRemovalAndMarketChangesSuspendIt() {
        val entry = entries(book()).single()
        val old = ReleaseState(entries = listOf(entry), reminders = setOf(entry.key))
        val retained = retainAwaitedReleaseEntries(old, emptyList(), emptyList(), emptyList(), "us", 999)
        assertEquals(1, retained.size)
        assertEquals(100L, retained.single().checkedAt) // Missing query result never freshens evidence.
        assertFalse(retained.single().explicitFollow)
        val removedDate = retainAwaitedReleaseEntries(old, emptyList(), listOf(book(date = null)), emptyList(), "us", 999)
        assertEquals(ReleaseDatePrecision.REMOVED, removedDate.single().precision)
        assertNull(removedDate.single().day)
        assertTrue(retainAwaitedReleaseEntries(old, emptyList(), emptyList(), emptyList(), "uk", 999).isEmpty())
        assertTrue(retainAwaitedReleaseEntries(old.copy(entries = emptyList()), emptyList(), emptyList(), emptyList(), "us", 999).isEmpty())
        val changed = retainAwaitedReleaseEntries(old, emptyList(), listOf(book(date = "2026-11-12")), emptyList(), "us", 999).single()
        assertEquals("2026-11-12", changed.date)
    }
    @Test fun disabledSourceSuspendsAlertsButKeepsExactNotificationIdentity() {
        val entry = entries(book(date = today.toString())).single()
        val old = ReleaseState(entries = listOf(entry), reminders = setOf(entry.key))
        val suspended = reconcileReleaseScope(old, emptySet(), "us", emptyList())
        assertTrue(suspended.entries.isEmpty())
        assertTrue(releaseNotificationEntries(suspended, today).isEmpty())
        assertEquals(entry.key, releaseEntryForNotification(suspended, entry.key)?.key)
        assertEquals(old.reminders, suspended.reminders)
        val restored = reconcileReleaseScope(suspended, setOf("audible"), "us", emptyList())
        assertEquals(1, restored.entries.size)
        assertTrue(restored.suspendedEntries.isEmpty())
        assertEquals(restored, reconcileReleaseScope(restored, setOf("audible"), "us", emptyList()))
    }
    @Test fun datesStayWithEachRecordingAndLanguage() {
        val list = entries(book(), book("ASIN2", "2026-12-01").copy(language = "german"))
        assertEquals(2, list.size)
        assertEquals(setOf("2026-11-10", "2026-12-01"), list.map { it.date }.toSet())
        assertEquals(ReleaseDatePrecision.MONTH, releasePrecision("2026-11"))
        assertEquals(ReleaseDatePrecision.UNKNOWN, releasePrecision("2026-99-99"))
        assertNull(entries(book(date = "2026-11")).single().day)
    }
    @Test fun initialBaselineAndFirstFollowAreSilentButFutureCanNotify() {
        val future = entries(book())
        val baseline = observeReleases(ReleaseState(), future, follows, today)
        assertTrue(releaseRevealEntries(baseline, today).isEmpty())
        assertEquals(1, releaseRevealEntries(baseline, today.plusDays(1)).size)
        val existing = observeReleases(ReleaseState(), entries(book(date = today.toString())), follows, today)
        assertTrue(releaseRevealEntries(existing, today).isEmpty())
        assertTrue(releaseNotificationEntries(existing, today).isEmpty())
    }
    @Test fun retryRestartDateChangesRemovalAndOfflineCatchup() {
        val initial = observeReleases(ReleaseState(), entries(book()), follows, today)
        val event = releaseEventKey(initial.entries.single())
        val delivered = initial.copy(delivered = setOf(event), revealed = setOf(event))
        assertTrue(releaseNotificationEntries(delivered, today.plusDays(1)).isEmpty())
        val postponed = observeReleases(delivered.copy(reminders = setOf(delivered.entries.single().key)), entries(book(date = "2026-11-12")), follows, today.plusDays(1))
        assertEquals(1, releaseNotificationEntries(postponed, today.plusDays(3)).size)
        assertEquals(1, releaseRevealEntries(postponed, today.plusDays(4)).size)
        assertTrue(releaseNotificationEntries(postponed, today.plusDays(4)).isEmpty())
        assertTrue(releaseRevealEntries(postponed, today.plusDays(11)).isEmpty())
        val removed = observeReleases(postponed, entries(book(date = null)), follows, today)
        assertNull(nextReleaseReminder(removed, today))
        val suspended = postponed.copy(entries = emptyList(), reminders = setOf(postponed.entries.single().key))
        assertNull(nextReleaseReminder(suspended, today))
        assertEquals(1, suspended.reminders.size)
    }
    @Test fun newReleaseAfterEstablishedFollowIsEligibleButFollowNeverOptsIntoSystemAlerts() {
        val baseline = observeReleases(ReleaseState(), emptyList(), follows, today.minusDays(1))
        val fresh = observeReleases(baseline, entries(book(date = today.toString())), follows, today)
        assertEquals(1, releaseRevealEntries(fresh, today).size)
        assertTrue(releaseNotificationEntries(fresh, today).isEmpty())
        assertNull(nextReleaseReminder(fresh, today))
    }
    @Test fun duplicateWorkCoalescesAndPersistedJsonRoundTrips() {
        val state = observeReleases(ReleaseState(), entries(book(), book("ASIN2")), follows, today)
        assertEquals(1, releaseNotificationEntries(state.copy(reminders = state.entries.map { it.key }.toSet()), today.plusDays(1)).size)
        val json = kotlinx.serialization.json.Json
        val encoded = json.encodeToString(ReleaseState.serializer(), state)
        assertEquals(state, json.decodeFromString(ReleaseState.serializer(), encoded))
    }
    @Test fun calendarDaySurvivesDstAndTimezoneTravelWithoutClaimingAvailability() {
        val state = observeReleases(ReleaseState(), entries(book(date = "2026-11-01")), follows, LocalDate.of(2026, 10, 30))
        val date = nextReleaseReminder(state.copy(reminders = state.entries.map { it.key }.toSet()), LocalDate.of(2026, 10, 31))!!
        val ny = date.atTime(10, 0).atZone(ZoneId.of("America/New_York"))
        val oslo = date.atTime(10, 0).atZone(ZoneId.of("Europe/Oslo"))
        assertEquals(10, ny.hour)
        assertEquals(10, oslo.hour)
        assertNotEquals(ny.toInstant(), oslo.toInstant())
        assertFalse(state.entries.single().available)
    }
    @Test fun dismissingTodayDoesNotAcknowledgeAnotherDayOrMarket() {
        val current = entries(book(date = today.toString())).single()
        val sameDayEdition = current.copy(key = "other-edition", book = current.book.copy(id = "ASIN2"))
        val future = current.copy(key = "later-edition", date = today.plusDays(3).toString())
        val otherMarket = current.copy(key = "uk-edition", region = "uk")
        val state = ReleaseState(entries = listOf(current, sameDayEdition, future, otherMarket),
            eligible = listOf(current, sameDayEdition, future, otherMarket).map(::releaseEventKey).toSet())
        val dismissed = acknowledgeReleaseReveal(state, listOf(current.key))
        assertTrue(releaseEventKey(current) in dismissed.revealed)
        assertTrue(releaseEventKey(sameDayEdition) in dismissed.revealed)
        assertFalse(releaseEventKey(future) in dismissed.revealed)
        assertFalse(releaseEventKey(otherMarket) in dismissed.revealed)
        assertEquals(listOf(future.key), releaseRevealEntries(dismissed.copy(entries = listOf(future)), today.plusDays(3)).map { it.key })
    }
}
