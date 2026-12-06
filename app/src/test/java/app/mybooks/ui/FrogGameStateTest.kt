package app.mybooks.ui

import org.junit.Assert.*
import org.junit.Test

class FrogGameStateTest {
    private fun advance(game: FrogGameState, seconds: Float) { repeat((seconds * 120).toInt()) { game.advance(1f / 120) } }
    @Test fun firstLogHasBeginnerTapAndHoldTimingWindowsAt30And60Fps() {
        for (fps in listOf(30, 60)) for (high in listOf(false, true))
            for (lead in if (high) listOf(.10f, .20f, .30f) else listOf(.10f, .13f, .16f, .18f)) {
            val game = FrogGameState().apply { start() }
            var jumped = false
            var passed = false
            repeat(fps * 8) {
                val obstacle = game.obstacles.firstOrNull()
                if (!jumped && obstacle != null && (obstacle.x - .24f) / game.scrollSpeed <= lead) {
                    if (high) game.highHop() else game.shortHop()
                    jumped = true
                }
                if (passed) return@repeat
                game.advance(1f / fps)
                if (jumped && game.obstacles.firstOrNull()?.let { it.x + it.width < .15f } == true) passed = true
                if (passed) return@repeat
                assertEquals("first log fps=$fps high=$high lead=$lead", FrogRun.RUNNING, game.status)
            }
            assertTrue("first log should be cleared fps=$fps lead=$lead", passed)
        }
    }
    @Test fun mixedGeneratedHazardsRemainPassableAcrossSeedsAndFrameRates() {
        for (seed in listOf(1, 7, 42)) for (fps in listOf(30, 60)) {
            val game = FrogGameState(seed).apply { start() }
            val passed = mutableSetOf<Int>()
            val airbornePassed = mutableSetOf<Int>()
            repeat(fps * 65) {
                val next = game.obstacles.firstOrNull { it.x + it.width >= .15f }
                // Ground bodies need a hop; overhead bodies deliberately require the safe grounded lane.
                if (game.height == 0f && next != null && next.bottom == 0f &&
                    (next.x - .24f) / game.scrollSpeed <= .13f) game.shortHop()
                game.advance(1f / fps)
                game.obstacles.filter { it.x + it.width < .15f }.forEach {
                    passed += it.variant
                    if (it.bottom > 0f) airbornePassed += it.variant
                }
                assertEquals("seed=$seed fps=$fps passed=${passed.size}", FrogRun.RUNNING, game.status)
            }
            assertTrue("must clear a meaningful mixed sequence", passed.size >= 20)
            assertTrue("must actually pass overhead hazards seed=$seed fps=$fps", airbornePassed.isNotEmpty())
        }
    }
    @Test fun accelerationAndRewardsIncreaseContinuouslyWithoutAnEarlyPlateau() {
        val distances = listOf(0f, 3f, 12f, 36f, 120f)
        val speeds = distances.map(::frogScrollSpeed)
        assertEquals(.4f, speeds.first(), .00001f)
        assertEquals(.8f, frogScrollSpeed(12f), .00001f)
        speeds.zipWithNext().forEach { (before, after) -> assertTrue(after > before) }
        assertTrue(speeds.last() < 1.2f)
        assertEquals(listOf(1, 2, 3, 4), listOf(.599f, .6f, .8f, 1f).map(::frogFlyPoints))
    }
    @Test fun everyThresholdAddsItsHazardAndRetainsEarlierTypes() {
        val unlocks = listOf(10 to FrogHazard.FLYING, 20 to FrogHazard.APP_ICON,
            35 to FrogHazard.PLAYER_ICON, 50 to FrogHazard.LOGO, 65 to FrogHazard.BOOK,
            80 to FrogHazard.BOOK_COVER, 90 to FrogHazard.SOURCE_ICON)
        unlocks.forEach { (threshold, kind) ->
            assertFalse((0..30).map { frogHazardKind(threshold - 1, it) }.contains(kind))
            val unlocked = (0..30).map { frogHazardKind(threshold, it) }
            assertTrue(unlocked.contains(kind))
            assertTrue(unlocked.contains(FrogHazard.LOG))
            assertTrue(unlocked.contains(FrogHazard.MUSHROOM))
            assertTrue((0..30).map { frogHazardKind(threshold + 2, it) }.contains(kind))
        }
    }
    @Test fun mixedTierHazardsHavePositiveSafeRoutesAtEachPace() {
        for (fps in listOf(30, 60)) for (speed in listOf(.4f, .8f, 1.19f)) for (index in 0..17) {
            val game = FrogGameState().apply { start() }
            val generated = frogEncounter(100, index, speed)
            var encounter = generated.map { it.copy(x = it.x - generated.first().x + .24f + speed * .30f) }
            var jumped = false
            repeat(fps) {
                val first = encounter.first()
                if (first.bottom == 0f && !jumped && (first.x - .24f) / speed <= .13f) {
                    game.shortHop(); jumped = true
                }
                game.advance(1f / fps)
                encounter = encounter.map { it.copy(x = it.x - speed / fps) }
                encounter.forEach { obstacle ->
                    assertFalse("kind=${obstacle.kind} count=${encounter.size} speed=$speed fps=$fps", obstacle.hitsFrog(game.height))
                }
            }
            assertTrue(encounter.last().let { it.x + it.width < .15f })
        }
    }
    @Test fun wideningAndClustersUnlockWithoutClosingTheGroundJumpEnvelope() {
        assertEquals(1, frogEncounter(24, 0, .8f).size)
        assertEquals(.085f, frogEncounter(24, 0, .8f).single().width, .00001f)
        assertTrue(frogEncounter(25, 0, .8f).single().width > .085f)
        assertEquals(2, frogEncounter(50, 0, .8f).size)
        assertEquals(3, frogEncounter(100, 0, .8f).size)
        for (score in listOf(25, 50, 100, 150)) for (speed in listOf(.4f, .6f, .8f, 1.19f)) for (index in 0..44) {
            val encounter = frogEncounter(score, index, speed)
            if (encounter.first().bottom > 0f) {
                assertEquals(1, encounter.size)
                assertEquals(frogObstacle(score, index).width, encounter.single().width, 0f)
            } else {
                assertTrue(encounter.all { it.bottom == 0f })
                val totalWidth = encounter.last().let { it.x + it.width } - encounter.first().x
                assertTrue((totalWidth + .09f) / speed <= .46001f)
                encounter.zipWithNext().forEach { (left, right) ->
                    assertTrue(right.x - (left.x + left.width) >= .01999f)
                }
            }
        }
    }
    @Test fun airborneBoundsAllowGroundedPassageButCatchAnIntersectingHop() {
        val air = frogObstacle(10, 2).copy(x = .18f)
        assertTrue(air.bottom - .12f >= .04f)
        assertFalse(air.hitsFrog(0f))
        assertTrue(air.hitsFrog(.18f))
        assertFalse(air.hitsFrog(.30f))
        assertFalse(air.copy(x = .3f).hitsFrog(.18f))
        assertTrue(frogObstacle(0, 0).copy(x = .18f).hitsFrog(0f))
    }
    @Test fun arenaTapStartsAndJumpsThenRetriesAfterCollision() {
        val game = FrogGameState()
        game.arenaHop(false)
        game.advance(.03f)
        assertEquals(FrogRun.RUNNING, game.status)
        assertTrue(game.height > 0f)
        repeat(2400) { game.advance(1f / 120) }
        assertEquals(FrogRun.ENDED, game.status)
        game.arenaHop(false)
        assertEquals(FrogRun.RUNNING, game.status)
        assertEquals(0, game.score)
        assertTrue(game.obstacles.isEmpty())
        game.advance(.03f)
        assertTrue(game.height > 0f)
    }
    @Test fun arenaActivationResumesOnlyAfterExplicitAction() {
        val game = FrogGameState().apply { arenaHop(true); advance(.05f); pause() }
        val distance = game.distance
        game.advance(2f)
        assertEquals(distance, game.distance, 0f)
        game.arenaHop(false)
        assertEquals(FrogRun.RUNNING, game.status)
        game.advance(.03f)
        assertTrue(game.distance > distance)
    }

