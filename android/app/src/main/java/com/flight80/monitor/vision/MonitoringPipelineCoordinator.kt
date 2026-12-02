package com.flight80.monitor.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.NormalizedRect
import com.flight80.monitor.calibration.NormalizedRegion
import com.flight80.monitor.calibration.RegionGeometry
import com.flight80.monitor.vision.fluid.FluidChangeDetector
import com.flight80.monitor.vision.fluid.FluidDetectionResult
import com.flight80.monitor.vision.ocr.ConsecutiveFrameValidator
import com.flight80.monitor.vision.ocr.MlKitOcrEngine
import com.flight80.monitor.vision.ocr.OcrSnapshot
import com.flight80.monitor.vision.ocr.ParsedOcrMetric
import com.flight80.monitor.vision.tracking.CameraFramingEstimator
import com.flight80.monitor.vision.tracking.MlKitFaceRelocator
import com.flight80.monitor.vision.tracking.TrackingSnapshot
import com.flight80.monitor.vision.tracking.TrackingStateMachine
import com.flight80.monitor.vision.tracking.TrackingStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

data class FrameMonitoringUpdate(
    val tracking: TrackingSnapshot,
    val ocr: OcrSnapshot,
    val fluidResult: FluidDetectionResult,
    val timestampMs: Long,
)

/**
 * Coordinates on-device frame analysis off the Main thread:
 * - Validates calibrated rotated regions against live frame dimensions
 * - Global framing shift check (coarse 48x27 luma grid)
 * - Rotated baby region similarity check + on-demand / low-cadence ML Kit face relocation
 * - Independent rotated SpO2 & Pulse ML Kit Text Recognition + consecutive-frame validation
 * - Experimental mouth/nose/chin & bedding visual fluid change detection on rotated crop
 */
