package com.flight80.monitor.vision.ocr

import kotlin.math.abs

enum class OcrValidationStatus(val label: String) {
    IDLE("Waiting for stream"),
    CONFIRMING("Confirming reading"),
    VALIDATED("Validated"),
    INVALID_REJECTED("Out-of-range rejected"),
    NO_DIGITS("No digits detected"),
    PAUSED_TRACKING_LOST("Paused — recalibration needed"),
    DISABLED("Disabled"),
}

data class MetricReadingState(
    val label: String,
    val validatedValue: Int? = null,
    val unit: String,
    val validationStatus: OcrValidationStatus = OcrValidationStatus.IDLE,
    val consecutiveMatches: Int = 0,
    val requiredMatches: Int = ConsecutiveFrameValidator.DEFAULT_REQUIRED_FRAMES,
    val lastCandidateValue: Int? = null,
    val lastRejectedToken: String? = null,
    val updatedAtEpochMs: Long = 0L,
) {
    val displayValue: String
        get() = validatedValue?.toString() ?: "--"
}

data class OcrSnapshot(
    val spo2: MetricReadingState = MetricReadingState(label = "SpO2", unit = "%"),
    val pulse: MetricReadingState = MetricReadingState(label = "Pulse", unit = "bpm"),
    val spo2TextObserved: Boolean = false,
    val pulseTextObserved: Boolean = false,
    val calibrationError: String? = null,
) {
    val overallStatusLabel: String
        get() = when {
            calibrationError != null ->
                "Calibration error"

            spo2.validationStatus == OcrValidationStatus.PAUSED_TRACKING_LOST ||
                pulse.validationStatus == OcrValidationStatus.PAUSED_TRACKING_LOST ->
                "Paused — recalibration needed"

            spo2.validationStatus == OcrValidationStatus.DISABLED &&
                pulse.validationStatus == OcrValidationStatus.DISABLED ->
                "OCR sensors disabled"

            spo2.validationStatus == OcrValidationStatus.VALIDATED &&
                pulse.validationStatus == OcrValidationStatus.VALIDATED ->
                "SpO2 & Pulse validated"

            spo2.validationStatus == OcrValidationStatus.VALIDATED ||
                pulse.validationStatus == OcrValidationStatus.VALIDATED ->
                "Partially validated"

            spo2.validationStatus == OcrValidationStatus.CONFIRMING ||
                pulse.validationStatus == OcrValidationStatus.CONFIRMING ->
                "Confirming consecutive frames"

            spo2.validationStatus == OcrValidationStatus.INVALID_REJECTED ||
                pulse.validationStatus == OcrValidationStatus.INVALID_REJECTED ->
                "Rejected out-of-range reading"

            spo2.validationStatus == OcrValidationStatus.NO_DIGITS &&
                pulse.validationStatus == OcrValidationStatus.NO_DIGITS ->
                "No readable digits"

            else -> "Waiting for readings"
        }
}

sealed interface ParsedOcrMetric {
    data class Valid(val value: Int) : ParsedOcrMetric
    data class Rejected(val rawToken: String, val reason: String) : ParsedOcrMetric
    data object Empty : ParsedOcrMetric
}

object OcrReadingParser {
    private val spo2NoiseRegex = Regex("""(?i)\bspo2\b|sp02|%""")
    private val pulseNoiseRegex = Regex("""(?i)\b(?:pr|hr|bpm|pulse)\b|/min""")
    private val integerTokenRegex = Regex("""-?\d+""")

    /**
     * Parses SpO2 from the dedicated SpO2 region.
     * Accepts integers 0..100 only and strictly rejects values > 100 or negative values.
     */
    fun parseSpo2(rawText: String): ParsedOcrMetric {
        if (rawText.isBlank()) return ParsedOcrMetric.Empty
        val cleaned = spo2NoiseRegex.replace(rawText, " ")
        val tokens = integerTokenRegex.findAll(cleaned).map { it.value }.toList()
        if (tokens.isEmpty()) return ParsedOcrMetric.Empty

        var firstRejected: ParsedOcrMetric.Rejected? = null
        for (token in tokens) {
            val numeric = token.toIntOrNull()
            if (numeric == null) {
                if (firstRejected == null) {
                    firstRejected = ParsedOcrMetric.Rejected(token, "Non-integer SpO2 token")
                }
                continue
            }
            if (numeric in 0..100) {
                return ParsedOcrMetric.Valid(numeric)
            }
            if (firstRejected == null) {
                firstRejected = ParsedOcrMetric.Rejected(
                    rawToken = token,
                    reason = "SpO2 must be 0..100 (rejected $token)",
                )
            }
        }
        return firstRejected ?: ParsedOcrMetric.Empty
    }

