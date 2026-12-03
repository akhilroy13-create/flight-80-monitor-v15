package com.flight80.monitor.vision.ocr

import android.graphics.Bitmap
import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.CalibrationTarget
import com.flight80.monitor.calibration.CropPlan
import com.flight80.monitor.calibration.CropPlanResult
import com.flight80.monitor.calibration.NormalizedRect
import com.flight80.monitor.calibration.NormalizedRegion
import com.flight80.monitor.calibration.RegionGeometry
import com.flight80.monitor.vision.BitmapRegionCropper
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
    val relocatedOximeterRegion: NormalizedRegion? = null,
    val relocatedShiftDx: Float = 0f,
    val relocatedShiftDy: Float = 0f,
    val calibrationError: String? = null,
)

/**
 * Local on-device OCR processor powered by Google ML Kit Text Recognition.
 * Runs independent rotated crops for SpO2 and Pulse regions without rotating the entire
 * camera image, validates region bounds before cropping, and optionally performs a padded
 * search when tracking confidence drops.
 */
class MlKitOcrEngine {

    private val recognizer: TextRecognizer = TextRecognition.getClient(
        TextRecognizerOptions.DEFAULT_OPTIONS,
    )

    suspend fun readOximeterRegions(
        frameBitmap: Bitmap,
        oximeterRegion: NormalizedRegion,
        spo2Region: NormalizedRegion,
        pulseRegion: NormalizedRegion,
        allowExpandedRelocationSearch: Boolean,
        spo2Enabled: Boolean = true,
        pulseEnabled: Boolean = true,
    ): OximeterOcrCycleResult {
        if (!spo2Enabled && !pulseEnabled) {
            return OximeterOcrCycleResult(
                spo2Parsed = ParsedOcrMetric.Empty,
                pulseParsed = ParsedOcrMetric.Empty,
                spo2ObservedAnyText = false,
                pulseObservedAnyText = false,
            )
        }

        val frameW = frameBitmap.width
        val frameH = frameBitmap.height

        var spo2Plan: CropPlan? = null
        if (spo2Enabled) {
            val spo2PlanResult = RegionGeometry.planRotatedCrop(
                region = spo2Region,
                frameWidth = frameW,
                frameHeight = frameH,
                minOutputWidth = 240,
                minOutputHeight = 120,
                maxOutputDim = 720,
                minSizeNorm = NormalizedRegion.MIN_SUB_REGION_SIZE,
            )
            if (spo2PlanResult is CropPlanResult.Invalid) {
                return OximeterOcrCycleResult(
                    spo2Parsed = ParsedOcrMetric.Empty,
                    pulseParsed = ParsedOcrMetric.Empty,
                    spo2ObservedAnyText = false,
                    pulseObservedAnyText = false,
                    calibrationError = spo2PlanResult.reason,
                )
            }
            spo2Plan = (spo2PlanResult as CropPlanResult.Valid).plan
        }

        var pulsePlan: CropPlan? = null
        if (pulseEnabled) {
            val pulsePlanResult = RegionGeometry.planRotatedCrop(
                region = pulseRegion,
                frameWidth = frameW,
                frameHeight = frameH,
                minOutputWidth = 240,
                minOutputHeight = 120,
                maxOutputDim = 720,
                minSizeNorm = NormalizedRegion.MIN_SUB_REGION_SIZE,
            )
            if (pulsePlanResult is CropPlanResult.Invalid) {
                return OximeterOcrCycleResult(
                    spo2Parsed = ParsedOcrMetric.Empty,
                    pulseParsed = ParsedOcrMetric.Empty,
                    spo2ObservedAnyText = false,
                    pulseObservedAnyText = false,
                    calibrationError = pulsePlanResult.reason,
                )
            }
            pulsePlan = (pulsePlanResult as CropPlanResult.Valid).plan
        }

        val spo2Text = spo2Plan?.let { recognizePlannedRegion(frameBitmap, it) }
        val pulseText = pulsePlan?.let { recognizePlannedRegion(frameBitmap, it) }

        val spo2Parsed = spo2Text?.let { OcrReadingParser.parseSpo2(it.text) } ?: ParsedOcrMetric.Empty
        val pulseParsed = pulseText?.let { OcrReadingParser.parsePulse(it.text) } ?: ParsedOcrMetric.Empty
        val spo2HasText = spo2Text?.text?.isNotBlank() == true
        val pulseHasText = pulseText?.text?.isNotBlank() == true

        if (spo2Parsed is ParsedOcrMetric.Valid || pulseParsed is ParsedOcrMetric.Valid || !allowExpandedRelocationSearch) {
            return OximeterOcrCycleResult(
                spo2Parsed = spo2Parsed,
                pulseParsed = pulseParsed,
                spo2ObservedAnyText = spo2HasText,
                pulseObservedAnyText = pulseHasText,
            )
        }

        // Expanded search around calibrated oximeter display region only when direct crops fail
        val aspect = frameW.toFloat() / frameH.toFloat().coerceAtLeast(1f)
        val expandedOximeter = oximeterRegion.expand(marginFraction = 0.16f, aspectRatio = aspect)
        val expandedPlanResult = RegionGeometry.planRotatedCrop(
            region = expandedOximeter,
            frameWidth = frameW,
            frameHeight = frameH,
            minOutputWidth = 320,
            minOutputHeight = 200,
            maxOutputDim = 840,
            minSizeNorm = NormalizedRegion.MIN_REGION_SIZE,
        )
        if (expandedPlanResult !is CropPlanResult.Valid) {
            return OximeterOcrCycleResult(
                spo2Parsed = spo2Parsed,
                pulseParsed = pulseParsed,
                spo2ObservedAnyText = spo2HasText,
                pulseObservedAnyText = pulseHasText,
            )
        }

        val expandedPlan = expandedPlanResult.plan
        val expandedText = recognizePlannedRegion(frameBitmap, expandedPlan)
        val relocatedShift = inferRelocatedShift(
            expandedPlan = expandedPlan,
            frameWidth = frameW,
            frameHeight = frameH,
            textResult = expandedText,
            referenceRegion = oximeterRegion,
        )

        if (relocatedShift != null) {
            val (dxNorm, dyNorm) = relocatedShift
            val shiftedOximeter = oximeterRegion.offsetClamped(dxNorm, dyNorm, aspectRatio = aspect)
            val shiftedSpo2 = spo2Region.offsetClamped(dxNorm, dyNorm, aspectRatio = aspect)
            val shiftedPulse = pulseRegion.offsetClamped(dxNorm, dyNorm, aspectRatio = aspect)

            val retrySpo2Plan = RegionGeometry.planRotatedCrop(
                region = shiftedSpo2,
                frameWidth = frameW,
                frameHeight = frameH,
                minOutputWidth = 240,
                minOutputHeight = 120,
                maxOutputDim = 720,
                minSizeNorm = NormalizedRegion.MIN_SUB_REGION_SIZE,
            )
            val retryPulsePlan = RegionGeometry.planRotatedCrop(
                region = shiftedPulse,
                frameWidth = frameW,
                frameHeight = frameH,
                minOutputWidth = 240,
                minOutputHeight = 120,
                maxOutputDim = 720,
                minSizeNorm = NormalizedRegion.MIN_SUB_REGION_SIZE,
            )

            if (retrySpo2Plan is CropPlanResult.Valid && retryPulsePlan is CropPlanResult.Valid) {
                val newSpo2Text = recognizePlannedRegion(frameBitmap, retrySpo2Plan.plan)
                val newPulseText = recognizePlannedRegion(frameBitmap, retryPulsePlan.plan)
                return OximeterOcrCycleResult(
                    spo2Parsed = OcrReadingParser.parseSpo2(newSpo2Text.text),
                    pulseParsed = OcrReadingParser.parsePulse(newPulseText.text),
                    spo2ObservedAnyText = newSpo2Text.text.isNotBlank(),
                    pulseObservedAnyText = newPulseText.text.isNotBlank(),
                    relocatedOximeterRegion = shiftedOximeter,
                    relocatedShiftDx = dxNorm,
                    relocatedShiftDy = dyNorm,
                )
            }
        }

        return OximeterOcrCycleResult(
            spo2Parsed = spo2Parsed,
            pulseParsed = pulseParsed,
            spo2ObservedAnyText = spo2HasText,
            pulseObservedAnyText = pulseHasText,
        )
    }

