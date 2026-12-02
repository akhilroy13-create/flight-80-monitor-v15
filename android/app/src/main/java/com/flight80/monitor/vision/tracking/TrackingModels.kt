package com.flight80.monitor.vision.tracking

import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.NormalizedRect
import kotlin.math.abs

enum class TrackingStatus(val label: String) {
    UNCONFIGURED("Not calibrated"),
    PAUSED("Paused"),
    LOCKED("Locked"),
    AUTO_CORRECTED("Auto-adjusted"),
    LOW_CONFIDENCE("Low confidence"),
    RECALIBRATION_NEEDED("Recalibration needed"),
}

data class RegionTrackingState(
    val status: TrackingStatus = TrackingStatus.UNCONFIGURED,
    val activeRegion: NormalizedRect,
    val confidence: Float = 0f,
    val consecutiveMisses: Int = 0,
    val detail: String = "Calibrate region before monitoring",
) {
    val needsRecalibration: Boolean
        get() = status == TrackingStatus.RECALIBRATION_NEEDED || status == TrackingStatus.LOW_CONFIDENCE
}

data class TrackingSnapshot(
    val baby: RegionTrackingState = RegionTrackingState(activeRegion = CalibrationConfig.DEFAULT_BABY_REGION),
    val activeMouthZone: NormalizedRect = CalibrationConfig.DEFAULT_BABY_REGION,
    val oximeter: RegionTrackingState = RegionTrackingState(activeRegion = CalibrationConfig.DEFAULT_OXIMETER_REGION),
    val framingShiftX: Float = 0f,
    val framingShiftY: Float = 0f,
    val framingConfidence: Float = 1f,
) {
    val showRecalibrationWarning: Boolean
        get() = baby.status == TrackingStatus.RECALIBRATION_NEEDED ||
            oximeter.status == TrackingStatus.RECALIBRATION_NEEDED

    val recalibrationWarningMessage: String?
        get() = when {
            baby.status == TrackingStatus.RECALIBRATION_NEEDED &&
                oximeter.status == TrackingStatus.RECALIBRATION_NEEDED ->
                "Baby and Flight-80 tracking confidence dropped. Open Calibrate to adjust regions."

            baby.status == TrackingStatus.RECALIBRATION_NEEDED ->
                "Baby tracking confidence is low or face moved outside the calibrated zone. Please check and recalibrate."

            oximeter.status == TrackingStatus.RECALIBRATION_NEEDED ->
                "Flight-80 oximeter display lost lock. Open Calibrate to reposition the oximeter box."

            else -> null
        }
}

data class FramingShiftEstimate(
    val dxNormalized: Float,
    val dyNormalized: Float,
    val confidence: Float,
)

/**
 * Estimates small global camera framing shifts (e.g., slight mount bump or vibration)
 * using a coarse downscaled luma grid (SAD block search) without heavy object detection.
 */
object CameraFramingEstimator {
    const val GRID_WIDTH = 48
    const val GRID_HEIGHT = 27
    private const val MAX_CELL_SHIFT = 4 // ~8.3% horizontal / ~14.8% vertical