    /**
     * Parses Pulse from the dedicated Pulse region.
     * Accepts 1-, 2-, and 3-digit integer values (0..999) and never truncates 3-digit readings.
     */
    fun parsePulse(rawText: String): ParsedOcrMetric {
        if (rawText.isBlank()) return ParsedOcrMetric.Empty
        val cleaned = pulseNoiseRegex.replace(rawText, " ")
        val tokens = integerTokenRegex.findAll(cleaned).map { it.value }.toList()
        if (tokens.isEmpty()) return ParsedOcrMetric.Empty

        var firstRejected: ParsedOcrMetric.Rejected? = null
        for (token in tokens) {
            val isNegative = token.startsWith("-")
            if (isNegative) {
                if (firstRejected == null) {
                    firstRejected = ParsedOcrMetric.Rejected(token, "Negative pulse rejected")
                }
                continue
            }
            if (token.length in 1..3) {
                val numeric = token.toIntOrNull()
                if (numeric != null && numeric in 0..999) {
                    return ParsedOcrMetric.Valid(numeric)
                }
            } else if (firstRejected == null) {
                firstRejected = ParsedOcrMetric.Rejected(
                    rawToken = token,
                    reason = "Pulse must be 1 to 3 digits (rejected $token)",
                )
            }
        }
        return firstRejected ?: ParsedOcrMetric.Empty
    }
}

/**
 * Requires consecutive consistent frames before promoting an OCR candidate to a validated reading,
 * preventing transient single-frame OCR misreads from appearing on the monitoring dashboard.
 */
class ConsecutiveFrameValidator(
    private val label: String,
    private val unit: String,
    private val requiredConsecutiveFrames: Int = DEFAULT_REQUIRED_FRAMES,
    private val maxStepDelta: Int,
) {
    private var lastCandidate: Int? = null
    private var matchCount: Int = 0
    private var validatedValue: Int? = null
    private var lastValidatedAtMs: Long = 0L

    fun submit(parsed: ParsedOcrMetric, timestampMs: Long): MetricReadingState {
        return when (parsed) {
            is ParsedOcrMetric.Valid -> {
                val prev = lastCandidate
                if (prev != null && abs(parsed.value - prev) <= maxStepDelta) {
                    matchCount = (matchCount + 1).coerceAtMost(requiredConsecutiveFrames)
                } else {
                    matchCount = 1
                }
                lastCandidate = parsed.value

                if (matchCount >= requiredConsecutiveFrames) {
                    validatedValue = parsed.value
                    lastValidatedAtMs = timestampMs
                    MetricReadingState(
                        label = label,
                        validatedValue = validatedValue,
                        unit = unit,
                        validationStatus = OcrValidationStatus.VALIDATED,
                        consecutiveMatches = matchCount,
                        requiredMatches = requiredConsecutiveFrames,
                        lastCandidateValue = parsed.value,
                        updatedAtEpochMs = lastValidatedAtMs,
                    )
                } else {
                    MetricReadingState(
                        label = label,
                        validatedValue = validatedValue,
                        unit = unit,
                        validationStatus = OcrValidationStatus.CONFIRMING,
                        consecutiveMatches = matchCount,
                        requiredMatches = requiredConsecutiveFrames,
                        lastCandidateValue = parsed.value,
                        updatedAtEpochMs = lastValidatedAtMs,
                    )
                }
            }

            is ParsedOcrMetric.Rejected -> {
                matchCount = 0
                lastCandidate = null
                MetricReadingState(
                    label = label,
                    validatedValue = validatedValue,
                    unit = unit,
                    validationStatus = OcrValidationStatus.INVALID_REJECTED,
                    consecutiveMatches = 0,
                    requiredMatches = requiredConsecutiveFrames,
                    lastRejectedToken = parsed.rawToken,
                    updatedAtEpochMs = lastValidatedAtMs,
                )
            }

            ParsedOcrMetric.Empty -> {
                matchCount = 0
                lastCandidate = null
                MetricReadingState(
                    label = label,
                    validatedValue = validatedValue,
                    unit = unit,
                    validationStatus = OcrValidationStatus.NO_DIGITS,
                    consecutiveMatches = 0,
                    requiredMatches = requiredConsecutiveFrames,
                    updatedAtEpochMs = lastValidatedAtMs,
                )
            }
        }
    }

    fun markTrackingLost(): MetricReadingState {
        matchCount = 0
        lastCandidate = null
        return MetricReadingState(
            label = label,
            validatedValue = null,
            unit = unit,
            validationStatus = OcrValidationStatus.PAUSED_TRACKING_LOST,
            consecutiveMatches = 0,
            requiredMatches = requiredConsecutiveFrames,
            updatedAtEpochMs = 0L,
        )
    }

    fun markDisabled(): MetricReadingState {
        lastCandidate = null
        matchCount = 0
        validatedValue = null
        lastValidatedAtMs = 0L
        return MetricReadingState(
            label = label,
            validatedValue = null,
            unit = unit,
            validationStatus = OcrValidationStatus.DISABLED,
            consecutiveMatches = 0,
            requiredMatches = requiredConsecutiveFrames,
            updatedAtEpochMs = 0L,
        )
    }

    fun reset(): MetricReadingState {
        lastCandidate = null
        matchCount = 0
        validatedValue = null
        lastValidatedAtMs = 0L
        return MetricReadingState(
            label = label,
            validatedValue = null,
            unit = unit,
            validationStatus = OcrValidationStatus.IDLE,
            consecutiveMatches = 0,
            requiredMatches = requiredConsecutiveFrames,
            updatedAtEpochMs = 0L,
        )
    }

    companion object {
        const val DEFAULT_REQUIRED_FRAMES = 2
    }
}
