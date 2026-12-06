package app.mybooks.downloads

import org.junit.Assert.*
import org.junit.Test

class TransferProgressTest {

    @Test fun libbyKeepsCompletedMilestonesAndLabelsOnlyTheCurrentStepEta() {
        val record = JobRecord("id", "Book", "libby:card:book", TransferKind.LIBBY, 0).apply {
            state = TransferStates.DOWNLOADING; downloadedBytes = 1000; totalBytes = 1000
        }
        assertEquals(.25f, record.toJob().pipelineProgress)
        record.state = TransferStates.PROCESSING
        assertFalse(record.toJob().progressKnown)
        assertEquals(.25f, record.toJob().pipelineProgress)
        record.preparation = AudioPreparationProgress(AudioPreparationStep.JOINING, 50, 100)
        record.detail = AudioPreparationStep.JOINING.label
        record.estimatedRemainingSeconds = 30
        assertEquals(.375f, record.toJob().pipelineProgress)
        assertEquals("2/4 · Joining audio parts", record.toJob().pipelineStepLabel())
        assertEquals("50% · About 30 sec left in this step", record.toJob().progressSummary())
        record.preparation = AudioPreparationProgress(AudioPreparationStep.VERIFYING, 0, 100)
        assertEquals(.5f, record.toJob().pipelineProgress)
        record.state = TransferStates.PUBLISHING
        assertEquals(.75f, record.toJob().pipelineProgress)
        record.state = TransferStates.READY
        assertEquals(1f, record.toJob().pipelineProgress)
    }

    @Test fun httpSetStartupWaitsForActualBytesEvenWithKnownMetadataTotal() {
        val record = JobRecord("id", "Book", "librofm:book", TransferKind.HTTP_SET, 0)
        listOf(TransferStates.QUEUED, TransferStates.RESOLVING, TransferStates.DOWNLOADING).forEach { state ->
            record.state = state; record.totalBytes = 1000
            assertTrue(record.toJob().isStartingTransfer())
            assertFalse(record.toJob().progressKnown)
            assertNull(record.toJob().progressSummary())
        }
        record.downloadedBytes = 250
        assertFalse(record.toJob().isStartingTransfer())
        assertTrue(record.toJob().progressKnown)
        assertEquals(.25f, record.toJob().progress)
        record.totalBytes = 0
        assertFalse(record.toJob().isStartingTransfer())
        assertFalse(record.toJob().progressKnown)
        record.state = TransferStates.READY
        assertTrue(record.toJob().progressKnown)
        assertEquals(1f, record.toJob().progress)
    }
    @Test fun resumedBytesAreABaselineNotNewWork() {
        var now = 0L
        val estimator = RemainingTimeEstimator { now }
        assertNull(estimator.update(500, 1000))
        now = 1000
        assertNull(estimator.update(600, 1000))
        now = 2000
        assertEquals(3L, estimator.update(700, 1000))
        estimator.reset()
        now = 120_000 // paused time must not count
        assertNull(estimator.update(700, 1000))
        now += 2000
        assertEquals(4L, estimator.update(800, 1000))
    }

    @Test fun recentRateReplacesOldRateAndIncludesStalls() {
        var now = 0L
        val estimator = RemainingTimeEstimator { now }
        estimator.update(0, 10_000)
        for (second in 1..20) {
            now = second * 1000L
            estimator.update(second * 100L, 10_000)
        }
        now += 5000
        assertEquals(120L, estimator.update(2000, 10_000))
        for (second in 1..20) {
            now += 1000
            estimator.update(2000 + second * 200L, 10_000)
        }
        assertEquals(20L, estimator.update(6000, 10_000))
    }

    @Test fun unknownTotalRollbackAndCompletionNeverInventAnEstimate() {
        var now = 0L
        val estimator = RemainingTimeEstimator { now }
        estimator.update(0, -1)
        now = 2000
        assertNull(estimator.update(200, -1))
        assertNull(estimator.update(0, 1000)) // server discarded range and restarted
        now = 4000
        assertEquals(8L, estimator.update(200, 1000))
        now = 10_000
        assertNull(estimator.update(1000, 1000))
        assertNull(estimator.update(1100, 1000))
    }

    @Test fun processingUsesMediaProgressInsteadOfCompletedDownloadBytes() {
        val record = JobRecord("id", "Book", "audible:book", TransferKind.AAXC, 0).apply {
            state = TransferStates.PROCESSING
            downloadedBytes = 1000; totalBytes = 1000
        }
        assertFalse(record.toJob().progressKnown)
        assertEquals(0f, record.toJob().progress)
        record.preparation = AudioPreparationProgress(AudioPreparationStep.VERIFYING, 2500, 10_000)
        record.estimatedRemainingSeconds = 61
        assertEquals(.25f, record.toJob().progress)
        assertEquals("25% · Total time: estimating… · About 2 min left in this step", record.toJob().progressSummary())
        record.state = TransferStates.PAUSED
        assertNull(record.toJob().estimatedRemainingSeconds)
        assertNull(record.toJob().progressSummary())
        val restored = JobRecord.fromJson(record.toJson())
        assertNull(restored.estimatedRemainingSeconds)
        assertNull(restored.preparation)
    }