    /**
     * Backward-compatible entry point delegating to independent rotated regions.
     */
    suspend fun readOximeterRegions(
        frameBitmap: Bitmap,
        oximeterRegion: NormalizedRect,
        calibration: CalibrationConfig,
        allowExpandedRelocationSearch: Boolean,
    ): OximeterOcrCycleResult {
        val baseOximeter = NormalizedRegion.fromRect(
            regionId = CalibrationTarget.OXIMETER.regionId,
            rect = oximeterRegion,
            rotationDegrees = calibration.oximeter.rotationDegrees,
        )
        return readOximeterRegions(
            frameBitmap = frameBitmap,
            oximeterRegion = baseOximeter,
            spo2Region = calibration.spo2,
            pulseRegion = calibration.pulse,
            allowExpandedRelocationSearch = allowExpandedRelocationSearch,
        )
    }

    private suspend fun recognizePlannedRegion(
        frameBitmap: Bitmap,
        plan: CropPlan,
    ): Text {
        val prepared = BitmapRegionCropper.cropRotatedRegion(
            frameBitmap = frameBitmap,
            plan = plan,
            highContrastForOcr = true,
        )
        return try {
            recognizer.process(InputImage.fromBitmap(prepared, 0)).awaitResult()
        } finally {
            prepared.recycle()
        }
    }

    private fun inferRelocatedShift(
        expandedPlan: CropPlan,
        frameWidth: Int,
        frameHeight: Int,
        textResult: Text,
        referenceRegion: NormalizedRegion,
    ): Pair<Float, Float>? {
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

        val cropCenterX = (minX + maxX) * 0.5f
        val cropCenterY = (minY + maxY) * 0.5f
        val framePoint = RegionGeometry.cropPointToFramePoint(expandedPlan, cropCenterX, cropCenterY)

        val newCenterNormX = (framePoint.x / frameWidth.toFloat()).coerceIn(0f, 1f)
        val newCenterNormY = (framePoint.y / frameHeight.toFloat()).coerceIn(0f, 1f)

        val dx = newCenterNormX - referenceRegion.centerX
        val dy = newCenterNormY - referenceRegion.centerY
        return dx to dy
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
