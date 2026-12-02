package com.flight80.monitor.calibration

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationPersistenceTest {

    @Test
    fun codecRoundTripsNormalizedCoordinatesAndTimestamps() {
        val input = CalibrationConfig(
            babyRegion = NormalizedRect(0.12f, 0.18f, 0.48f, 0.74f),
            oximeterRegion = NormalizedRect(0.56f, 0.22f, 0.91f, 0.78f),
            spo2SubRegion = NormalizedRect(0.05f, 0.08f, 0.95f, 0.48f),
            pulseSubRegion = NormalizedRect(0.05f, 0.52f, 0.95f, 0.92f),
            isCalibrated = true,
            updatedAtEpochMs = 1_733_137_000_000L,
        )

        val encoded = CalibrationCodec.encode(input)
        val decoded = CalibrationCodec.decode(encoded)

        assertTrue(decoded.isCalibrated)
        assertEquals(input.updatedAtEpochMs, decoded.updatedAtEpochMs)
        assertEquals(input.babyRegion.left, decoded.babyRegion.left, 0.0001f)
        assertEquals(input.babyRegion.bottom, decoded.babyRegion.bottom, 0.0001f)
        assertEquals(input.oximeterRegion.right, decoded.oximeterRegion.right, 0.0001f)
        assertEquals(input.spo2SubRegion.bottom, decoded.spo2SubRegion.bottom, 0.0001f)
        assertEquals(input.pulseSubRegion.top, decoded.pulseSubRegion.top, 0.0001f)
    }

    @Test
    fun codecClampsOutOfBoundsRegionsAndFallsBackOnCorruptPayload() {
        val outOfBounds = CalibrationConfig(
            babyRegion = NormalizedRect(-0.5f, -0.2f, 1.4f, 1.8f),
            oximeterRegion = NormalizedRect(0.95f, 0.95f, 0.96f, 0.96f),
            isCalibrated = true,
        )
        val decoded = CalibrationCodec.decode(CalibrationCodec.encode(outOfBounds))

        assertTrue(decoded.babyRegion.left >= 0f)
        assertTrue(decoded.babyRegion.right <= 1f)
        assertTrue(decoded.oximeterRegion.width >= NormalizedRect.MIN_REGION_SIZE - 0.0001f)

        val corrupt = CalibrationCodec.decode("invalid|payload|NaN")
        assertFalse(corrupt.isCalibrated)
    }

    @Test
    fun storePersistsAndResetsCalibrationLocally() = runBlocking {
        val store = InMemoryCalibrationStore()
        assertFalse(store.calibrationFlow.first().isCalibrated)

        val custom = CalibrationConfig(
            babyRegion = NormalizedRect(0.05f, 0.10f, 0.45f, 0.65f),
            oximeterRegion = NormalizedRect(0.55f, 0.25f, 0.90f, 0.80f),
            updatedAtEpochMs = 42_000L,
        )
        store.save(custom)

        val saved = store.calibrationFlow.first()
        assertTrue(saved.isCalibrated)
        assertEquals(0.05f, saved.babyRegion.left, 0.0001f)
        assertEquals(0.90f, saved.oximeterRegion.right, 0.0001f)

        // Verify separate SpO2 and Pulse detection sub-regions stay disjoint vertically
        val spo2InFrame = saved.oximeterRegion.resolveSubRegion(saved.spo2SubRegion)
        val pulseInFrame = saved.oximeterRegion.resolveSubRegion(saved.pulseSubRegion)
        assertTrue(spo2InFrame.bottom <= pulseInFrame.top + 0.001f)

        store.reset()
        assertFalse(store.calibrationFlow.first().isCalibrated)
    }
}