    @Test fun audibleMilestonesDoNotReportReadyAfterDownloadOrDecode() {
        val record = JobRecord("id", "Book", "audible:book", TransferKind.AAXC, 0).apply {
            state = TransferStates.DOWNLOADING; downloadedBytes = 1000; totalBytes = 1000
        }
        assertEquals("1/4 · Download", record.toJob().pipelineStepLabel())
        assertEquals(.25f, record.toJob().pipelineProgress)
        record.state = TransferStates.PROCESSING
        record.preparation = AudioPreparationProgress(AudioPreparationStep.CONVERTING, 0, 100)
        assertEquals("2/4 · Prepare audio", record.toJob().pipelineStepLabel())
        record.preparation = AudioPreparationProgress(AudioPreparationStep.VERIFYING, 100, 100)
        assertEquals("3/4 · Check audio", record.toJob().pipelineStepLabel())
        assertEquals(.75f, record.toJob().pipelineProgress)
        record.state = TransferStates.PUBLISHING
        assertFalse(record.toJob().progressKnown) // downloaded bytes are not saved bytes
        record.savingTotalBytes = 1000; record.savingBytes = 1000
        assertEquals("4/4 · Save to library", record.toJob().pipelineStepLabel())
        assertTrue(record.toJob().pipelineProgress < 1f) // read-back and library attachment remain
        record.state = TransferStates.READY
        assertEquals(1f, record.toJob().pipelineProgress)
    }

    @Test fun audibleTotalNeverMasqueradesAsDownloadEta() {
        val job = TransferJob("id", "Book", "audible:book", TransferKind.AAXC, TransferStates.DOWNLOADING,
            progress = .5f, progressKnown = true, estimatedRemainingSeconds = 20)
        assertEquals("50% · Total time: estimating… · About 20 sec left in this step", job.progressSummary())
        assertEquals("50% · About 3 min total remaining", job.copy(estimatedTotalRemainingSeconds = 180).progressSummary())
    }

    @Test fun learnedTotalRequiresEveryFuturePhaseAndIncludesFullSaving() {
        val directory = java.nio.file.Files.createTempDirectory("pipeline-test").toFile()
        try {
            val file = java.io.File(directory, "timing.json")
            val timing = PipelineTiming(file)
            assertNull(timing.remaining(1, 1000, 10, 0))
            timing.record(2, 1000, 20_000)
            timing.record(3, 1000, 30_000)
            assertNull(timing.remaining(1, 1000, 10, 0))
            timing.record(4, 1000, 40_000)
            assertEquals(100L, timing.remaining(1, 1000, 10, 0))
            assertEquals(75L, timing.remaining(2, 1000, 5, 0))
            assertEquals(45L, timing.remaining(3, 1000, 5, 0))
            assertEquals(30L, timing.remaining(4, 1000, null, 10_000))
            timing.save()
            assertEquals(100L, PipelineTiming(file).remaining(1, 1000, 10, 0))
            assertNull(timing.remaining(1, 0, 10, 0))
            assertNull(timing.remaining(2, 1000, null, 0))
        } finally { directory.deleteRecursively() }
    }

    @Test fun unknownProgressAndFinishingHaveHonestLabels() {
        val job = TransferJob("id", "Book", "https://example.org/book", TransferKind.HTTP, TransferStates.DOWNLOADING)
        assertEquals("Estimating time…", job.progressSummary())
        assertEquals("100% · Finishing this step…", job.copy(progress = 1f, progressKnown = true).progressSummary())
        assertEquals("50% · About 25 sec left", job.copy(progress = .5f, progressKnown = true, estimatedRemainingSeconds = 23).progressSummary())
        assertEquals("50% · About 2 hr 0 min left", job.copy(progress = .5f, progressKnown = true, estimatedRemainingSeconds = 7190).progressSummary())
    }
    @Test fun audibleUnknownTimingShowsOnePlaceholderAcrossActivePhases() {
        val job = TransferJob("id", "Book", "audible:book", TransferKind.AAXC, TransferStates.DOWNLOADING)
        listOf(TransferStates.DOWNLOADING, TransferStates.PROCESSING, TransferStates.PUBLISHING).forEach { state ->
            assertEquals("Total time: estimating…", job.copy(state = state).progressSummary())
            assertEquals("25% · Total time: estimating…",
                job.copy(state = state, progress = .25f, progressKnown = true).progressSummary())
        }
    }

    @Test fun audibleUnknownTotalKeepsMeasuredStepAndFinishingInformation() {
        val job = TransferJob("id", "Book", "audible:book", TransferKind.AAXC, TransferStates.PUBLISHING,
            progress = .5f, progressKnown = true, estimatedRemainingSeconds = 20)
        assertEquals("50% · Total time: estimating… · About 20 sec left copying; verification follows", job.progressSummary())
        assertEquals("100% · Total time: estimating… · Finishing this step…",
            job.copy(progress = 1f, estimatedRemainingSeconds = null).progressSummary())
        assertEquals("50% · About 1 min total remaining",
            job.copy(estimatedTotalRemainingSeconds = 60, estimatedRemainingSeconds = null).progressSummary())
    }

}
