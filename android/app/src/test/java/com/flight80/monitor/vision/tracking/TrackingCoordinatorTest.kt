package com.flight80.monitor.vision.tracking

import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.CalibrationTarget
import com.flight80.monitor.calibration.DisplayLayoutMode
import com.flight80.monitor.calibration.NormalizedRect
import com.flight80.monitor.calibration.NormalizedRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingCoordinatorTest {

    private val calibratedConfig = CalibrationConfig(
        babyRegion = NormalizedRect(0.10f, 0.15f, 0.50f, 0.75f),
        oximeterRegion = NormalizedRect(0.60f, 0.20f, 0.90f, 0.70f),
        isCalibrated = true,
        updatedAtEpochMs = 1_000L,
    )

    @Test
    fun trackingLossTriggersRecalibrationWarningAfterConsecutiveMisses() {
        val machine = TrackingStateMachine(maxConsecutiveMisses = 3)
        machine.configure(calibratedConfig)

        val miss1 = machine.onOximeterObservation(hasValidReadingsOrLabels = false)
        assertEquals(1, miss1.consecutiveMisses)
        assertFalse(machine.currentSnapshot().showRecalibrationWarning)

        val miss2 = machine.onOximeterObservation(hasValidReadingsOrLabels = false)
        assertEquals(TrackingStatus.LOW_CONFIDENCE, miss2.status)
        assertFalse(machine.currentSnapshot().showRecalibrationWarning)

        val miss3 = machine.onOximeterObservation(hasValidReadingsOrLabels = false)
        assertEquals(TrackingStatus.RECALIBRATION_NEEDED, miss3.status)
        assertTrue(machine.currentSnapshot().showRecalibrationWarning)
        assertNotNull(machine.currentSnapshot().recalibrationWarningMessage)

        // Recovery clears misses and warning
        val recovered = machine.onOximeterObservation(hasValidReadingsOrLabels = true)
        assertEquals(TrackingStatus.LOCKED, recovered.status)
        assertEquals(0, recovered.consecutiveMisses)
        assertFalse(machine.currentSnapshot().showRecalibrationWarning)
    }

    @Test
    fun babyFaceRelocationStaysBoundedWithinCalibratedBabyRegion() {
        val machine = TrackingStateMachine(maxConsecutiveMisses = 3)
        machine.configure(calibratedConfig)

        // Attempt to push mouth zone outside babyRegion; state machine must clamp inside babyRegion
        val outsideZone = NormalizedRect(0.0f, 0.0f, 0.95f, 0.95f)
        val babyState = machine.onBabyObservation(
            faceOrAnchorDetected = true,
            relocatedMouthZoneInFrame = outsideZone,
            similarityConfidence = 0.90f,
        )

        assertTrue(babyState.status == TrackingStatus.LOCKED || babyState.status == TrackingStatus.AUTO_CORRECTED)
        val activeMouth = machine.currentSnapshot().activeMouthZone
        assertTrue(activeMouth.left >= calibratedConfig.babyRegion.left - 0.0001f)
        assertTrue(activeMouth.top >= calibratedConfig.babyRegion.top - 0.0001f)
        assertTrue(activeMouth.right <= calibratedConfig.babyRegion.right + 0.0001f)
        assertTrue(activeMouth.bottom <= calibratedConfig.babyRegion.bottom + 0.0001f)
    }

    @Test
    fun cameraFramingEstimatorDetectsSmallShiftEvenWithUniformLightingChange() {
        val w = CameraFramingEstimator.GRID_WIDTH
        val h = CameraFramingEstimator.GRID_HEIGHT
        val ref = FloatArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if (x in 15..25 && y in 8..18) 200f else 40f
        }

        // Shift pattern right by +2 cells, down by +1 cell, and increase uniform room brightness by +15
        val cur = FloatArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val origX = x - 2
            val origY = y - 1
            val base = if (origX in 15..25 && origY in 8..18) 200f else 40f
            base + 15f
        }

        val estimate = CameraFramingEstimator.estimateShift(ref, cur, w, h)
        assertTrue(estimate.confidence > 0.8f)
        assertEquals(-2f / w, estimate.dxNormalized, 0.001f)
        assertEquals(-1f / h, estimate.dyNormalized, 0.001f)
    }

    @Test
    fun disconnectMarksTrackingPausedSafely() {
        val machine = TrackingStateMachine()
        machine.configure(calibratedConfig)

        val paused = machine.markPaused("Camera disconnected")
        assertEquals(TrackingStatus.PAUSED, paused.baby.status)
        assertEquals(TrackingStatus.PAUSED, paused.oximeter.status)
    }

    @Test
    fun framingShiftPreservesIndependentRegionRotationAngles() {
        val rotatedConfig = CalibrationConfig(
            baby = NormalizedRegion(CalibrationTarget.BABY.regionId, 0.30f, 0.45f, 0.30f, 0.40f, rotationDegrees = 18f),
            oximeter = NormalizedRegion(CalibrationTarget.OXIMETER.regionId, 0.72f, 0.50f, 0.26f, 0.30f, rotationDegrees = 90f),
            spo2 = NormalizedRegion(CalibrationTarget.SPO2.regionId, 0.70f, 0.42f, 0.14f, 0.12f, rotationDegrees = 90f),
            pulse = NormalizedRegion(CalibrationTarget.PULSE.regionId, 0.74f, 0.58f, 0.14f, 0.12f, rotationDegrees = 45f),
            displayLayoutMode = DisplayLayoutMode.CUSTOM,
            isCalibrated = true,
        )

        val machine = TrackingStateMachine()
        machine.configure(rotatedConfig)
        machine.applyFramingEstimate(FramingShiftEstimate(dxNormalized = 0.02f, dyNormalized = -0.01f, confidence = 0.92f))

        val snap = machine.currentSnapshot()
        assertEquals(18f, snap.baby.activeRotatedRegion.rotationDegrees, 0.001f)
        assertEquals(90f, snap.oximeter.activeRotatedRegion.rotationDegrees, 0.001f)
        assertEquals(90f, snap.spo2.activeRotatedRegion.rotationDegrees, 0.001f)
        assertEquals(45f, snap.pulse.activeRotatedRegion.rotationDegrees, 0.001f)
        assertEquals(0.72f, snap.spo2.activeRotatedRegion.centerX, 0.001f)
        assertEquals(0.57f, snap.pulse.activeRotatedRegion.centerY, 0.001f)
    }

    @Test
    fun outOfBoundsCalibrationTriggersImmediateCalibrationError() {
        val invalid = CalibrationConfig(
            baby = CalibrationConfig.DEFAULT_BABY,
            oximeter = CalibrationConfig.DEFAULT_OXIMETER,
            spo2 = NormalizedRegion(CalibrationTarget.SPO2.regionId, 0.99f, 0.50f, 0.15f, 0.15f, rotationDegrees = 0f),
            pulse = CalibrationConfig.DEFAULT_PULSE,
            isCalibrated = true,
        )

        val machine = TrackingStateMachine()
        val snap = machine.configure(invalid)
        assertTrue(snap.showRecalibrationWarning)
        assertNotNull(snap.calibrationErrorMessage)
    }
}
