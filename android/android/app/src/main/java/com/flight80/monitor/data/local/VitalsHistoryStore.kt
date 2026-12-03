package com.flight80.monitor.data.local

import com.flight80.monitor.alerts.VitalMetric
import com.flight80.monitor.vision.ocr.OcrValidationStatus
import kotlin.math.max
import kotlin.math.min

enum class HistoryTimeRangePreset(val label: String, val durationMs: Long?) {
    ONE_HOUR("1h", 1L * 60L * 60L * 1000L),
    SIX_HOURS("6h", 6L * 60L * 60L * 1000L),
    TWELVE_HOURS("12h", 12L * 60L * 60L * 1000L),
    TWENTY_FOUR_HOURS("24h", 24L * 60L * 60L * 1000L),
    SEVEN_DAYS("7d", 7L * 24L * 60L * 60L * 1000L),
    CUSTOM("Custom", null),
}

data class VitalsSampleRecord(
    val id: Long = 0L,
    val timestampEpochMs: Long,
    val spo2: Int?,
    val pulse: Int?,
    val spo2Status: OcrValidationStatus = if (spo2 != null) OcrValidationStatus.VALIDATED else OcrValidationStatus.NO_DIGITS,
    val pulseStatus: OcrValidationStatus = if (pulse != null) OcrValidationStatus.VALIDATED else OcrValidationStatus.NO_DIGITS,
    val source: String = "flight80_ocr",
    val trackingConfidence: Float = 1f,
) {
    val validSpo2: Int?
        get() = if (spo2Status == OcrValidationStatus.VALIDATED && spo2 != null && spo2 in 1..100) spo2 else null

    val validPulse: Int?
        get() = if (pulseStatus == OcrValidationStatus.VALIDATED && pulse != null && pulse in 20..350) pulse else null
}

data class VitalsMetricSummary(
    val metric: VitalMetric,
    val validSampleCount: Int,
    val average: Double?,
    val min: Int?,
    val max: Int?,
    val coveragePercent: Double,
    val secondsBelowThreshold: Long?,
    val secondsAboveThreshold: Long?,
)

data class VitalsHistoryStatistics(
    val rangeStartMs: Long,
    val rangeEndMs: Long,
    val totalStoredSamplesInWindow: Int,
    val spo2Summary: VitalsMetricSummary,
    val pulseSummary: VitalsMetricSummary,
    val samples: List<VitalsSampleRecord>,
)

interface VitalsHistoryRepository {
    fun recordSample(sample: VitalsSampleRecord): Boolean
    fun queryRange(startMs: Long, endMs: Long, maxSamples: Int = 2000): List<VitalsSampleRecord>
    fun pruneOlderThan(cutoffEpochMs: Long): Int
    fun clearAll(): Int
    fun totalCount(): Int
}

class InMemoryVitalsHistoryRepository : VitalsHistoryRepository {
    private var nextId = 1L
    private val rows = mutableListOf<VitalsSampleRecord>()

    @Synchronized
    override fun recordSample(sample: VitalsSampleRecord): Boolean {
        if (sample.validSpo2 == null && sample.validPulse == null) return false
        rows.add(sample.copy(id = nextId++))
        return true
    }

    @Synchronized
    override fun queryRange(startMs: Long, endMs: Long, maxSamples: Int): List<VitalsSampleRecord> {
        val filtered = rows.filter { it.timestampEpochMs in startMs..endMs }
            .sortedBy { it.timestampEpochMs }
        return if (filtered.size <= maxSamples) filtered else filtered.takeLast(maxSamples)
    }

    @Synchronized
    override fun pruneOlderThan(cutoffEpochMs: Long): Int {
        val before = rows.size
        rows.removeAll { it.timestampEpochMs < cutoffEpochMs }
        return before - rows.size
    }

    @Synchronized
    override fun clearAll(): Int {
        val count = rows.size
        rows.clear()
        return count
    }

    @Synchronized
    override fun totalCount(): Int = rows.size
}

/**
 * Pure-Kotlin vitals statistics calculator.
 * - Includes ONLY genuinely fresh validated samples.
 * - NEVER converts missing/stale/invalid readings to zero or interpolates gaps.
 * - Counts threshold exposure time strictly across continuous valid intervals (gap <= maxSampleContinuityMs).
 */