    @Test fun holdProducesHigherHopAndRepeatedPressCannotDoubleJump() {
        val short = FrogGameState().apply { start(); shortHop() }
        val high = FrogGameState().apply { start(); press() }
        advance(short, .2f); advance(high, .2f)
        assertTrue(high.height > short.height)
        val velocity = high.velocity
        high.press()
        assertEquals(velocity, high.velocity, 0f)
    }
    @Test fun semanticHighHopReleasesAndCanBeRepeated() {
        val game = FrogGameState().apply { start(); highHop() }
        advance(game, 1f)
        assertEquals(0f, game.height, 0f)
        game.highHop()
        game.advance(.03f)
        assertTrue(game.height > 0f)
    }
    @Test fun pauseStopsWorldAndRequiresResume() {
        val game = FrogGameState().apply { start(); press(); advance(.03f); pause() }
        val height = game.height; val distance = game.distance
        game.advance(10f)
        assertEquals(FrogRun.PAUSED, game.status)
        assertEquals(height, game.height, 0f)
        assertEquals(distance, game.distance, 0f)
        game.resume(); game.advance(.03f)
        assertTrue(game.distance > distance)
    }
    @Test fun frameStallIsCapped() {
        val stalled = FrogGameState().apply { start(); advance(5f) }
        val normal = FrogGameState().apply { start(); advance(.05f) }
        assertEquals(normal.distance, stalled.distance, .00001f)
    }
    @Test fun collisionEndsRunAndRestartClearsWorld() {
        val game = FrogGameState().apply { start() }
        repeat(2400) { game.advance(1f / 120) }
        assertEquals(FrogRun.ENDED, game.status)
        game.start()
        assertEquals(FrogRun.RUNNING, game.status)
        assertEquals(0, game.score)
        assertTrue(game.obstacles.isEmpty())
        assertTrue(game.flies.isEmpty())
        assertEquals(0f, game.height, 0f)
    }
    @Test fun aFlyScoresOnlyOnce() {
        val game = FrogGameState().apply { start() }
        // Later flies may already have spawned while the first approaches the frog.
        while (game.status == FrogRun.RUNNING && (game.flies.firstOrNull()?.x ?: Float.MAX_VALUE) > .29f) {
            game.advance(1f / 120)
        }
        assertEquals(FrogRun.RUNNING, game.status)
        val reward = game.flies.first().points
        game.highHop()
        repeat(90) { if (game.score == 0) game.advance(1f / 120) }
        assertEquals(reward, game.score)
        assertTrue(game.flies.any { it.caught })
        val capture = requireNotNull(game.capture)
        assertTrue(capture.remaining in .19f.. .20f)
        game.pause()
        game.advance(1f)
        assertEquals(capture, game.capture)
        game.resume()
        advance(game, .25f)
        assertNull(game.capture)
        assertEquals(reward, game.score)
        game.start()
        assertNull(game.capture)
        assertEquals(0f, game.elapsed, 0f)
    }
    @Test fun flyBobIsBoundedAndReducedMotionKeepsExactBaseHeight() {
        val fly = FrogFly(.5f, .16f)
        val heights = (0..120).map { frogFlyHeight(fly, it / 60f, true) }
        assertTrue(heights.max() - heights.min() > .01f)
        heights.forEach { assertTrue(kotlin.math.abs(it - fly.height) <= .00701f) }
        (0..120).forEach { assertEquals(fly.height, frogFlyHeight(fly, it / 60f, false), 0f) }
    }
    @Test fun fliesSpawnBeforeObstaclesAndAreReachable() {
        val game = FrogGameState().apply { start() }
        advance(game, 1.8f)
        assertEquals(1, game.flies.size)
        assertTrue(game.flies.single().x < game.obstacles.single().x)
        assertTrue(game.flies.single().height in .15f.. .28f)
    }
}