    fun estimateShift(
        referenceLuma: FloatArray,
        currentLuma: FloatArray,
        width: Int = GRID_WIDTH,
        height: Int = GRID_HEIGHT,
    ): FramingShiftEstimate {
        if (referenceLuma.size != width * height || currentLuma.size != width * height) {
            return FramingShiftEstimate(0f, 0f, 0f)
        }

        val meanRef = referenceLuma.average().toFloat()
        val meanCur = currentLuma.average().toFloat()
        val brightnessDelta = meanCur - meanRef

        var bestDx = 0
        var bestDy = 0
        var bestSad = Float.MAX_VALUE
        var zeroShiftSad = Float.MAX_VALUE

        for (dy in -MAX_CELL_SHIFT..MAX_CELL_SHIFT) {
            for (dx in -MAX_CELL_SHIFT..MAX_CELL_SHIFT) {
                var sad = 0f
                var count = 0
                val yStart = MAX_CELL_SHIFT
                val yEnd = height - MAX_CELL_SHIFT
                val xStart = MAX_CELL_SHIFT
                val xEnd = width - MAX_CELL_SHIFT

                for (y in yStart until yEnd) {
                    val curY = y + dy
                    val refRow = y * width
                    val curRow = curY * width
                    for (x in xStart until xEnd) {
                        val refVal = referenceLuma[refRow + x] + brightnessDelta
                        val curVal = currentLuma[curRow + x + dx]
                        sad += abs(refVal - curVal)
                        count++
                    }
                }

                val avgSad = if (count > 0) sad / count else Float.MAX_VALUE
                if (dx == 0 && dy == 0) {
                    zeroShiftSad = avgSad
                }
                if (avgSad < bestSad) {
                    bestSad = avgSad
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        // Convert SAD (0..255 scale) to [0..1] similarity confidence
        val confidence = (1f - (bestSad / 45f)).coerceIn(0f, 1f)
        // Require meaningful improvement over zero-shift before applying offset
        val shouldApplyShift = (bestDx != 0 || bestDy != 0) &&
            bestSad < zeroShiftSad * 0.90f &&
            confidence >= 0.45f

        val finalDx = if (shouldApplyShift) -bestDx.toFloat() / width else 0f
        val finalDy = if (shouldApplyShift) -bestDy.toFloat() / height else 0f

        return FramingShiftEstimate(
            dxNormalized = finalDx.coerceIn(-0.10f, 0.10f),
            dyNormalized = finalDy.coerceIn(-0.10f, 0.10f),
            confidence = confidence,
        )
    }
}

/**
 * Pure-Kotlin tracking coordinator for saved regions, small framing corrections,
 * slight oximeter relocation, baby face relocation inside the baby region,
 * and recalibration warnings on tracking loss.
 */
class TrackingStateMachine(
    private val maxConsecutiveMisses: Int = DEFAULT_MAX_MISSES,
) {
    private var calibration: CalibrationConfig = CalibrationConfig()
    private var snapshot: TrackingSnapshot = TrackingSnapshot()

    fun configure(config: CalibrationConfig): TrackingSnapshot {
        calibration = config.normalized()
        snapshot = if (!calibration.isCalibrated) {
            TrackingSnapshot(
                baby = RegionTrackingState(
                    status = TrackingStatus.UNCONFIGURED,
                    activeRegion = calibration.babyRegion,
                    detail = "Calibrate Baby and Flight-80 regions to begin",
                ),
                activeMouthZone = calibration.babyRegion,
                oximeter = RegionTrackingState(
                    status = TrackingStatus.UNCONFIGURED,
                    activeRegion = calibration.oximeterRegion,
                    detail = "Calibrate Baby and Flight-80 regions to begin",
                ),
            )
        } else {
            TrackingSnapshot(
                baby = RegionTrackingState(
                    status = TrackingStatus.LOCKED,
                    activeRegion = calibration.babyRegion,
                    confidence = 1f,
                    detail = "Using calibrated baby region",
                ),
                activeMouthZone = defaultLowerFaceZone(calibration.babyRegion),
                oximeter = RegionTrackingState(
                    status = TrackingStatus.LOCKED,
                    activeRegion = calibration.oximeterRegion,
                    confidence = 1f,
                    detail = "Using calibrated Flight-80 region",
                ),
            )
        }
        return snapshot
    }

    fun currentSnapshot(): TrackingSnapshot = snapshot

    fun applyFramingEstimate(estimate: FramingShiftEstimate) {
        if (!calibration.isCalibrated) return
        val adjustedBaby = calibration.babyRegion.offsetClamped(estimate.dxNormalized, estimate.dyNormalized)
        val adjustedOximeter = calibration.oximeterRegion.offsetClamped(estimate.dxNormalized, estimate.dyNormalized)
        val isShifted = abs(estimate.dxNormalized) > 0.005f || abs(estimate.dyNormalized) > 0.005f

        snapshot = snapshot.copy(
            baby = snapshot.baby.copy(
                activeRegion = adjustedBaby,
                status = if (isShifted && snapshot.baby.consecutiveMisses == 0) {
                    TrackingStatus.AUTO_CORRECTED
                } else {
                    snapshot.baby.status
                },
            ),
            activeMouthZone = snapshot.activeMouthZone.offsetInside(
                bounds = adjustedBaby,
                dx = estimate.dxNormalized,
                dy = estimate.dyNormalized,
            ),
            oximeter = if (snapshot.oximeter.consecutiveMisses == 0 && !isShifted) {
                snapshot.oximeter
            } else {
                snapshot.oximeter.copy(activeRegion = adjustedOximeter)
            },
            framingShiftX = estimate.dxNormalized,
            framingShiftY = estimate.dyNormalized,
            framingConfidence = estimate.confidence,
        )
    }

    fun onOximeterObservation(
        hasValidReadingsOrLabels: Boolean,
        relocatedRegion: NormalizedRect? = null,
    ): RegionTrackingState {
        if (!calibration.isCalibrated) return snapshot.oximeter

        val updated = if (hasValidReadingsOrLabels) {
            val baseRegion = relocatedRegion ?: snapshot.oximeter.activeRegion
            val movedFromSaved = abs(baseRegion.centerX - calibration.oximeterRegion.centerX) > 0.015f ||
                abs(baseRegion.centerY - calibration.oximeterRegion.centerY) > 0.015f

            RegionTrackingState(
                status = if (movedFromSaved) TrackingStatus.AUTO_CORRECTED else TrackingStatus.LOCKED,
                activeRegion = baseRegion.clamped(),
                confidence = if (movedFromSaved) 0.85f else 1f,
                consecutiveMisses = 0,
                detail = if (movedFromSaved) {
                    "Auto-relocated slightly within frame"
                } else {
                    "Oximeter display locked"
                },
            )
        } else {
            val misses = snapshot.oximeter.consecutiveMisses + 1
            val status = when {
                misses >= maxConsecutiveMisses -> TrackingStatus.RECALIBRATION_NEEDED
                misses >= 2 -> TrackingStatus.LOW_CONFIDENCE
                else -> snapshot.oximeter.status
            }
            val confidence = (1f - misses.toFloat() / maxConsecutiveMisses).coerceIn(0f, 1f)
            RegionTrackingState(
                status = status,
                activeRegion = snapshot.oximeter.activeRegion,
                confidence = confidence,
                consecutiveMisses = misses,
                detail = when (status) {
                    TrackingStatus.RECALIBRATION_NEEDED -> "Oximeter not readable — recalibration needed"
                    TrackingStatus.LOW_CONFIDENCE -> "Oximeter visibility intermittent ($misses/$maxConsecutiveMisses)"
                    else -> "Searching calibrated oximeter region"
                },
            )
        }

        snapshot = snapshot.copy(oximeter = updated)
        return updated
    }

    fun onBabyObservation(
        faceOrAnchorDetected: Boolean,
        relocatedMouthZoneInFrame: NormalizedRect? = null,
        similarityConfidence: Float = 1f,
    ): RegionTrackingState {
        if (!calibration.isCalibrated) return snapshot.baby

        val boundedBaby = snapshot.baby.activeRegion
        val updated = if (faceOrAnchorDetected && similarityConfidence >= 0.45f) {
            val nextMouthZone = relocatedMouthZoneInFrame
                ?.let { clampInside(it, boundedBaby) }
                ?: snapshot.activeMouthZone.let { clampInside(it, boundedBaby) }

            val shiftedFromDefault = abs(nextMouthZone.centerX - boundedBaby.centerX) > 0.03f ||
                abs(nextMouthZone.centerY - defaultLowerFaceZone(boundedBaby).centerY) > 0.03f

            snapshot = snapshot.copy(activeMouthZone = nextMouthZone)
            RegionTrackingState(
                status = if (shiftedFromDefault) TrackingStatus.AUTO_CORRECTED else TrackingStatus.LOCKED,
                activeRegion = boundedBaby,
                confidence = similarityConfidence.coerceIn(0.45f, 1f),
                consecutiveMisses = 0,
                detail = if (shiftedFromDefault) {
                    "Face relocated inside baby region"
                } else {
                    "Baby region locked"
                },
            )
        } else {
            val misses = snapshot.baby.consecutiveMisses + 1
            val status = when {
                misses >= maxConsecutiveMisses -> TrackingStatus.RECALIBRATION_NEEDED
                misses >= 2 -> TrackingStatus.LOW_CONFIDENCE
                else -> snapshot.baby.status
            }
            RegionTrackingState(
                status = status,
                activeRegion = boundedBaby,
                confidence = (1f - misses.toFloat() / maxConsecutiveMisses).coerceIn(0f, 1f),
                consecutiveMisses = misses,
                detail = when (status) {
                    TrackingStatus.RECALIBRATION_NEEDED -> "Baby face confidence lost — check baby & recalibrate"
                    TrackingStatus.LOW_CONFIDENCE -> "Low baby tracking confidence ($misses/$maxConsecutiveMisses)"
                    else -> "Tracking baby region"
                },
            )
        }

        snapshot = snapshot.copy(baby = updated)
        return updated
    }

    fun markPaused(reason: String = "Camera disconnected"): TrackingSnapshot {
        snapshot = snapshot.copy(
            baby = snapshot.baby.copy(status = TrackingStatus.PAUSED, detail = reason),
            oximeter = snapshot.oximeter.copy(status = TrackingStatus.PAUSED, detail = reason),
        )
        return snapshot
    }

    private fun defaultLowerFaceZone(babyRegion: NormalizedRect): NormalizedRect {
        // Focus on the mouth, nose, chin and immediate bedding inside the calibrated baby region
        return babyRegion.resolveSubRegion(
            NormalizedRect(
                left = 0.16f,
                top = 0.30f,
                right = 0.84f,
                bottom = 0.90f,
            ),
        )
    }

    private fun clampInside(inner: NormalizedRect, outer: NormalizedRect): NormalizedRect {
        val left = inner.left.coerceIn(outer.left, outer.right - 0.04f)
        val top = inner.top.coerceIn(outer.top, outer.bottom - 0.04f)
        val right = inner.right.coerceIn(left + 0.04f, outer.right)
        val bottom = inner.bottom.coerceIn(top + 0.04f, outer.bottom)
        return NormalizedRect(left, top, right, bottom)
    }

    companion object {
        const val DEFAULT_MAX_MISSES = 4
    }
}
