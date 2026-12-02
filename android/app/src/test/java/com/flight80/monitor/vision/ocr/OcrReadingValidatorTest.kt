package com.flight80.monitor.vision.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrReadingValidatorTest {

    @Test
    fun spo2AcceptsZeroToHundredOnlyAndRejectsAboveHundred() {
        assertEquals(ParsedOcrMetric.Valid(0), OcrReadingParser.parseSpo2("0%"))
        assertEquals(ParsedOcrMetric.Valid(98), OcrReadingParser.parseSpo2("SpO2 98%"))
        assertEquals(ParsedOcrMetric.Valid(100), OcrReadingParser.parseSpo2("100"))

        val overHundred = OcrReadingParser.parseSpo2("101")
        assertTrue(overHundred is ParsedOcrMetric.Rejected)
        assertEquals("101", (overHundred as ParsedOcrMetric.Rejected).rawToken)

        val wayOver = OcrReadingParser.parseSpo2("SpO2 185%")
        assertTrue(wayOver is ParsedOcrMetric.Rejected)
        assertEquals("185", (wayOver as ParsedOcrMetric.Rejected).rawToken)

        val negative = OcrReadingParser.parseSpo2("-5")
        assertTrue(negative is ParsedOcrMetric.Rejected)
    }

    @Test
    fun pulseAcceptsOneTwoAndThreeDigitValuesWithoutTruncation() {
        assertEquals(ParsedOcrMetric.Valid(8), OcrReadingParser.parsePulse("PR 8"))
        assertEquals(ParsedOcrMetric.Valid(76), OcrReadingParser.parsePulse("76 bpm"))
        assertEquals(ParsedOcrMetric.Valid(142), OcrReadingParser.parsePulse("PR 142 bpm"))
        assertEquals(ParsedOcrMetric.Valid(215), OcrReadingParser.parsePulse("215"))
        assertEquals(ParsedOcrMetric.Valid(999), OcrReadingParser.parsePulse("999"))

        val fourDigits = OcrReadingParser.parsePulse("1234")
        assertTrue(fourDigits is ParsedOcrMetric.Rejected)
        assertEquals("1234", (fourDigits as ParsedOcrMetric.Rejected).rawToken)
    }

    @Test
    fun consecutiveFrameValidationRequiresConsistentFramesBeforePromoting() {
        val validator = ConsecutiveFrameValidator(
            label = "SpO2",
            unit = "%",
            requiredConsecutiveFrames = 2,
            maxStepDelta = 3,
        )

        val first = validator.submit(OcrReadingParser.parseSpo2("97%"), timestampMs = 1_000L)
        assertEquals(OcrValidationStatus.CONFIRMING, first.validationStatus)
        assertNull(first.validatedValue)

        val second = validator.submit(OcrReadingParser.parseSpo2("98%"), timestampMs = 2_000L)
        assertEquals(OcrValidationStatus.VALIDATED, second.validationStatus)
        assertEquals(98, second.validatedValue)

        // An out-of-range >100 glitch does not overwrite validated reading and flags rejection
        val rejected = validator.submit(OcrReadingParser.parseSpo2("140"), timestampMs = 3_000L)
        assertEquals(OcrValidationStatus.INVALID_REJECTED, rejected.validationStatus)
        assertEquals("140", rejected.lastRejectedToken)
        assertEquals(98, rejected.validatedValue)
    }

    @Test
    fun threeDigitPulseValidatesIntactAcrossConsecutiveFrames() {
        val validator = ConsecutiveFrameValidator(
            label = "Pulse",
            unit = "bpm",
            requiredConsecutiveFrames = 2,
            maxStepDelta = 8,
        )

        val frame1 = validator.submit(OcrReadingParser.parsePulse("148"), timestampMs = 1_000L)
        assertEquals(OcrValidationStatus.CONFIRMING, frame1.validationStatus)

        val frame2 = validator.submit(OcrReadingParser.parsePulse("150 bpm"), timestampMs = 2_000L)
        assertEquals(OcrValidationStatus.VALIDATED, frame2.validationStatus)
        assertEquals(150, frame2.validatedValue)
        assertEquals("150", frame2.displayValue)
    }
}