class MonitoringPipelineCoordinator(
    private val ocrEngine: MlKitOcrEngine = MlKitOcrEngine(),
    private val faceRelocator: MlKitFaceRelocator = MlKitFaceRelocator(),
    private val fluidDetector: FluidChangeDetector = FluidChangeDetector(),
    private val trackingStateMachine: TrackingStateMachine = TrackingStateMachine(),
) {
    private val spo2Validator = ConsecutiveFrameValidator(
        label = "SpO2",
        unit = "%",
        requiredConsecutiveFrames = 2,
        maxStepDelta = 3,
    )
    private val pulseValidator = ConsecutiveFrameValidator(
        label = "Pulse",
        unit = "bpm",
        requiredConsecutiveFrames = 2,
        maxStepDelta = 8,
    )

    private var calibration: CalibrationConfig = CalibrationConfig()
    private var referenceFrameLuma: FloatArray? = null
    private var referenceBabyLuma: FloatArray? = null
    private var cycleCounter: Long = 0L
    private var lastOcrSnapshot: OcrSnapshot = OcrSnapshot()

    fun configureCalibration(config: CalibrationConfig): TrackingSnapshot {
        calibration = config
        referenceFrameLuma = null
        referenceBabyLuma = null
        cycleCounter = 0L
        fluidDetector.reset()
        lastOcrSnapshot = OcrSnapshot(
            spo2 = spo2Validator.reset(),
            pulse = pulseValidator.reset(),
        )
        return trackingStateMachine.configure(calibration)
    }

    fun onStreamDisconnected(reason: String = "Camera disconnected"): Pair<TrackingSnapshot, OcrSnapshot> {
        referenceFrameLuma = null
        referenceBabyLuma = null
        fluidDetector.reset()
        val tracking = trackingStateMachine.markPaused(reason)
        val ocr = OcrSnapshot(
            spo2 = spo2Validator.reset(),
            pulse = pulseValidator.reset(),
        )
        lastOcrSnapshot = ocr
        return tracking to ocr
    }

    suspend fun processFrame(
        frameBitmap: Bitmap,
        timestampMs: Long,
    ): FrameMonitoringUpdate = withContext(Dispatchers.Default) {
        try {
            cycleCounter++

            if (!calibration.isCalibrated) {
                return@withContext FrameMonitoringUpdate(
                    tracking = trackingStateMachine.currentSnapshot(),
                    ocr = lastOcrSnapshot,
                    fluidResult = inactiveFluidResult(),
                    timestampMs = timestampMs,
                )
            }

            // 0. Validate calibrated regions against actual frame dimensions before cropping
            val validation = RegionGeometry.validateCalibration(
                config = calibration,
                frameWidth = frameBitmap.width,
                frameHeight = frameBitmap.height,
            )
            if (!validation.isValid) {
                val errorReason = validation.firstErrorMessage ?: "Invalid calibration region bounds."
                fluidDetector.reset()
                val errorTracking = trackingStateMachine.markCalibrationError(errorReason)
                val errorOcr = OcrSnapshot(
                    spo2 = spo2Validator.markTrackingLost(),
                    pulse = pulseValidator.markTrackingLost(),
                    calibrationError = errorReason,
                )
                lastOcrSnapshot = errorOcr
                return@withContext FrameMonitoringUpdate(
                    tracking = errorTracking,
                    ocr = errorOcr,
                    fluidResult = inactiveFluidResult(),
                    timestampMs = timestampMs,
                )
            }

            // 1. Coarse global framing estimation every 2nd cycle
            val currentFrameLuma = sampleFullFrameLumaGrid(
                bitmap = frameBitmap,
                gridW = CameraFramingEstimator.GRID_WIDTH,
                gridH = CameraFramingEstimator.GRID_HEIGHT,
            )
            val baseFrameLuma = referenceFrameLuma
            if (baseFrameLuma == null) {
                referenceFrameLuma = currentFrameLuma
            } else if (cycleCounter % 2L == 0L) {
                val shift = CameraFramingEstimator.estimateShift(baseFrameLuma, currentFrameLuma)
                trackingStateMachine.applyFramingEstimate(shift)
            }

            // 2. Rotated baby region tracking: cheap luma similarity first; ML Kit FaceDetection on start,
            //    when similarity drops, or low-cadence periodic refresh (every 10 cycles)
            val activeBabyRegion = trackingStateMachine.currentSnapshot().baby.activeRotatedRegion
            val currentBabyLuma = sampleRotatedLumaGrid(
                bitmap = frameBitmap,
                region = activeBabyRegion,
                gridW = BABY_ANCHOR_GRID,
                gridH = BABY_ANCHOR_GRID,
            )

            val babySimilarity = if (currentBabyLuma == null) {
                0f
            } else {
                val baseBabyLuma = referenceBabyLuma
                if (baseBabyLuma == null) {
                    referenceBabyLuma = currentBabyLuma
                    1f
                } else {
                    computeNormalizedSimilarity(baseBabyLuma, currentBabyLuma)
                }
            }

            val shouldRunFaceRelocation = cycleCounter == 1L ||
                babySimilarity < 0.68f ||
                cycleCounter % FACE_RELOCATE_INTERVAL_CYCLES == 0L

            if (shouldRunFaceRelocation) {
                val faceResult = faceRelocator.locateWithinBabyRegion(frameBitmap, activeBabyRegion)
                if (faceResult.calibrationError != null) {
                    trackingStateMachine.onBabyObservation(
                        faceOrAnchorDetected = false,
                        calibrationError = faceResult.calibrationError,
                    )
                } else if (faceResult.faceDetected) {
                    if (currentBabyLuma != null) {
                        referenceBabyLuma = currentBabyLuma
                    }
                    trackingStateMachine.onBabyObservation(
                        faceOrAnchorDetected = true,
                        relocatedMouthZoneInFrame = faceResult.mouthAndBeddingZoneInFrame,
                        relocatedMouthRegionInFrame = faceResult.mouthAndBeddingRegionInFrame,
                        similarityConfidence = faceResult.confidence,
                    )
                } else {
                    trackingStateMachine.onBabyObservation(
                        faceOrAnchorDetected = babySimilarity >= 0.55f,
                        relocatedMouthZoneInFrame = null,
                        similarityConfidence = babySimilarity,
                    )
                }
            } else {
                trackingStateMachine.onBabyObservation(
                    faceOrAnchorDetected = babySimilarity >= 0.55f,
                    relocatedMouthZoneInFrame = null,
                    similarityConfidence = babySimilarity,
                )
            }

            // 3. Experimental baby visual monitoring inside active rotated mouth/nose/chin + bedding zone
            val trackingAfterBaby = trackingStateMachine.currentSnapshot()
            val fluidResult = if (trackingAfterBaby.baby.status == TrackingStatus.RECALIBRATION_NEEDED) {
                fluidDetector.reset()
                inactiveFluidResult()
            } else {
                val sampledZone = sampleRotatedArgbGrid(
                    bitmap = frameBitmap,
                    region = trackingAfterBaby.activeMouthRegion,
                    gridSize = FluidChangeDetector.DEFAULT_GRID_SIZE,
                )
                if (sampledZone != null) {
                    fluidDetector.analyzeSampledArgb(sampledZone)
                } else {
                    fluidDetector.reset()
                    inactiveFluidResult()
                }
            }

            // 4. Separate independent rotated SpO2 & Pulse OCR + slight oximeter relocation on misses
            val snapshotBeforeOcr = trackingStateMachine.currentSnapshot()
            val oximeterStateBefore = snapshotBeforeOcr.oximeter
            val allowExpandedOcr = oximeterStateBefore.consecutiveMisses >= 1 &&
                (cycleCounter % 2L == 1L)

            val ocrCycle = ocrEngine.readOximeterRegions(
                frameBitmap = frameBitmap,
                oximeterRegion = oximeterStateBefore.activeRotatedRegion,
                spo2Region = snapshotBeforeOcr.spo2.activeRotatedRegion,
                pulseRegion = snapshotBeforeOcr.pulse.activeRotatedRegion,
                allowExpandedRelocationSearch = allowExpandedOcr,
            )

            val hasOximeterSignal = ocrCycle.calibrationError == null && (
                ocrCycle.spo2Parsed is ParsedOcrMetric.Valid ||
                    ocrCycle.pulseParsed is ParsedOcrMetric.Valid ||
                    ocrCycle.spo2ObservedAnyText ||
                    ocrCycle.pulseObservedAnyText
                )

            val updatedOximeter = trackingStateMachine.onOximeterObservation(
                hasValidReadingsOrLabels = hasOximeterSignal,
                relocatedRegion = ocrCycle.relocatedOximeterRegion,
                relocatedShiftDx = ocrCycle.relocatedShiftDx,
                relocatedShiftDy = ocrCycle.relocatedShiftDy,
                calibrationError = ocrCycle.calibrationError,
            )

            val updatedOcrSnapshot = if (ocrCycle.calibrationError != null) {
                OcrSnapshot(
                    spo2 = spo2Validator.markTrackingLost(),
                    pulse = pulseValidator.markTrackingLost(),
                    spo2TextObserved = false,
                    pulseTextObserved = false,
                    calibrationError = ocrCycle.calibrationError,
                )
            } else if (updatedOximeter.status == TrackingStatus.RECALIBRATION_NEEDED) {
                OcrSnapshot(
                    spo2 = spo2Validator.markTrackingLost(),
                    pulse = pulseValidator.markTrackingLost(),
                    spo2TextObserved = false,
                    pulseTextObserved = false,
                )
            } else {
                OcrSnapshot(
                    spo2 = spo2Validator.submit(ocrCycle.spo2Parsed, timestampMs),
                    pulse = pulseValidator.submit(ocrCycle.pulseParsed, timestampMs),
                    spo2TextObserved = ocrCycle.spo2ObservedAnyText,
                    pulseTextObserved = ocrCycle.pulseObservedAnyText,
                )
            }

            lastOcrSnapshot = updatedOcrSnapshot

            FrameMonitoringUpdate(
                tracking = trackingStateMachine.currentSnapshot(),
                ocr = updatedOcrSnapshot,
                fluidResult = fluidResult,
                timestampMs = timestampMs,
            )
        } finally {
            frameBitmap.recycle()
        }
    }

    private fun inactiveFluidResult(): FluidDetectionResult = FluidDetectionResult(
        possibleFluidDetected = false,
        changedAreaFraction = 0f,
        contiguousClusterFraction = 0f,
        globalLightingRatio = 1f,
        consecutiveDetections = 0,
        isBaselineReady = false,
    )

    private fun sampleFullFrameLumaGrid(
        bitmap: Bitmap,
        gridW: Int,
        gridH: Int,
    ): FloatArray {
        val scaled = Bitmap.createBitmap(gridW, gridH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(scaled)
        canvas.drawBitmap(
            bitmap,
            Rect(0, 0, bitmap.width, bitmap.height),
            Rect(0, 0, gridW, gridH),
            null,
        )
        val pixels = IntArray(gridW * gridH)
        scaled.getPixels(pixels, 0, gridW, 0, 0, gridW, gridH)
        scaled.recycle()
        return pixelsToLuma(pixels)
    }

    private fun sampleRotatedLumaGrid(
        bitmap: Bitmap,
        region: NormalizedRegion,
        gridW: Int,
        gridH: Int,
    ): FloatArray? {
        val scaled = BitmapRegionCropper.cropRegionToExactGrid(
            frameBitmap = bitmap,
            region = region,
            gridW = gridW,
            gridH = gridH,
            minSizeNorm = NormalizedRegion.MIN_REGION_SIZE,
        ) ?: return null
        val pixels = IntArray(gridW * gridH)
        scaled.getPixels(pixels, 0, gridW, 0, 0, gridW, gridH)
        scaled.recycle()
        return pixelsToLuma(pixels)
    }

    private fun sampleRotatedArgbGrid(
        bitmap: Bitmap,
        region: NormalizedRegion,
        gridSize: Int,
    ): IntArray? {
        val scaled = BitmapRegionCropper.cropRegionToExactGrid(
            frameBitmap = bitmap,
            region = region,
            gridW = gridSize,
            gridH = gridSize,
            minSizeNorm = 0.04f,
        ) ?: return null
        val pixels = IntArray(gridSize * gridSize)
        scaled.getPixels(pixels, 0, gridSize, 0, 0, gridSize, gridSize)
        scaled.recycle()
        return pixels
    }

    private fun pixelsToLuma(pixels: IntArray): FloatArray {
        val luma = FloatArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            luma[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }
        return luma
    }

    private fun computeNormalizedSimilarity(reference: FloatArray, current: FloatArray): Float {
        if (reference.size != current.size || reference.isEmpty()) return 0f
        val delta = current.average().toFloat() - reference.average().toFloat()
        var mad = 0f
        for (i in reference.indices) {
            mad += abs((reference[i] + delta) - current[i])
        }
        mad /= reference.size
        return (1f - mad / 55f).coerceIn(0f, 1f)
    }

    fun close() {
        ocrEngine.close()
        faceRelocator.close()
    }

    companion object {
        private const val BABY_ANCHOR_GRID = 24
        private const val FACE_RELOCATE_INTERVAL_CYCLES = 10L
    }
}
