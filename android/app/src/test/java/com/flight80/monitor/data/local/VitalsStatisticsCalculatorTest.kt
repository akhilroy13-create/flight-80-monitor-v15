package com.flight80.monitor.data.local

import com.flight80.monitor.vision.ocr.OcrValidationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VitalsStatisticsCalculatorTest {

    @Test
    fun computesStatsStrictlyOnValidatedSamplesWithoutZeroingOrInterpolatingGaps() {
        val t0 = 1_000_000L
        val samples = listOf(
            // Continuous 4s segment: 98, 88 (below 90 limit)
            VitalsSampleRecord(timestampEpochMs = t0 + 0_000L, spo2 = 98, pulse = 120),
            VitalsSampleRecord(timestampEpochMs = t0 + 2_000L, spo2 = 88, pulse = 130),
            VitalsSampleRecord(timestampEpochMs = t0 + 4_000L, spo2 = 88, pulse = 140),
            // Missing / invalid sample explicitly rejected (even if someone put 0 in raw struct)
            VitalsSampleRecord(
                timestampEpochMs = t0 + 5_000L,
                spo2 = 0,
                pulse = 0,
                spo2Status = OcrValidationStatus.INVALID_REJECTED,
                pulseStatus = OcrValidationStatus.PAUSED_TRACKING_LOST,
            ),
            // Large 30-minute outage gap (MUST NOT fabricate threshold breach duration or interpolate values!)
            VitalsSampleRecord(timestampEpochMs = t0 + 1_800_000L, spo2 = 97, pulse = 126),
        )

        val stats = VitalsStatisticsCalculator.compute(
            samples = samples,
            rangeStartMs = t0,
            rangeEndMs = t0 + 1_810_000L,
            spo2BelowLimit = 90,
            pulseLowBelowLimit = 60,
            pulseHighAboveLimit = 180,
        )

        // Only 4 genuine validated samples; invalid "0" row never included!
        assertEquals(4, stats.spo2Summary.validSampleCount)
        assertEquals(88, stats.spo2Summary.min)
        assertEquals(98, stats.spo2Summary.max)
        assertEquals((98 + 88 + 88 + 97) / 4.0, stats.spo2Summary.average!!, 0.01)

        // Low SpO2 continuous exposure is strictly bounded (~4s) — does NOT stretch across 30-minute gap
        assertTrue((stats.spo2Summary.secondsBelowThreshold ?: 999L) <= 6L)

        // Coverage across ~30min window with ~8s of valid readings is honest (< 1%)
        assertTrue(stats.spo2Summary.coveragePercent > 0.0 && stats.spo2Summary.coveragePercent < 2.0)

        // When no thresholds are set, out-of-limit durations remain null ("Threshold not set")
        val noLimitStats = VitalsStatisticsCalculator.compute(
            samples = samples,
            rangeStartMs = t0,
            rangeEndMs = t0 + 1_810_000L,
        )
        assertNull(noLimitStats.spo2Summary.secondsBelowThreshold)
        assertNull(noLimitStats.pulseSummary.secondsAboveThreshold)
    }

    @Test
    fun inMemoryHistoryRepositoryQueriesPrunesAndClearsCleanly() {
        val repo = InMemoryVitalsHistoryRepository()
        // Invalid sample rejected before storing
        repo.recordSample(
            VitalsSampleRecord(
                timestampEpochMs = 1_000L,
                spo2 = 0,
                pulse = null,
                spo2Status = OcrValidationStatus.INVALID_REJECTED,
            ),
        )
        assertEquals(0, repo.totalCount())

        repo.recordSample(VitalsSampleRecord(timestampEpochMs = 10_000L, spo2 = 96, pulse = 128))
        repo.recordSample(VitalsSampleRecord(timestampEpochMs = 20_000L, spo2 = 95, pulse = 132))
        repo.recordSample(VitalsSampleRecord(timestampEpochMs = 30_000L, spo2 = 97, pulse = 130))

        assertEquals(2, repo.queryRange(15_000L, 35_000L).size)
        assertEquals(1, repo.pruneOlderThan(15_000L))
        assertEquals(2, repo.totalCount())
        repo.clearAll()
        assertEquals(0, repo.totalCount())
    }
}
