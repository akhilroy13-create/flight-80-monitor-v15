package com.flight80.monitor.vision.tracking

import android.graphics.Bitmap
import com.flight80.monitor.calibration.CalibrationTarget
import com.flight80.monitor.calibration.CropPlanResult
import com.flight80.monitor.calibration.NormalizedRect
import com.flight80.monitor.calibration.NormalizedRegion
import com.flight80.monitor.calibration.RegionGeometry
import com.flight80.monitor.vision.BitmapRegionCropper
import com.flight80.monitor.vision.ocr.awaitResult
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark

data class FaceRelocationResult(
    val faceDetected: Boolean,
    val mouthAndBeddingZoneInFrame: NormalizedRect? = null,
    val mouthAndBeddingRegionInFrame: NormalizedRegion? = null,
    val confidence: Float = 0f,
    val calibrationError: String? = null,
    val facePose: FacePosePoint? = null,
    val faceInsideCalibratedZone: Boolean = true,
)

/**
 * Low-frequency / on-demand face & mouth-zone locator constrained inside the user-calibrated
 * baby region. Un-rotates only the baby region crop so face detection works accurately
 * even when the baby region has a custom rotation angle.
 */
class MlKitFaceRelocator {

    private val detector: FaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setMinFaceSize(0.15f)
            .build(),
    )

    suspend fun locateWithinBabyRegion(
        frameBitmap: Bitmap,
        babyRegion: NormalizedRegion,
        timestampMs: Long = System.currentTimeMillis(),
    ): FaceRelocationResult {
        val frameW = frameBitmap.width
        val frameH = frameBitmap.height
        val planResult = RegionGeometry.planRotatedCrop(
            region = babyRegion,
            frameWidth = frameW,
            frameHeight = frameH,
            minOutputWidth = 240,
            minOutputHeight = 180,
            maxOutputDim = 720,
            minSizeNorm = NormalizedRegion.MIN_REGION_SIZE,
        )
        if (planResult is CropPlanResult.Invalid) {
            return FaceRelocationResult(
                faceDetected = false,
                confidence = 0f,
                calibrationError = planResult.reason,
            )
        }

        val plan = (planResult as CropPlanResult.Valid).plan
        val crop = BitmapRegionCropper.cropRotatedRegion(
            frameBitmap = frameBitmap,
            plan = plan,
            highContrastForOcr = false,
        )

        return try {
            val faces = detector.process(InputImage.fromBitmap(crop, 0)).awaitResult()
            val primaryFace = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                ?: return FaceRelocationResult(faceDetected = false, confidence = 0f)

            val box = primaryFace.boundingBox
            val cropW = crop.width.toFloat().coerceAtLeast(1f)
            val cropH = crop.height.toFloat().coerceAtLeast(1f)

            val mouthBottom = primaryFace.getLandmark(FaceLandmark.MOUTH_BOTTOM)?.position
            val noseBase = primaryFace.getLandmark(FaceLandmark.NOSE_BASE)?.position

            // Check if face bounding box clips close to or beyond crop boundaries
            val clipsEdge = box.left <= cropW * 0.03f ||
                box.top <= cropH * 0.03f ||
                box.right >= cropW * 0.97f ||
                box.bottom >= cropH * 0.97f

            val faceCenterFrame = RegionGeometry.cropPointToFramePoint(plan, box.exactCenterX(), box.exactCenterY())
            val facePose = FacePosePoint(
                centerXNorm = (faceCenterFrame.x / frameW.toFloat()).coerceIn(0f, 1f),
                centerYNorm = (faceCenterFrame.y / frameH.toFloat()).coerceIn(0f, 1f),
                faceWidthNorm = ((box.width() / plan.scale) / frameW.toFloat()).coerceIn(0.03f, 1f),
                timestampMs = timestampMs,
            )

            // Center lower-face + adjacent bedding ROI around mouth/nose/chin when landmarks exist
            val anchorY = when {
                mouthBottom != null -> mouthBottom.y
                noseBase != null -> noseBase.y + box.height() * 0.18f
                else -> box.top + box.height() * 0.72f
            }
            val anchorX = when {
                mouthBottom != null -> mouthBottom.x
                noseBase != null -> noseBase.x
                else -> box.exactCenterX()
            }

            val zoneHalfW = (box.width() * 0.70f).coerceAtLeast(cropW * 0.22f)
            val zoneHalfH = (box.height() * 0.50f).coerceAtLeast(cropH * 0.18f)

            val cropLeft = (anchorX - zoneHalfW).coerceIn(0f, cropW)
            val cropTop = (anchorY - zoneHalfH * 0.65f).coerceIn(0f, cropH)
            val cropRight = (anchorX + zoneHalfW).coerceIn(0f, cropW)
            val cropBottom = (anchorY + zoneHalfH * 1.25f).coerceIn(0f, cropH)

            val zoneCropCenterX = (cropLeft + cropRight) * 0.5f
            val zoneCropCenterY = (cropTop + cropBottom) * 0.5f
            val zoneCropWidth = (cropRight - cropLeft).coerceAtLeast(cropW * 0.12f)
            val zoneCropHeight = (cropBottom - cropTop).coerceAtLeast(cropH * 0.12f)

            val frameCenterPx = RegionGeometry.cropPointToFramePoint(plan, zoneCropCenterX, zoneCropCenterY)
            val aspect = frameW.toFloat() / frameH.toFloat().coerceAtLeast(1f)

            val mouthRegionInFrame = NormalizedRegion(
                regionId = "mouth_zone",
                centerX = (frameCenterPx.x / frameW.toFloat()).coerceIn(0f, 1f),
                centerY = (frameCenterPx.y / frameH.toFloat()).coerceIn(0f, 1f),
                width = ((zoneCropWidth / plan.scale) / frameW.toFloat()).coerceIn(0.05f, babyRegion.width),
                height = ((zoneCropHeight / plan.scale) / frameH.toFloat()).coerceIn(0.05f, babyRegion.height),
                rotationDegrees = babyRegion.rotationDegrees,
            ).clamped(minSize = 0.05f, aspectRatio = aspect)

            FaceRelocationResult(
                faceDetected = true,
                mouthAndBeddingZoneInFrame = mouthRegionInFrame.toBoundingRect(aspect),
                mouthAndBeddingRegionInFrame = mouthRegionInFrame,
                confidence = 0.92f,
                facePose = facePose,
                faceInsideCalibratedZone = !clipsEdge,
            )
        } finally {
            crop.recycle()
        }
    }

    suspend fun locateWithinBabyRegion(
        frameBitmap: Bitmap,
        babyRegion: NormalizedRect,
    ): FaceRelocationResult {
        return locateWithinBabyRegion(
            frameBitmap = frameBitmap,
            babyRegion = NormalizedRegion.fromRect(CalibrationTarget.BABY.regionId, babyRegion, 0f),
        )
    }

    fun close() {
        detector.close()
    }
}
