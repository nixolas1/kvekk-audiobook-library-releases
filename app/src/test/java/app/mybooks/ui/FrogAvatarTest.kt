package app.mybooks.ui

import app.mybooks.data.*
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class FrogAvatarTest {
    private val all = FrogReward.entries.toSet()
    private val starter = emptySet<FrogReward>()

    @Test fun independentlyStackedLayersRoundTripAndBadOrLockedFieldsFailClosed() {
        val look = listOf(FrogChoice.SPECKLED, FrogChoice.MINT, FrogChoice.WINK,
            FrogChoice.BEANIE, FrogChoice.ROUND, FrogChoice.BOWTIE).fold(FrogAvatar.original) { frog, choice ->
            frog.selecting(choice)
        }
        assertEquals("v1|speckled|mint|wink|beanie|round|bowtie", look.stored())
        assertEquals(look, FrogAvatar.restore(look.stored(), starter))
        assertEquals(FrogAvatar.original, FrogAvatar.restore(null, all))
        assertEquals(FrogAvatar.original, FrogAvatar.restore("v2|speckled|mint|wink|beanie|round|bowtie", all))
        assertEquals(FrogAvatar.original, FrogAvatar.restore("v1|pond|mint", all))
        val safe = FrogAvatar.restore("v1|starry|mint|wrong|crown|beanie|bowtie", starter)
        assertEquals("v1|pond|mint|happy|nohat|noglasses|bowtie", safe.stored())
        val preview = look.selecting(FrogChoice.CROWN)
        assertFalse(preview.isAvailable(starter))
        assertTrue(preview.isAvailable(setOf(FrogReward.STREAK_60)))
        assertEquals(FrogChoice.BEANIE, look[FrogPart.HAT])
    }

    @Test fun everyCategoryHasFreeOptionsAndEachRewardUnlocksOneDistinctChoice() {
        for (part in FrogPart.entries) {
            assertTrue(part.choices.count { it.available(starter) } >= 3)
            assertTrue(FrogAvatar.original[part].available(starter))
        }
        assertEquals(33, FrogChoice.entries.count { it.available(starter) })
        assertEquals(18, all.size)
        all.forEach { reward ->
            val choice = FrogChoice.entries.single { it.reward == reward }
            val look = FrogAvatar.original.selecting(choice)
            assertFalse(look.isAvailable(all - reward))
            assertEquals(look, FrogAvatar.restore(look.stored(), setOf(reward)))
            assertEquals(FrogAvatar.original, FrogAvatar.restore(look.stored(), all - reward))
        }
        val rng = Random(42)
        for (earned in listOf(starter, setOf(FrogReward.STREAK_2, FrogReward.FIRST_LIST), all)) {
            var look = FrogAvatar.original
            repeat(200) {
                val next = look.randomized(earned, rng)
                assertNotEquals(look, next)
                assertTrue(next.isAvailable(earned))
                assertEquals(next, FrogAvatar.restore(next.stored(), earned))
                look = next
            }
        }
    }

    @Test fun localMinutesBridgeYesterdayButNeverFillAGapOrDoubleCountADay() {
        val today = LocalDate.of(2027, 1, 1)
        val tally = FrogListeningTally()
        tally.add("2026-12-30", 60_000)
        tally.add("2026-12-31", 59_999)
        tally.add("not-a-day", 600_000)
        assertEquals(FrogStreak(0, false), tally.progress.streak(today))
        tally.add("2026-12-31", 1)
        assertEquals(FrogStreak(2, false), tally.progress.streak(today))
        tally.add(today.toString(), 21_000)
        tally.add(today.toString(), 39_000)
        tally.add(today.toString(), 60_000)
        assertEquals(FrogStreak(3, true), tally.progress.streak(today))
        assertEquals(FrogStreak(3, false), tally.progress.streak(today.plusDays(1)))
        assertEquals(FrogStreak(0, false), tally.progress.streak(today.plusDays(2)))
        tally.add("2027-01-03", 60_000)
        assertEquals(FrogStreak(1, true), tally.progress.streak(today.plusDays(2)))
        assertEquals(3, tally.progress.bestRun)
        tally.add("2027-01-02", 60_000)
        assertEquals(5, tally.progress.bestRun)
    }

    @Test fun capturedCalendarDaysAcrossSpringAndFallDstHaveNoTwentyFourHourAssumption() {
        val zone = ZoneId.of("Europe/Oslo")
        for ((day, expectedHours) in listOf(LocalDate.of(2026, 3, 29) to 23L, LocalDate.of(2026, 10, 25) to 25L)) {
            val start = day.atStartOfDay(zone).toInstant()
            val end = day.plusDays(1).atStartOfDay(zone).toInstant()
            assertEquals(expectedHours, Duration.between(start, end).toHours())
            val slices = splitListeningDays(start.minusSeconds(60).toEpochMilli(), 120_000, zone) +
                splitListeningDays(end.toEpochMilli(), 60_000, zone)
            val progress = FrogListeningTally(ListeningActivityState(days = slices)).progress
            assertEquals(FrogStreak(3, true), progress.streak(day.plusDays(1)))
            assertEquals(3, progress.minutes)
        }
    }

    @Test fun lateDaysJoinLongRunsAndCalendarLimitsNeverOverflow() {
        val start = LocalDate.of(2025, 1, 1)
        val tally = FrogListeningTally()
        (0..364).filterNot { it == 180 }.shuffled(Random(11)).forEach {
            tally.add(start.plusDays(it.toLong()).toString(), 60_000)
        }
        val earlier = tally.progress
        assertEquals(184, earlier.bestRun)
        tally.add(start.plusDays(180).toString(), 60_000)
        assertEquals(365, tally.progress.bestRun)
        assertEquals(FrogStreak(184, true), earlier.streak(start.plusDays(364)))
        assertEquals(FrogStreak(365, true), tally.progress.streak(start.plusDays(364)))
        val edge = FrogListeningTally()
        assertEquals(FrogStreak(0, false), edge.progress.streak(LocalDate.MIN))
        edge.add(LocalDate.MIN.toString(), 60_000)
        edge.add(LocalDate.MAX.toString(), 60_000)
        assertEquals(FrogStreak(1, true), edge.progress.streak(LocalDate.MIN))
        assertEquals(FrogStreak(1, true), edge.progress.streak(LocalDate.MAX))
    }

    @Test fun exactMilestonesAndRetainedDataOnlyCountDistinctPlaybackFinishes() {
        val completions = listOf("manual" to "A", "seek" to "B", "playback" to "C",
            "playback" to "C", "playback" to "").map { (kind, key) -> ListeningCompletion(key, "2026-01-01", kind) }
        val tally = FrogListeningTally(ListeningActivityState(completions = completions))
        assertEquals(1, tally.progress.books)
        assertEquals(setOf(FrogReward.BOOK_1), tally.progress.unlocked())
        val first = LocalDate.of(2026, 1, 1)
        for (day in 1..60) {
            tally.add(first.plusDays(day.toLong()).toString(), 60_000)
            for (reward in all.filter { it.goal == FrogGoal.STREAK || it.goal == FrogGoal.MINUTES }) {
                assertEquals(day >= reward.target, reward in tally.progress.unlocked())
            }
        }
        assertNull(tally.progress.nextStreak(starter))
        assertEquals(FrogReward.STREAK_3, FrogProgress().nextStreak(setOf(FrogReward.STREAK_2)))
        val time = FrogListeningTally()
        time.add("2026-01-01", 299_999)
        assertFalse(FrogReward.MINUTES_5 in time.progress.unlocked())
        time.add("2026-01-01", 1)
        assertTrue(FrogReward.MINUTES_5 in time.progress.unlocked())
        assertTrue(time.progress.unlocked().all { it.goal == FrogGoal.MINUTES })
        for (reward in all.filter { it.goal == FrogGoal.BOOKS || it.goal == FrogGoal.MINUTES }) {
            fun eligible(value: Int) = reward in FrogProgress(minutes = value, books = value).unlocked()
            assertFalse(eligible(reward.target - 1))
            assertTrue(eligible(reward.target))
        }
    }

    @Test fun onlyExplicitSafeSourceTransitionsCount() {
        assertFalse(earnsSourceReward("audible", wasEnabled = true, isEnabled = true))
        assertFalse(earnsSourceReward("audible", wasEnabled = true, isEnabled = false))
        for (id in listOf("audiobookbay", "soulseek", "unknown", "third.party")) {
            assertFalse(earnsSourceReward(id, wasEnabled = false, isEnabled = true))
        }
        for (id in listOf("org.archive.librivox", "org.librivox.official", "audiobookdb", "audible", "kobo", "no.deichman.libby")) {
            assertTrue(earnsSourceReward(id, wasEnabled = false, isEnabled = true))
        }
    }
}
