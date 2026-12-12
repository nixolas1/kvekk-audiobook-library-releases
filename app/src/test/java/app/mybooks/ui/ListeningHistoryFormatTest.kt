package app.mybooks.ui

import app.mybooks.data.AudioTrack
import app.mybooks.data.Book
import app.mybooks.playback.HistoryPosition
import app.mybooks.playback.AudioChapter
import app.mybooks.playback.ListeningEvent
import app.mybooks.playback.returnPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class ListeningHistoryFormatTest {
    @Test fun actionLabelsDescribeOnlyRecordedActions() {
        assertEquals("Moved playback", historyActionLabel("Seek"))
        assertEquals("Sleep timer ended", historyActionLabel("Stopped by sleep timer"))
        assertEquals("Returned to saved position", historyActionLabel("Restored from history"))
        assertEquals("Sleep timer started · 30m", historyActionLabel("Sleep timer started · 30m"))
        assertEquals("Unknown future action", historyActionLabel("Unknown future action"))
    }
    @Test fun longContinuousListenStaysTogetherAcrossMidnight() {
        val play = event(0, 0, null).copy(id = "play", action = "Started", occurredAt = at(oslo, 2026, 3, 9, 22))
        val pause = play.copy(id = "pause", action = "Paused", occurredAt = at(oslo, 2026, 3, 10, 2))
        val groups = historySessionGroups(listOf(pause, play), oslo)
        assertEquals(listOf(listOf("pause", "play")), groups.map { it.events.map(ListeningEvent::id) })
        assertEquals("Last night", historySessionHeading(groups.single().events.last().occurredAt, LocalDate.of(2026, 3, 10), oslo))
    }

    @Test fun recordedIdleGapSeparatesSessionsWithoutSortingClockChanges() {
        val play = event(0, 0, null).copy(id = "play", action = "Started", occurredAt = 100_000)
        val pause = play.copy(id = "pause", action = "Paused", occurredAt = 200_000)
        val resume = play.copy(id = "resume", action = "Resumed", occurredAt = 2_100_000)
        val seek = play.copy(id = "seek", action = "Seek", occurredAt = 100_000)
        val groups = historySessionGroups(listOf(seek, resume, pause, play), oslo)
        assertEquals(listOf(listOf("seek", "resume"), listOf("pause", "play")), groups.map { it.events.map(ListeningEvent::id) })
    }

    @Test fun earlyMorningAndOlderHeadingDoNotClaimTonight() {
        val today = LocalDate.of(2026, 3, 10)
        assertEquals("Early this morning", historySessionHeading(at(oslo, 2026, 3, 10, 2), today, oslo))
        assertEquals("This morning", historySessionHeading(at(oslo, 2026, 3, 10, 9), today, oslo))
        assertEquals("Yesterday before dawn", historySessionHeading(at(oslo, 2026, 3, 9, 2), today, oslo))
        org.junit.Assert.assertTrue(historySessionHeading(at(oslo, 2026, 3, 8, 9), today, oslo).contains("2026"))
    }

    @Test fun positionUsesChapterLocalTimeAndHonestFileFallback() {
        val chapters = listOf(AudioChapter("Chapter 4: Arrival", 0, 60_000, 180_000))
        assertEquals("Chapter 4 · 0:30", historyPositionLabel(HistoryPosition(0, 90_000, "Chapter 4: Arrival"), chapters))
        assertEquals("File 2 · file time 0:30", historyPositionLabel(HistoryPosition(1, 30_000), chapters))
    }
    private fun position(chapter: String, trackIndex: Int = 0) = HistoryPosition(trackIndex, 0, chapter)

    private fun book(vararg durations: Long) = Book(
        title = "Test",
        tracks = durations.mapIndexed { i, d -> AudioTrack(uri = "file:///t$i.mp3", name = "Track $i", durationMs = d) },
    )

    private fun event(trackIndex: Int, positionMs: Long, before: HistoryPosition?) = ListeningEvent(
        bookId = "b", action = "seek", trackIndex = trackIndex, positionMs = positionMs, chapter = "", before = before,
    )

    private fun delta(book: Book, fromTrack: Int, fromMs: Long, toTrack: Int, toMs: Long) =
        historySeekDelta(event(toTrack, toMs, HistoryPosition(fromTrack, fromMs)), book)

    // --- chapter labels ---

    @Test fun longChapterTitleCompactsToNumber() {
        assertEquals("Chapter 150", historyChapter(position("Chapter 150: The Long Road Home")))
        assertEquals("Chapter 150", historyChapter(position("chapter 150 - the long road")))
        assertEquals("Chapter 7", historyChapter(position("Ch. 7 — Arrival")))
        assertEquals("Chapter 12.5", historyChapter(position("Chapter 12.5: Interlude")))
    }

    @Test fun leadingNumericTitleBecomesChapter() {
        assertEquals("Chapter 12", historyChapter(position("12 - The Bridge")))
        assertEquals("Chapter 3", historyChapter(position("3. Storm")))
        assertEquals("Chapter 150", historyChapter(position("150")))
    }

    @Test fun unnumberedNamesArePreserved() {
        assertEquals("Prologue", historyChapter(position("Prologue")))
        assertEquals("Chapter One", historyChapter(position("Chapter One")))
        assertEquals("Opening Credits", historyChapter(position("  Opening Credits  ")))
        assertEquals("7th Heaven", historyChapter(position("7th Heaven")))
        assertEquals("2024 Memories", historyChapter(position("2024 Memories")))
    }

    @Test fun blankChapterFallsBackToFileNumber() {
        assertEquals("File 1", historyChapter(position("")))
        assertEquals("File 4", historyChapter(position("   ", trackIndex = 3)))
    }

    // --- seek deltas ---

    @Test fun deltaWithinTrackIsSigned() {
        val b = book(10_000, 20_000, 30_000)
        assertEquals(4_000L, delta(b, 1, 1_000, 1, 5_000))
        assertEquals(-4_000L, delta(b, 1, 5_000, 1, 1_000))
        assertEquals(0L, delta(b, 1, 5_000, 1, 5_000))
    }

    @Test fun deltaAcrossAdjacentTrackForward() {
        assertEquals(4_000L, delta(book(10_000, 20_000, 30_000), 0, 8_000, 1, 2_000))
    }

    @Test fun deltaAcrossMultipleTracksForwardAndBackward() {
        val b = book(10_000, 20_000, 30_000)
        assertEquals(27_000L, delta(b, 0, 8_000, 2, 5_000))
        assertEquals(-27_000L, delta(b, 2, 5_000, 0, 8_000))
        assertEquals(-4_000L, delta(b, 1, 2_000, 0, 8_000))
    }

    @Test fun unrelatedUnknownDurationsDoNotHideDelta() {
        val b = book(0, 1_000, 2_000, 0)
        assertEquals(1_500L, delta(b, 1, 200, 2, 700))
        assertEquals(-1_500L, delta(b, 2, 700, 1, 200))
        // The landing track (index 3, unknown) is not crossed: 2_000 - 100 + 100.
        assertEquals(2_000L, delta(b, 2, 100, 3, 100))
    }

    @Test fun crossedUnknownDurationYieldsNull() {
        val b = book(0, 1_000, 2_000, 0)
        assertNull(delta(b, 0, 0, 2, 0))
        assertNull(delta(b, 2, 0, 0, 0))
        assertNull(delta(b, 1, 0, 0, 0)) // backward over unknown track 0
        assertNull(delta(book(1_000, -1, 1_000), 0, 0, 2, 0))
    }

    @Test fun legacyEventWithoutBeforeYieldsNull() {
        assertNull(historySeekDelta(event(0, 5_000, before = null), book(10_000)))
    }

    @Test fun invalidTrackIndicesYieldNull() {
        val b = book(10_000, 20_000)
        assertNull(delta(b, -1, 0, 0, 0))
        assertNull(delta(b, 2, 0, 0, 0))
        assertNull(delta(b, 0, 0, 2, 0))
        assertNull(delta(b, 0, 0, -1, 0))
        assertNull(delta(book(), 0, 0, 0, 0))
    }

    // --- human delta labels ---

    @Test fun deltaLabelsAreHumanReadable() {
        assertEquals("+30s", historyDeltaLabel(30_000))
        assertEquals("−20s", historyDeltaLabel(-20_000))
        assertEquals("+1m 30s", historyDeltaLabel(90_000))
        assertEquals("+1h", historyDeltaLabel(3_600_000))
        assertEquals("+1m", historyDeltaLabel(60_000))
        assertEquals("−1h 1m 1s", historyDeltaLabel(-3_661_000))
        assertEquals("+1h 5s", historyDeltaLabel(3_605_000))
        assertEquals("0s", historyDeltaLabel(0))
    }

    @Test fun subsecondDeltasAreMarkedNotZero() {
        assertEquals("+<1s", historyDeltaLabel(999))
        assertEquals("−<1s", historyDeltaLabel(-500))
        assertEquals("+1s", historyDeltaLabel(1_999))
    }

    @Test fun returnLabelUsesLivePositionForBothDirectionsAndHere() {
        val chapters = listOf(AudioChapter("Chapter 145: Dawn", 0, 600_000, 900_000))
        val current = HistoryPosition(0, 675_000, "Chapter 145: Dawn")
        assertEquals(HistoryReturnLabel("Rewind 25s", HistoryReturnDirection.BACK),
            historyReturnLabel(HistoryPosition(0, 650_000, "Chapter 145: Dawn"), current, chapters))
        assertEquals(HistoryReturnLabel("Forward 1m 25s", HistoryReturnDirection.FORWARD),
            historyReturnLabel(HistoryPosition(0, 760_000, "Chapter 145: Dawn"), current, chapters))
        assertEquals(HistoryReturnLabel("Here", HistoryReturnDirection.HERE), historyReturnLabel(current, current, chapters))
    }

    @Test fun differentChapterShowsChapterLocalTimeEvenWithinSameFile() {
        val chapters = listOf(
            AudioChapter("Chapter 144: Earlier", 0, 0, 600_000),
            AudioChapter("Chapter 145: Dawn", 0, 600_000, 1_500_000),
        )
        assertEquals(HistoryReturnLabel("Chapter 145 · 12:35", HistoryReturnDirection.CHAPTER),
            historyReturnLabel(HistoryPosition(0, 1_355_000, "Chapter 145: Dawn"),
                HistoryPosition(0, 300_000, "Chapter 144: Earlier"), chapters))
        assertEquals(HistoryReturnLabel("Chapter 144 · 5:00", HistoryReturnDirection.CHAPTER),
            historyReturnLabel(HistoryPosition(0, 300_000, "Chapter 144: Earlier"),
                HistoryPosition(0, 1_355_000, "Chapter 145: Dawn"), chapters))
    }

    @Test fun differentTrackWithSameChapterTitleIsStillAChapterDestination() {
        val chapters = listOf(AudioChapter("Opening", 0, 0, null), AudioChapter("Opening", 1, 0, null))
        assertEquals(HistoryReturnLabel("Opening · 0:25", HistoryReturnDirection.CHAPTER),
            historyReturnLabel(HistoryPosition(1, 25_000, "Opening"), HistoryPosition(0, 25_000, "Opening"), chapters))
    }

    @Test fun unknownChapterBoundaryDoesNotClaimChapterLocalTime() {
        assertEquals(HistoryReturnLabel("Chapter 145 · file time 22:35", HistoryReturnDirection.CHAPTER),
            historyReturnLabel(HistoryPosition(0, 1_355_000, "Chapter 145"), HistoryPosition(0, 100_000, "Chapter 144"), emptyList()))
    }

    @Test fun naturalChapterTransitionsAreNotShownButDeliberateActionsAre() {
        assertEquals(false, historyVisibleEvent(event(0, 0, null).copy(action = "Chapter changed")))
        assertEquals(true, historyVisibleEvent(event(0, 0, null).copy(action = "Chapter selected")))
        assertEquals(true, historyVisibleEvent(event(0, 0, null).copy(action = "Restored from history")))
    }

    @Test fun seekAndRestoreButtonsDescribeTheirCapturedPreActionDestination() {
        val chapters = listOf(AudioChapter("Chapter 145", 0, 0, null))
        val before = HistoryPosition(0, 75_000, "Chapter 145")
        val seek = event(0, 100_000, before)
        val restore = seek.copy(action = "Restored from history", positionMs = 150_000,
            before = HistoryPosition(0, 100_000, "Chapter 145"))
        assertEquals(HistoryReturnLabel("Rewind 1m 15s", HistoryReturnDirection.BACK),
            historyReturnLabel(seek.returnPosition, HistoryPosition(0, 150_000, "Chapter 145"), chapters))
        assertEquals(HistoryReturnLabel("Rewind 50s", HistoryReturnDirection.BACK),
            historyReturnLabel(restore.returnPosition, HistoryPosition(0, 150_000, "Chapter 145"), chapters))
    }

    // --- date headings ---

    private val oslo = ZoneId.of("Europe/Oslo")
    private fun at(zone: ZoneId, y: Int, m: Int, d: Int, h: Int, min: Int = 0) =
        ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()

    @Test fun todayHasNoHeading() {
        val today = LocalDate.of(2026, 3, 10)
        assertNull(historyDateHeading(at(oslo, 2026, 3, 10, 9), null, today, oslo))
        assertNull(historyDateHeading(at(oslo, 2026, 3, 10, 9), at(oslo, 2026, 3, 10, 12), today, oslo))
    }

    @Test fun olderDayShowsHeadingOnceThenHidesOnRepeat() {
        val today = LocalDate.of(2026, 3, 10)
        val first = at(oslo, 2026, 3, 8, 20)
        val second = at(oslo, 2026, 3, 8, 9)
        val older = at(oslo, 2026, 3, 7, 22)
        assertEquals(LocalDate.of(2026, 3, 8), historyDateHeading(first, null, today, oslo))
        assertEquals(LocalDate.of(2026, 3, 8), historyDateHeading(first, at(oslo, 2026, 3, 10, 8), today, oslo))
        assertNull(historyDateHeading(second, first, today, oslo))
        assertEquals(LocalDate.of(2026, 3, 7), historyDateHeading(older, second, today, oslo))
    }

    @Test fun dayBoundaryFollowsExplicitZone() {
        // 00:30 on 10 March in Oslo is 23:30 on 9 March UTC.
        val instant = at(oslo, 2026, 3, 10, 0, 30)
        val today = LocalDate.of(2026, 3, 10)
        assertNull(historyDateHeading(instant, null, today, oslo))
        assertEquals(LocalDate.of(2026, 3, 9), historyDateHeading(instant, null, today, ZoneOffset.UTC))
        // Two events 40 minutes apart straddling Oslo midnight are different days.
        val late = at(oslo, 2026, 3, 8, 23, 50)
        val early = at(oslo, 2026, 3, 9, 0, 10)
        assertEquals(LocalDate.of(2026, 3, 9), historyDateHeading(early, null, today, oslo))
        assertEquals(LocalDate.of(2026, 3, 8), historyDateHeading(late, early, today, oslo))
    }
}