object VitalsStatisticsCalculator {
    const val DEFAULT_MAX_CONTINUITY_GAP_MS = 10_000L
    const val DEFAULT_SAMPLE_WEIGHT_MS = 2_000L

    fun compute(
        samples: List<VitalsSampleRecord>,
        rangeStartMs: Long,
        rangeEndMs: Long,
        spo2BelowLimit: Int? = null,
        pulseLowBelowLimit: Int? = null,
        pulseHighAboveLimit: Int? = null,
        maxContinuityGapMs: Long = DEFAULT_MAX_CONTINUITY_GAP_MS,
    ): VitalsHistoryStatistics {
        val safeStart = min(rangeStartMs, rangeEndMs)
        val safeEnd = max(rangeStartMs, rangeEndMs)
        val windowDurationMs = (safeEnd - safeStart).coerceAtLeast(1L)

        val ordered = samples
            .filter { it.timestampEpochMs in safeStart..safeEnd }
            .sortedBy { it.timestampEpochMs }

        val spo2Summary = computeMetricSummary(
            metric = VitalMetric.SPO2,
            timedValues = ordered.mapNotNull { s -> s.validSpo2?.let { s.timestampEpochMs to it } },
            windowDurationMs = windowDurationMs,
            belowLimit = spo2BelowLimit,
            aboveLimit = null,
            maxContinuityGapMs = maxContinuityGapMs,
        )

        val pulseSummary = computeMetricSummary(
            metric = VitalMetric.PULSE,
            timedValues = ordered.mapNotNull { s -> s.validPulse?.let { s.timestampEpochMs to it } },
            windowDurationMs = windowDurationMs,
            belowLimit = pulseLowBelowLimit,
            aboveLimit = pulseHighAboveLimit,
            maxContinuityGapMs = maxContinuityGapMs,
        )

        return VitalsHistoryStatistics(
            rangeStartMs = safeStart,
            rangeEndMs = safeEnd,
            totalStoredSamplesInWindow = ordered.size,
            spo2Summary = spo2Summary,
            pulseSummary = pulseSummary,
            samples = ordered,
        )
    }

    private fun computeMetricSummary(
        metric: VitalMetric,
        timedValues: List<Pair<Long, Int>>,
        windowDurationMs: Long,
        belowLimit: Int?,
        aboveLimit: Int?,
        maxContinuityGapMs: Long,
    ): VitalsMetricSummary {
        if (timedValues.isEmpty()) {
            return VitalsMetricSummary(
                metric = metric,
                validSampleCount = 0,
                average = null,
                min = null,
                max = null,
                coveragePercent = 0.0,
                secondsBelowThreshold = belowLimit?.let { 0L },
                secondsAboveThreshold = aboveLimit?.let { 0L },
            )
        }

        var sum = 0L
        var minVal = Int.MAX_VALUE
        var maxVal = Int.MIN_VALUE
        var coveredMs = 0L
        var belowMs = 0L
        var aboveMs = 0L

        for (i in timedValues.indices) {
            val (ts, v) = timedValues[i]
            sum += v
            if (v < minVal) minVal = v
            if (v > maxVal) maxVal = v

            val sliceMs = if (i + 1 < timedValues.size) {
                val delta = (timedValues[i + 1].first - ts).coerceAtLeast(0L)
                if (delta <= maxContinuityGapMs) delta else DEFAULT_SAMPLE_WEIGHT_MS
            } else {
                DEFAULT_SAMPLE_WEIGHT_MS
            }
            coveredMs += sliceMs
            if (belowLimit != null && v < belowLimit) {
                belowMs += sliceMs
            }
            if (aboveLimit != null && v > aboveLimit) {
                aboveMs += sliceMs
            }
        }

        val coverage = ((coveredMs.toDouble() / windowDurationMs.toDouble()) * 100.0)
            .coerceIn(0.0, 100.0)

        return VitalsMetricSummary(
            metric = metric,
            validSampleCount = timedValues.size,
            average = sum.toDouble() / timedValues.size.toDouble(),
            min = minVal,
            max = maxVal,
            coveragePercent = coverage,
            secondsBelowThreshold = belowLimit?.let { belowMs / 1000L },
            secondsAboveThreshold = aboveLimit?.let { aboveMs / 1000L },
        )
    }
}
