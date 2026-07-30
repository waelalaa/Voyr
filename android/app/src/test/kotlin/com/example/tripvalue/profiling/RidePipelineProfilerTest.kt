package com.example.tripvalue.profiling

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RidePipelineProfilerTest {

    @Before
    fun setUp() {
        RidePipelineProfiler.resetForTests()
    }

    @Test
    fun beginRideSession_preservesExistingTimingsWhenKeyUpdates() {
        RidePipelineProfiler.beginRideSession("first_seen")
        RidePipelineProfiler.addStageDuration(RidePipelineProfiler.Stage.OCR, 42L)
        RidePipelineProfiler.beginRideSession("128.5-2.1-17.3")

        assertEquals(42L, RidePipelineProfiler.stageMsSnapshotForTests()[RidePipelineProfiler.Stage.OCR])
    }

    @Test
    fun measure_recordsAtLeastOneMillisecondForFastWork() {
        RidePipelineProfiler.beginRideSession("test")
        RidePipelineProfiler.measure(RidePipelineProfiler.Stage.VALIDATION) { Unit }

        assertEquals(1L, RidePipelineProfiler.stageMsSnapshotForTests()[RidePipelineProfiler.Stage.VALIDATION])
    }

    @Test
    fun measuredSum_matchesAddedStages() {
        RidePipelineProfiler.beginRideSession("test")
        RidePipelineProfiler.addStageDuration(RidePipelineProfiler.Stage.RIDE_PARSING, 12L)
        RidePipelineProfiler.addStageDuration(RidePipelineProfiler.Stage.VALIDATION, 8L)
        RidePipelineProfiler.addStageDuration(RidePipelineProfiler.Stage.NOTIFICATION_BUILD, 5L)

        assertEquals(25L, RidePipelineProfiler.measuredSumMsForTests())
        assertTrue(RidePipelineProfiler.totalLatencyMsForTests() >= 1L)
    }

    @Test
    fun addStageDuration_createsSessionWhenMissing() {
        RidePipelineProfiler.addStageDuration(RidePipelineProfiler.Stage.OCR, 17L)

        assertEquals(17L, RidePipelineProfiler.stageMsSnapshotForTests()[RidePipelineProfiler.Stage.OCR])
    }

    @Test
    fun recordRideDetectionToParseStart_recordsOnce() {
        RidePipelineProfiler.markOfferFirstSeen(
            android.os.SystemClock.elapsedRealtime() - 50L
        )
        RidePipelineProfiler.beginRideSession("detection")
        RidePipelineProfiler.recordRideDetectionToParseStart()
        RidePipelineProfiler.recordRideDetectionToParseStart()

        val detectionMs =
            RidePipelineProfiler.stageMsSnapshotForTests()[RidePipelineProfiler.Stage.RIDE_DETECTION]
        assertTrue((detectionMs ?: 0L) >= 1L)
    }
}
