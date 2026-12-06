package app.mybooks.playback

import org.junit.Assert.*
import org.junit.Test

class AudioReadinessTest {
    private fun sample(head: Long = 100, position: Long = 230_000, baselineHead: Long = 100, baselinePosition: Long? = 230_000) =
        AudioOutputSample(2, baselineHead, head, baselinePosition, position, 1000)
    @Test fun readyPlayingStandaloneClockCannotReleaseStationaryAudioHead() {
        assertFalse(audioOutputAdvanced(sample(), 230_000, 233_000, 1000, 1f))
    }
    @Test fun headMovementWithoutCorrectedPresentationAdvanceStillWaits() {
        assertFalse(audioOutputAdvanced(sample(head = 500), 230_000, 230_000, 1000, 1f))
    }
    @Test fun phantomPlayerLeadWaitsForActualClockCorrection() {
        val output = sample(head = 500, position = 230_010)
        assertFalse(audioOutputAdvanced(output, 230_000, 233_000, 1000, 1f))
        assertTrue(audioOutputAdvanced(output, 230_000, 230_020, 1000, 1f))
    }
    @Test fun everyResumeRequiresFreshMovementEvenOnSameRetainedTrack() {
        assertTrue(audioOutputAdvanced(sample(head = 500, position = 230_010), 230_000, 230_010, 1000, 1f))
        val resumed = sample(head = 500, position = 230_010, baselineHead = 500, baselinePosition = 230_010)
        assertFalse(audioOutputAdvanced(resumed, 230_010, 230_010, 1000, 1f))
        assertTrue(audioOutputAdvanced(resumed.copy(head = 900, positionMs = 230_020), 230_010, 230_020, 1000, 1f))
    }
    @Test fun speedAndSampleTransitToleranceDoNotAcceptThreeSecondLead() {
        val output = sample(head = 200, position = 230_100)
        assertTrue(audioOutputAdvanced(output, 230_000, 230_300, 1050, 2f))
        assertFalse(audioOutputAdvanced(output, 230_000, 233_000, 1050, 2f))
    }
    @Test fun headCounterWrapWorksButFlushResetDoesNotPretendToAdvance() {
        assertTrue(audioOutputAdvanced(sample(head = 8, position = 230_020, baselineHead = 0xffff_fff0L), 230_000, 230_020, 1000, 1f))
        assertFalse(audioOutputAdvanced(sample(head = 0, position = 230_020, baselineHead = 1000), 230_000, 230_020, 1000, 1f))
    }
    @Test fun oldSamplesCannotReleaseAfterSeekFlushOrTrackReplacement() {
        val output = sample(head = 500, position = 230_010)
        assertTrue(audioOutputReady(output, 1, 2, 230_000, 230_010, 1000, 1f))
        assertFalse(audioOutputReady(output, 3, 3, 230_000, 230_010, 1000, 1f))
        assertFalse(audioOutputReady(output, 1, 3, 230_000, 230_010, 1000, 1f))
        assertTrue(audioOutputReady(output.copy(epoch = 3), 3, 3, 230_000, 230_010, 1000, 1f))
    }

    @Test fun rendererOffsetIsRemovedBeforeComparingBookPositions() {
        assertEquals(230_000L, audioMediaPositionMs(1_000_230_000_000L, 1_000_000_000_000L))
        assertEquals(10L, audioMediaPositionMs(1_000_400_010_000L, 1_000_400_000_000L))
    }

    @Test fun queuedNextStreamOffsetCannotReinterpretOrRetireCurrentPlayhead() {
        val clock = AudioMediaPositions()
        val first = 1_000_000_000_000L
        clock.streamOffset(first)
        assertEquals(817L, clock.positionMs(first + 817_000))
        clock.streamOffset(first + 4_000_000) // Decoder read-ahead, while the first file is audible.
        assertEquals(3_900L, clock.positionMs(first + 3_900_000))
        assertEquals(12L, clock.positionMs(first + 4_012_000))
        assertNull(clock.positionMs(first + 3_999_000)) // Old media epoch is retired only once reached.
    }

    @Test fun duplicateOffsetsAndPauseRetainMappingWhileSeekCanStartEarlierMediaAgain() {
        val clock = AudioMediaPositions()
        val first = 1_000_000_000_000L
        clock.streamOffset(first)
        assertEquals(100L, clock.positionMs(first + 100_000))
        clock.streamOffset(first + 4_000_000)
        clock.streamOffset(first + 4_000_000)
        assertEquals(500L, clock.positionMs(first + 500_000))
        clock.flushed()
        assertEquals(600L, clock.positionMs(first + 600_000))
        clock.streamOffset(first + 4_000_000)
        assertEquals(20L, clock.positionMs(first + 4_020_000))
        clock.flushed()
        clock.streamOffset(first)
        assertEquals(500L, clock.positionMs(first + 500_000))
    }

}
