package com.flight80.monitor.calibration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class RegionGeometryAndRotationTest {

    @Test
    fun rotationAt0_90_180_270MapsExactCornersInPixelAndNormalizedSpace() {
        // 1600x900 frame, region at center (0.5, 0.5) with width=0.2 (320px), height=0.1 (90px)
        val base = NormalizedRegion(
            regionId = CalibrationTarget.SPO2.regionId,
            centerX = 0.5f,
            centerY = 0.5f,
            width = 0.20f,
            height = 0.10f,
            rotationDegrees = 0f,
        )

        // 0 deg: Top-Left is (800 - 160, 450 - 45) = (640, 405)
        val c0 = RegionGeometry.rotatedCornersInPixels(base, 1600f, 900f)
        assertEquals(640f, c0[0].x, 0.1f)
        assertEquals(405f, c0[0].y, 0.1f)
        assertEquals(960f, c0[2].x, 0.1f)
        assertEquals(495f, c0[2].y, 0.1f)

        // 90 deg CW: local Top-Left (-160, -45) rotates to (+45, -160) -> (845, 290)
        val c90 = RegionGeometry.rotatedCornersInPixels(base.copy(rotationDegrees = 90f), 1600f, 900f)
        assertEquals(845f, c90[0].x, 0.1f)
        assertEquals(290f, c90[0].y, 0.1f)

        // 180 deg: local Top-Left (-160, -45) rotates to (+160, +45) -> (960, 495)
        val c180 = RegionGeometry.rotatedCornersInPixels(base.copy(rotationDegrees = 180f), 1600f, 900f)
        assertEquals(960f, c180[0].x, 0.1f)
        assertEquals(495f, c180[0].y, 0.1f)

        // 270 deg CW: local Top-Left (-160, -45) rotates to (-45, +160) -> (755, 610)
        val c270 = RegionGeometry.rotatedCornersInPixels(base.copy(rotationDegrees = 270f), 1600f, 900f)
        assertEquals(755f, c270[0].x, 0.1f)
        assertEquals(610f, c270[0].y, 0.1f)
    }

    @Test
    fun arbitraryRotationAnglesPreserveOrthogonalDimensionsAndRoundTripNormalizedCoordinates() {
        val angles = listOf(13f, 37f, 128.5f, 241f, -35f, 359f)
        for (angle in angles) {
            val region = NormalizedRegion(
                regionId = CalibrationTarget.OXIMETER.regionId,
                centerX = 0.55f,
                centerY = 0.48f,
                width = 0.22f,
                height = 0.18f,
                rotationDegrees = angle,
            )

            val pxCorners = RegionGeometry.rotatedCornersInPixels(region, 1600f, 900f)
            val topEdgeLen = hypot(pxCorners[1].x - pxCorners[0].x, pxCorners[1].y - pxCorners[0].y)
            val leftEdgeLen = hypot(pxCorners[3].x - pxCorners[0].x, pxCorners[3].y - pxCorners[0].y)
            assertEquals(region.width * 1600f, topEdgeLen, 0.1f)
            assertEquals(region.height * 900f, leftEdgeLen, 0.1f)

            val normCorners = RegionGeometry.rotatedCornersNormalized(region, aspectRatio = 1600f / 900f)
            for (i in 0..3) {
                assertEquals(pxCorners[i].x / 1600f, normCorners[i].x, 0.0001f)
                assertEquals(pxCorners[i].y / 900f, normCorners[i].y, 0.0001f)
            }
        }
    }

    @Test
    fun rotatedOcrCropPlanMapsRotatedSourcePixelsToUprightOcrBitmapWithSufficientResolution() {
        val angles = listOf(0f, 37f, 90f, 180f, 270f, 312f)
        val frameW = 1280
        val frameH = 720

        for (angle in angles) {
            val spo2Region = NormalizedRegion(
                regionId = CalibrationTarget.SPO2.regionId,
                centerX = 0.72f,
                centerY = 0.46f,
                width = 0.08f,
                height = 0.06f,
                rotationDegrees = angle,
            )

            val result = RegionGeometry.planRotatedCrop(
                region = spo2Region,
                frameWidth = frameW,
                frameHeight = frameH,
            )
            assertTrue("Expected valid plan for angle $angle", result is CropPlanResult.Valid)
            val plan = (result as CropPlanResult.Valid).plan

            // Must upscale small region sufficiently for ML Kit OCR while preserving aspect ratio
            assertTrue(plan.outputWidth >= 200)
            assertTrue(plan.outputHeight >= 120)
            val srcAspect = (spo2Region.width * frameW) / (spo2Region.height * frameH)
            val outAspect = plan.outputWidth.toFloat() / plan.outputHeight.toFloat()
            assertEquals(srcAspect, outAspect, 0.04f)

            // Verify rotated top-left corner in frame maps precisely to (0, 0) of the upright OCR crop
            val corners = RegionGeometry.rotatedCornersInPixels(spo2Region, frameW.toFloat(), frameH.toFloat())
            val mappedTopLeft = RegionGeometry.framePointToCropPoint(plan, corners[0].x, corners[0].y)
            assertEquals(0f, mappedTopLeft.x, 1.5f)
            assertEquals(0f, mappedTopLeft.y, 1.5f)

            // Verify inverse crop->frame round-trip
            val backToFrame = RegionGeometry.cropPointToFramePoint(plan, mappedTopLeft.x, mappedTopLeft.y)
            assertEquals(corners[0].x, backToFrame.x, 0.5f)
            assertEquals(corners[0].y, backToFrame.y, 0.5f)
        }
    }

    @Test
    fun horizontalLayoutOnRotatedFlight80DisplayPositionsSpo2AndPulseAlongRotatedAxis() {
        val rotatedDisplay = CalibrationConfig(
            oximeter = NormalizedRegion(
                regionId = CalibrationTarget.OXIMETER.regionId,
                centerX = 0.65f,
                centerY = 0.50f,
                width = 0.24f,
                height = 0.24f,
                rotationDegrees = 90f,
            ),
            isCalibrated = true,
        ).withLayoutOrientation(DisplayLayoutMode.HORIZONTAL, aspectRatio = 16f / 9f)

        // When Flight-80 is rotated 90 deg CW, local horizontal left (-X) maps to screen top (-Y),
        // and local horizontal right (+X) maps to screen bottom (+Y), with matching 90 deg rotation.
        assertEquals(90f, rotatedDisplay.spo2.rotationDegrees, 0.01f)
        assertEquals(90f, rotatedDisplay.pulse.rotationDegrees, 0.01f)
        assertTrue(rotatedDisplay.spo2.centerY < rotatedDisplay.pulse.centerY)
        assertEquals(rotatedDisplay.oximeter.centerX, rotatedDisplay.spo2.centerX, 0.001f)
    }

    @Test
    fun cornerResizeAtArbitraryAngleKeepsOppositeCornerPinned() {
        val region = NormalizedRegion(
            regionId = CalibrationTarget.BABY.regionId,
            centerX = 0.45f,
            centerY = 0.50f,
            width = 0.25f,
            height = 0.30f,
            rotationDegrees = 42f,
        )
        val w = 1600f
        val h = 900f
        val beforeCorners = RegionGeometry.rotatedCornersInPixels(region, w, h)

        // Drag corner 0 (Top-Left); opposite corner 2 (Bottom-Right) must remain fixed
        val resized = RegionGeometry.resizeRegionCornerFromScreenDelta(
            region = region,
            cornerIndex = 0,
            dragDxPx = -32f,
            dragDyPx = -24f,
            canvasWidthPx = w,
            canvasHeightPx = h,
            minSizeNorm = NormalizedRegion.MIN_REGION_SIZE,
        )
        val afterCorners = RegionGeometry.rotatedCornersInPixels(resized, w, h)

        assertEquals(beforeCorners[2].x, afterCorners[2].x, 1.0f)
        assertEquals(beforeCorners[2].y, afterCorners[2].y, 1.0f)
        assertTrue(abs(afterCorners[0].x - beforeCorners[0].x) > 10f || abs(afterCorners[0].y - beforeCorners[0].y) > 10f)
    }

    @Test
    fun invalidAndOutOfBoundsRegionsAreRejectedInsteadOfSilentlyCropped() {
        val frameW = 1280
        val frameH = 720

        // 1. Center outside frame
        val outsideCenter = NormalizedRegion(CalibrationTarget.SPO2.regionId, 1.12f, 0.5f, 0.1f, 0.1f, 0f)
        assertTrue(RegionGeometry.planRotatedCrop(outsideCenter, frameW, frameH) is CropPlanResult.Invalid)

        // 2. Center inside, but rotated corner protrudes past left edge (x < 0)
        val rotatedProtruding = NormalizedRegion(
            regionId = CalibrationTarget.PULSE.regionId,
            centerX = 0.05f,
            centerY = 0.50f,
            width = 0.08f,
            height = 0.30f,
            rotationDegrees = 90f,
        )
        assertTrue(RegionGeometry.planRotatedCrop(rotatedProtruding, frameW, frameH) is CropPlanResult.Invalid)

        // 3. Too small / sub-minimum dimensions
        val tiny = NormalizedRegion(CalibrationTarget.SPO2.regionId, 0.5f, 0.5f, 0.005f, 0.005f, 0f)
        assertTrue(RegionGeometry.planRotatedCrop(tiny, frameW, frameH) is CropPlanResult.Invalid)

        // 4. Non-finite coordinates
        val nanRegion = NormalizedRegion(CalibrationTarget.BABY.regionId, Float.NaN, 0.5f, 0.2f, 0.2f, 0f)
        assertTrue(RegionGeometry.planRotatedCrop(nanRegion, frameW, frameH) is CropPlanResult.Invalid)

        // 5. Calibration summary flags invalid calibration cleanly
        val invalidConfig = CalibrationConfig(
            baby = CalibrationConfig.DEFAULT_BABY,
            oximeter = CalibrationConfig.DEFAULT_OXIMETER,
            spo2 = rotatedProtruding,
            pulse = CalibrationConfig.DEFAULT_PULSE,
            isCalibrated = true,
        )
        val summary = RegionGeometry.validateCalibration(invalidConfig, frameW, frameH)
        assertFalse(summary.isValid)
        assertEquals(CalibrationTarget.SPO2.regionId, summary.errors.first().regionId)
    }
}
