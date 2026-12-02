package com.flight80.monitor.vision.tracking

import android.graphics.Bitmap
import com.flight80.monitor.calibration.NormalizedRect
import com.flight80.monitor.vision.ocr.awaitResult
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark

data class FaceRelocationResult(
    val faceDetected: Boolean,
    val mouthAndBeddingZoneInFrame: NormalizedRect? = null,
    val confidence: Float = 0f,
)

/**
 * Low-frequency / on-demand face & mouth-zone locator constrained inside the user-calibrated
 * baby region. Avoids continuous whole-frame face detection overhead.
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
        babyRegion: NormalizedRect,
    ): FaceRelocationResult {
        val bounds = babyRegion.toPixelBounds(frameBitmap.width, frameBitmap.height)
        val crop = Bitmap.createBitmap(
            frameBitmap,
            bounds.left,
            bounds.top,
            bounds.width,
            bounds.height,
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

            val relLeft = ((anchorX - zoneHalfW) / cropW).coerceIn(0f, 1f)
            val relTop = ((anchorY - zoneHalfH * 0.65f) / cropH).coerceIn(0f, 1f)
            val relRight = ((anchorX + zoneHalfW) / cropW).coerceIn(0f, 1f)
            val relBottom = ((anchorY + zoneHalfH * 1.25f) / cropH).coerceIn(0f, 1f)

            val inFrame = NormalizedRect(
                left = babyRegion.left + babyRegion.width * relLeft,
                top = babyRegion.top + babyRegion.height * relTop,
                right = babyRegion.left + babyRegion.width * relRight,
                bottom = babyRegion.top + babyRegion.height * relBottom,
            ).clamped(minSize = 0.05f)

            FaceRelocationResult(
                faceDetected = true,
                mouthAndBeddingZoneInFrame = inFrame,
                confidence = 0.92f,
            )
        } finally {
            crop.recycle()
        }
    }

    fun close() {
        detector.close()
    }
}
