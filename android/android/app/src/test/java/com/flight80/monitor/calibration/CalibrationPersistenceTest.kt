package com.flight80.monitor.calibration

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    @Test
    fun storeAndCodecSaveAndRestoreIndependentRotationAnglesAndRegionIds() = runBlocking {
        val store = InMemoryCalibrationStore()
        val config = CalibrationConfig(
            baby = NormalizedRegion(CalibrationTarget.BABY.regionId, 0.28f, 0.48f, 0.34f, 0.46f, rotationDegrees = 17f),
            oximeter = NormalizedRegion(CalibrationTarget.OXIMETER.regionId, 0.72f, 0.50f, 0.26f, 0.30f, rotationDegrees = 90f),
            spo2 = NormalizedRegion(CalibrationTarget.SPO2.regionId, 0.68f, 0.44f, 0.14f, 0.14f, rotationDegrees = 180f),
            pulse = NormalizedRegion(CalibrationTarget.PULSE.regionId, 0.78f, 0.58f, 0.12f, 0.16f, rotationDegrees = 270f),
            displayLayoutMode = DisplayLayoutMode.CUSTOM,
            isCalibrated = true,
            updatedAtEpochMs = 99_500L,
        )

        store.save(config)
        val restored = store.calibrationFlow.first()

        assertTrue(restored.isCalibrated)
        assertEquals(DisplayLayoutMode.CUSTOM, restored.displayLayoutMode)
        assertEquals(CalibrationTarget.BABY.regionId, restored.baby.regionId)
        assertEquals(17f, restored.baby.rotationDegrees, 0.001f)
        assertEquals(90f, restored.oximeter.rotationDegrees, 0.001f)
        assertEquals(180f, restored.spo2.rotationDegrees, 0.001f)
        assertEquals(270f, restored.pulse.rotationDegrees, 0.001f)
        assertEquals(0.68f, restored.spo2.centerX, 0.001f)
        assertEquals(0.78f, restored.pulse.centerX, 0.001f)
    }

    @Test
    fun migratesLegacyV1CalibrationWithoutResettingUserRegions() {
        val legacyPayload = CalibrationCodec.encodeLegacyV1(
            babyRegion = NormalizedRect(0.10f, 0.16f, 0.46f, 0.72f),
            oximeterRegion = NormalizedRect(0.58f, 0.22f, 0.90f, 0.78f),
            spo2SubRegion = NormalizedRect(0.06f, 0.08f, 0.94f, 0.48f),
            pulseSubRegion = NormalizedRect(0.06f, 0.52f, 0.94f, 0.92f),
            isCalibrated = true,
            updatedAtEpochMs = 1_750_000_000L,
        )

        val migrated = CalibrationCodec.decode(legacyPayload)

        assertTrue(migrated.isCalibrated)
        assertEquals(1_750_000_000L, migrated.updatedAtEpochMs)
        assertEquals(0.28f, migrated.baby.centerX, 0.001f)
        assertEquals(0.44f, migrated.baby.centerY, 0.001f)
        assertEquals(0f, migrated.baby.rotationDegrees, 0.001f)
        assertEquals(0.74f, migrated.oximeter.centerX, 0.001f)
        assertEquals(0.50f, migrated.oximeter.centerY, 0.001f)
        assertTrue(migrated.spo2.centerY < migrated.pulse.centerY)
        assertEquals(DisplayLayoutMode.VERTICAL, migrated.displayLayoutMode)
    }

    @Test
    fun horizontalAndVerticalLayoutsArrangeSpo2AndPulseAndAllowIndependentAdjustments() {
        val base = CalibrationConfig(
            baby = CalibrationConfig.DEFAULT_BABY,
            oximeter = NormalizedRegion(
                regionId = CalibrationTarget.OXIMETER.regionId,
                centerX = 0.72f,
                centerY = 0.50f,
                width = 0.34f,
                height = 0.36f,
                rotationDegrees = 0f,
            ),
            isCalibrated = true,
        )

        // Horizontal: SpO2 left, Pulse right (side by side)
        val horizontal = base.withLayoutOrientation(DisplayLayoutMode.HORIZONTAL)
        assertEquals(DisplayLayoutMode.HORIZONTAL, horizontal.displayLayoutMode)
        assertTrue(horizontal.spo2.centerX < horizontal.pulse.centerX)
        assertEquals(horizontal.spo2.centerY, horizontal.pulse.centerY, 0.001f)

        // Vertical: SpO2 above Pulse
        val vertical = horizontal.withLayoutOrientation(DisplayLayoutMode.VERTICAL)
        assertEquals(DisplayLayoutMode.VERTICAL, vertical.displayLayoutMode)
        assertTrue(vertical.spo2.centerY < vertical.pulse.centerY)
        assertEquals(vertical.spo2.centerX, vertical.pulse.centerX, 0.001f)

        // Independent positioning & rotation of Pulse does not alter SpO2 or Oximeter
        val movedPulse = vertical.pulse.copy(
            centerX = 0.25f,
            centerY = 0.80f,
            rotationDegrees = 35f,
        )
        val custom = vertical
            .withRegion(CalibrationTarget.PULSE, movedPulse)
            .withLayoutOrientation(DisplayLayoutMode.CUSTOM)

        assertEquals(DisplayLayoutMode.CUSTOM, custom.displayLayoutMode)
        assertEquals(0.25f, custom.pulse.centerX, 0.001f)
        assertEquals(35f, custom.pulse.rotationDegrees, 0.001f)
        assertNotEquals(custom.spo2.rotationDegrees, custom.pulse.rotationDegrees)
        assertEquals(vertical.spo2, custom.spo2)
        assertEquals(vertical.oximeter, custom.oximeter)
    }

    @Test
    fun firstRunDefaultCalibrationUsesHorizontalLayoutWithSpo2LeftAndPulseRight() = runBlocking {
        val store = InMemoryCalibrationStore()
        val firstRun = store.calibrationFlow.first()

        assertFalse(firstRun.isCalibrated)
        assertEquals(DisplayLayoutMode.HORIZONTAL, firstRun.displayLayoutMode)
        assertTrue(firstRun.spo2.centerX < firstRun.pulse.centerX)
        assertEquals(firstRun.spo2.centerY, firstRun.pulse.centerY, 0.001f)
        assertEquals(firstRun.oximeter.rotationDegrees, firstRun.spo2.rotationDegrees, 0.001f)
        assertEquals(firstRun.oximeter.rotationDegrees, firstRun.pulse.rotationDegrees, 0.001f)

        val decodedBlank = CalibrationCodec.decode(null)
        assertEquals(DisplayLayoutMode.HORIZONTAL, decodedBlank.displayLayoutMode)
        assertTrue(decodedBlank.spo2.centerX < decodedBlank.pulse.centerX)
    }

    @Test
    fun explicitlySavedVerticalAndCustomV2ConfigurationsArePreservedWithoutForcingHorizontal() = runBlocking {
        val store = InMemoryCalibrationStore()
        val savedVertical = CalibrationConfig(isCalibrated = true, updatedAtEpochMs = 55_000L)
            .withLayoutOrientation(DisplayLayoutMode.VERTICAL)

        store.save(savedVertical)
        val restoredVertical = store.calibrationFlow.first()

        assertEquals(DisplayLayoutMode.VERTICAL, restoredVertical.displayLayoutMode)
        assertTrue(restoredVertical.spo2.centerY < restoredVertical.pulse.centerY)
        assertEquals(savedVertical.spo2.centerX, restoredVertical.spo2.centerX, 0.001f)
        assertEquals(savedVertical.pulse.centerY, restoredVertical.pulse.centerY, 0.001f)
    }
}
