package com.flight80.monitor.vision.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.NormalizedRect
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class OximeterOcrCycleResult(
    val spo2Parsed: ParsedOcrMetric,
    val pulseParsed: ParsedOcrMetric,
    val spo2ObservedAnyText: Boolean,
    val pulseObservedAnyText: Boolean,
    val relocatedOximeterRegion: NormalizedRect? = null,
)

/**
 * Local on-device OCR processor powered by Google ML Kit Text Recognition.
 * Runs separate crops for SpO2 and Pulse regions and optionally performs a padded local
 * search when tracking confidence drops to relocate a slightly moved Flight-80 display.
 */
class MlKitOcrEngine {

    private val recognizer: TextRecognizer = TextRecognition.getClient(
        TextRecognizerOptions.DEFAULT_OPTIONS,
    )

    suspend fun readOximeterRegions(
        frameBitmap: Bitmap,
        oximeterRegion: NormalizedRect,
        calibration: CalibrationConfig,
        allowExpandedRelocationSearch: Boolean,
    ): OximeterOcrCycleResult {
        val spo2Norm = oximeterRegion.resolveSubRegion(calibration.spo2SubRegion)
        val pulseNorm = oximeterRegion.resolveSubRegion(calibration.pulseSubRegion)

        val spo2Text = recognizeCroppedRegion(frameBitmap, spo2Norm)
        val pulseText = recognizeCroppedRegion(frameBitmap, pulseNorm)

        val spo2Parsed = OcrReadingParser.parseSpo2(spo2Text.text)
        val pulseParsed = OcrReadingParser.parsePulse(pulseText.text)
        val spo2HasText = spo2Text.text.isNotBlank()
        val pulseHasText = pulseText.text.isNotBlank()

        if (spo2Parsed is ParsedOcrMetric.Valid || pulseParsed is ParsedOcrMetric.Valid || !allowExpandedRelocationSearch) {
            return OximeterOcrCycleResult(
                spo2Parsed = spo2Parsed,
                pulseParsed = pulseParsed,
                spo2ObservedAnyText = spo2HasText,
                pulseObservedAnyText = pulseHasText,
            )
        }

        // Expanded search around calibrated oximeter region only when direct region fails
        val expanded = calibration.oximeterRegion.expand(marginFraction = 0.18f)
        val expandedText = recognizeCroppedRegion(frameBitmap, expanded)
        val relocatedRect = inferRelocatedRegion(
            expandedRegion = expanded,
            frameWidth = frameBitmap.width,
            frameHeight = frameBitmap.height,
            textResult = expandedText,
            fallbackSizeRegion = oximeterRegion,
        )

        if (relocatedRect != null) {
            val newSpo2Text = recognizeCroppedRegion(
                frameBitmap,
                relocatedRect.resolveSubRegion(calibration.spo2SubRegion),
            )
            val newPulseText = recognizeCroppedRegion(
                frameBitmap,
                relocatedRect.resolveSubRegion(calibration.pulseSubRegion),
            )
            return OximeterOcrCycleResult(
                spo2Parsed = OcrReadingParser.parseSpo2(newSpo2Text.text),
                pulseParsed = OcrReadingParser.parsePulse(newPulseText.text),
                spo2ObservedAnyText = newSpo2Text.text.isNotBlank(),
                pulseObservedAnyText = newPulseText.text.isNotBlank(),
                relocatedOximeterRegion = relocatedRect,
            )
        }

        return OximeterOcrCycleResult(
            spo2Parsed = spo2Parsed,
            pulseParsed = pulseParsed,
            spo2ObservedAnyText = spo2HasText,
            pulseObservedAnyText = pulseHasText,
        )
    }

    private suspend fun recognizeCroppedRegion(
        frameBitmap: Bitmap,
        normalizedRegion: NormalizedRect,
    ): Text {
        val bounds = normalizedRegion.toPixelBounds(frameBitmap.width, frameBitmap.height)
        val rawCrop = Bitmap.createBitmap(
            frameBitmap,
            bounds.left,
            bounds.top,
            bounds.width,
            bounds.height,
        )

        // Upscale small sub-crops and boost contrast for LED/LCD oximeter digits
        val targetWidth = (rawCrop.width * 2).coerceIn(160, 720)
        val targetHeight = (rawCrop.height * 2).coerceIn(80, 480)
        val prepared = createHighContrastScaledBitmap(rawCrop, targetWidth, targetHeight)
        if (prepared !== rawCrop) {
            rawCrop.recycle()
        }

        return try {
            recognizer.process(InputImage.fromBitmap(prepared, 0)).awaitResult()
        } finally {
            prepared.recycle()
        }
    }

    private fun inferRelocatedRegion(
        expandedRegion: NormalizedRect,
        frameWidth: Int,
        frameHeight: Int,
        textResult: Text,
        fallbackSizeRegion: NormalizedRect,
    ): NormalizedRect? {
        val boxes = textResult.textBlocks
            .filter { block ->
                val text = block.text
                text.any { it.isDigit() } ||
                    text.contains("SpO2", ignoreCase = true) ||
                    text.contains("PR", ignoreCase = true) ||
                    text.contains("bpm", ignoreCase = true)
            }
            .mapNotNull { it.boundingBox }

        if (boxes.isEmpty()) return null

        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        for (box in boxes) {
            if (box.left < minX) minX = box.left
            if (box.top < minY) minY = box.top
            if (box.right > maxX) maxX = box.right
            if (box.bottom > maxY) maxY = box.bottom
        }

        // Convert bounding box from scaled expanded crop back into normalized frame coordinates
        val expandedPx = expandedRegion.toPixelBounds(frameWidth, frameHeight)
        val scaledWidth = (expandedPx.width * 2).coerceIn(160, 720).toFloat()
        val scaledHeight = (expandedPx.height * 2).coerceIn(80, 480).toFloat()

        val relCenterX = ((minX + maxX) * 0.5f) / scaledWidth
        val relCenterY = ((minY + maxY) * 0.5f) / scaledHeight

        val frameCenterX = expandedRegion.left + expandedRegion.width * relCenterX
        val frameCenterY = expandedRegion.top + expandedRegion.height * relCenterY

        val halfW = fallbackSizeRegion.width * 0.5f
        val halfH = fallbackSizeRegion.height * 0.5f
        return NormalizedRect(
            left = frameCenterX - halfW,
            top = frameCenterY - halfH,
            right = frameCenterX + halfW,
            bottom = frameCenterY + halfH,
        ).clamped()
    }

    private fun createHighContrastScaledBitmap(
        source: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap {
        val output = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val contrastMatrix = ColorMatrix().apply {
            setSaturation(0f)
            val contrast = 1.45f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            postConcat(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(contrastMatrix)
        }
        canvas.drawBitmap(
            source,
            Rect(0, 0, source.width, source.height),
            Rect(0, 0, targetWidth, targetHeight),
            paint,
        )
        return output
    }

    fun close() {
        recognizer.close()
    }
}

internal suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { result ->
        if (continuation.isActive) {
            continuation.resume(result)
        }
    }
    addOnFailureListener { error ->
        if (continuation.isActive) {
            continuation.resumeWithException(error)
        }
    }
    addOnCanceledListener {
        continuation.cancel()
    }
}
