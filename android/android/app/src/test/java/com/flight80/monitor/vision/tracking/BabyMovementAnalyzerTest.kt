package com.flight80.monitor.vision.tracking

import com.flight80.monitor.alerts.MovementSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BabyMovementAnalyzerTest {

    @Test
    fun suppressesStationaryLightingChangesAndGlobalCameraVibration() {
        val analyzer = BabyMovementAnalyzer()
        val ref = constantPatternGrid(base = 100f)

        // Frame 1 establishes baseline history window (INITIALIZING)
        val baseline = analyzer.analyzeFrame(
            referenceBabyLuma = ref,
            currentBabyLuma = ref.copyOf(),
            facePose = null,
            faceDetected = true,
            faceInsideCalibratedZone = true,
            globalCameraShiftNorm = 0f,
            babyTrackingStatus = TrackingStatus.LOCKED,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 500L,
        )
        assertEquals(BabyMovementState.INITIALIZING, baseline.state)
        assertFalse(baseline.shouldNotifyUser)

        // Frame 2: Identical frame after baseline -> no movement
        val stationary = analyzer.analyzeFrame(
            referenceBabyLuma = ref,
            currentBabyLuma = ref.copyOf(),
            facePose = null,
            faceDetected = true,
            faceInsideCalibratedZone = true,
            globalCameraShiftNorm = 0f,
            babyTrackingStatus = TrackingStatus.LOCKED,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 1_000L,
        )
        assertEquals(BabyMovementState.NO_OBSERVABLE_MOVEMENT, stationary.state)
        assertFalse(stationary.shouldNotifyUser)

        // Uniform room brightness shift (+45 luma everywhere) -> mean compensation ignores lighting shift
        val brighterRoom = FloatArray(ref.size) { ref[it] + 45f }
        val lightingObs = analyzer.analyzeFrame(
            referenceBabyLuma = ref,
            currentBabyLuma = brighterRoom,
            facePose = null,
            faceDetected = true,
            faceInsideCalibratedZone = true,
            globalCameraShiftNorm = 0.002f,
            babyTrackingStatus = TrackingStatus.LOCKED,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 2_000L,
        )
        assertEquals(BabyMovementState.NO_OBSERVABLE_MOVEMENT, lightingObs.state)

        // Global camera shake (crib/mount bump) -> vibration attenuated, no movement alert raised
        val shaken = localizedChangeGrid(base = 100f, delta = 35f, fraction = 0.50f)
        val vibrationObs = analyzer.analyzeFrame(
            referenceBabyLuma = ref,
            currentBabyLuma = shaken,
            facePose = null,
            faceDetected = true,
            faceInsideCalibratedZone = true,
            globalCameraShiftNorm = 0.025f,
            babyTrackingStatus = TrackingStatus.AUTO_CORRECTED,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 3_000L,
        )
        assertEquals(BabyMovementState.NO_OBSERVABLE_MOVEMENT, vibrationObs.state)
        assertFalse(vibrationObs.shouldNotifyUser)
    }

    @Test
    fun distinguishesSmallRapidAndLargeMovementsPlusFaceOutsideAndObstruction() {
        val analyzer = BabyMovementAnalyzer()
        val base = constantPatternGrid(base = 110f)

        // Prime baseline frame with initial FacePosePoint before larger body movement
        val initLarge = analyzer.analyzeFrame(
            referenceBabyLuma = base,
            currentBabyLuma = base.copyOf(),
            facePose = FacePosePoint(
                centerXNorm = 0.50f,
                centerYNorm = 0.50f,
                faceWidthNorm = 0.06f,
                timestampMs = 500L,
            ),
            faceDetected = true,
            faceInsideCalibratedZone = true,
            globalCameraShiftNorm = 0f,
            babyTrackingStatus = TrackingStatus.LOCKED,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 500L,
        )
        assertEquals(BabyMovementState.INITIALIZING, initLarge.state)

        // Larger movement across consecutive frames (sustained large regional shift + center pose delta)
        val largeShiftGrid = localizedChangeGrid(base = 110f, delta = 45f, fraction = 0.45f)
        analyzer.analyzeFrame(
            referenceBabyLuma = base,
            currentBabyLuma = largeShiftGrid,
            facePose = FacePosePoint(
                centerXNorm = 0.53f,
                centerYNorm = 0.53f,
                faceWidthNorm = 0.06f,
                timestampMs = 1_000L,
            ),
            faceDetected = true,
            faceInsideCalibratedZone = true,
            globalCameraShiftNorm = 0f,
            babyTrackingStatus = TrackingStatus.LOCKED,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 1_000L,
        )
        val largeObs = analyzer.analyzeFrame(
            referenceBabyLuma = base,
            currentBabyLuma = largeShiftGrid,
            facePose = FacePosePoint(
                centerXNorm = 0.55f,
                centerYNorm = 0.55f,
                faceWidthNorm = 0.06f,
                timestampMs = 1_500L,
            ),
            faceDetected = true,
            faceInsideCalibratedZone = true,
            globalCameraShiftNorm = 0f,
            babyTrackingStatus = TrackingStatus.LOCKED,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 1_500L,
        )
        assertEquals(BabyMovementState.LARGER_BODY_MOVEMENT, largeObs.state)

        // Prime rapidAnalyzer with initial stationary baseline FacePosePoint, then small head shifts
        val rapidAnalyzer = BabyMovementAnalyzer()
        val smallShiftGrid = localizedChangeGrid(base = 110f, delta = 22f, fraction = 0.14f)
        val rapidInit = rapidAnalyzer.analyzeFrame(
            referenceBabyLuma = base,
            currentBabyLuma = base.copyOf(),
            facePose = FacePosePoint(
                centerXNorm = 0.50f,
                centerYNorm = 0.50f,
                faceWidthNorm = 0.06f,
                timestampMs = 100L,
            ),
            faceDetected = true,
            faceInsideCalibratedZone = true,
            globalCameraShiftNorm = 0f,
            babyTrackingStatus = TrackingStatus.LOCKED,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 100L,
        )
        assertEquals(BabyMovementState.INITIALIZING, rapidInit.state)

        rapidAnalyzer.analyzeFrame(
            referenceBabyLuma = base,
            currentBabyLuma = smallShiftGrid,
            facePose = FacePosePoint(
                centerXNorm = 0.506f,
                centerYNorm = 0.50f,
                faceWidthNorm = 0.06f,
                timestampMs = 800L,
            ),
            faceDetected = true,
            faceInsideCalibratedZone = true,
            globalCameraShiftNorm = 0f,
            babyTrackingStatus = TrackingStatus.LOCKED,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 800L,
        )
        var lastRapid = rapidAnalyzer.analyzeFrame(
            referenceBabyLuma = base,
            currentBabyLuma = smallShiftGrid,
            facePose = FacePosePoint(
                centerXNorm = 0.512f,
                centerYNorm = 0.50f,
                faceWidthNorm = 0.06f,
                timestampMs = 1_500L,
            ),
            faceDetected = true,
            faceInsideCalibratedZone = true,
            globalCameraShiftNorm = 0f,
            babyTrackingStatus = TrackingStatus.LOCKED,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 1_500L,
        )
        assertEquals(BabyMovementState.SMALL_HEAD_MOVEMENT, lastRapid.state)
        assertFalse(lastRapid.shouldNotifyUser)

        // Rapid repeated head movement over 6 consecutive larger head shifts
        for (i in 1..6) {
            val prev = if (i % 2 == 0) base else smallShiftGrid
            val curr = if (i % 2 == 0) smallShiftGrid else base
            lastRapid = rapidAnalyzer.analyzeFrame(
                referenceBabyLuma = prev,
                currentBabyLuma = curr,
                facePose = FacePosePoint(
                    centerXNorm = 0.512f + i * 0.01f,
                    centerYNorm = 0.50f,
                    faceWidthNorm = 0.06f,
                    timestampMs = 1_500L + i * 700L,
                ),
                faceDetected = true,
                faceInsideCalibratedZone = true,
                globalCameraShiftNorm = 0f,
                babyTrackingStatus = TrackingStatus.LOCKED,
                sensitivity = MovementSensitivity.MEDIUM,
                timestampMs = 1_500L + i * 700L,
            )
        }
        assertEquals(BabyMovementState.RAPID_REPEATED_HEAD_MOVEMENT, lastRapid.state)
        assertTrue(lastRapid.shouldNotifyUser)

        // Face outside calibrated region (confirmed across >= 2 consecutive frames)
        var outsideObs = rapidAnalyzer.analyzeFrame(
            referenceBabyLuma = base,
            currentBabyLuma = base,
            facePose = FacePosePoint(
                centerXNorm = 0.95f,
                centerYNorm = 0.95f,
                faceWidthNorm = 0.06f,
                timestampMs = 8_500L,
            ),
            faceDetected = true,
            faceInsideCalibratedZone = false,
            globalCameraShiftNorm = 0f,
            babyTrackingStatus = TrackingStatus.LOW_CONFIDENCE,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 8_500L,
        )
        outsideObs = rapidAnalyzer.analyzeFrame(
            referenceBabyLuma = base,
            currentBabyLuma = base,
            facePose = FacePosePoint(
                centerXNorm = 0.95f,
                centerYNorm = 0.95f,
                faceWidthNorm = 0.06f,
                timestampMs = 9_000L,
            ),
            faceDetected = true,
            faceInsideCalibratedZone = false,
            globalCameraShiftNorm = 0f,
            babyTrackingStatus = TrackingStatus.LOW_CONFIDENCE,
            sensitivity = MovementSensitivity.MEDIUM,
            timestampMs = 9_000L,
        )
        assertEquals(BabyMovementState.FACE_OUTSIDE_REGION, outsideObs.state)

        // Obstruction / very low illumination (confirmed across >= 3 consecutive dark frames)
        val darkFlat = FloatArray(base.size) { 5f }
        var darkObs = BabyMovementObservation()
        repeat(3) { step ->
            darkObs = rapidAnalyzer.analyzeFrame(
                referenceBabyLuma = darkFlat,
                currentBabyLuma = darkFlat,
                facePose = null,
                faceDetected = false,
                faceInsideCalibratedZone = true,
                globalCameraShiftNorm = 0f,
                babyTrackingStatus = TrackingStatus.LOCKED,
                sensitivity = MovementSensitivity.MEDIUM,
                timestampMs = 10_000L + step * 500L,
            )
        }
        assertEquals(BabyMovementState.CAMERA_OBSTRUCTION_OR_LOW_VISIBILITY, darkObs.state)
    }

    private fun constantPatternGrid(size: Int = 576, base: Float): FloatArray =
        FloatArray(size) { idx -> base + ((idx % 12) * 3f) }

    private fun localizedChangeGrid(size: Int = 576, base: Float, delta: Float, fraction: Float): FloatArray {
        val baseArr = constantPatternGrid(size, base)
        val count = (size * fraction).toInt()
        for (i in 0 until count) {
            baseArr[i] = baseArr[i] + if (i % 2 == 0) delta else -delta
        }
        return baseArr
    }
}
