package com.flight80.monitor.vision.tracking

import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.CalibrationTarget
import com.flight80.monitor.calibration.NormalizedRect
import com.flight80.monitor.calibration.NormalizedRegion
import com.flight80.monitor.calibration.RegionGeometry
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
    val rotatedRegion: NormalizedRegion? = null,
) {
    val activeRotatedRegion: NormalizedRegion
        get() = rotatedRegion ?: NormalizedRegion.fromRect("region", activeRegion, 0f)

    val needsRecalibration: Boolean
        get() = status == TrackingStatus.RECALIBRATION_NEEDED || status == TrackingStatus.LOW_CONFIDENCE
}

data class TrackingSnapshot(
    val baby: RegionTrackingState = RegionTrackingState(
        activeRegion = CalibrationConfig.DEFAULT_BABY_REGION,
        rotatedRegion = CalibrationConfig.DEFAULT_BABY,
    ),
    val activeMouthZone: NormalizedRect = CalibrationConfig.DEFAULT_BABY_REGION,
    val oximeter: RegionTrackingState = RegionTrackingState(
        activeRegion = CalibrationConfig.DEFAULT_OXIMETER_REGION,
        rotatedRegion = CalibrationConfig.DEFAULT_OXIMETER,
    ),
    val framingShiftX: Float = 0f,
    val framingShiftY: Float = 0f,
    val framingConfidence: Float = 1f,
    val activeMouthRegion: NormalizedRegion = CalibrationConfig.DEFAULT_BABY,
    val spo2: RegionTrackingState = RegionTrackingState(
        activeRegion = CalibrationConfig.DEFAULT_SPO2.toBoundingRect(),
        rotatedRegion = CalibrationConfig.DEFAULT_SPO2,
    ),
    val pulse: RegionTrackingState = RegionTrackingState(
        activeRegion = CalibrationConfig.DEFAULT_PULSE.toBoundingRect(),
        rotatedRegion = CalibrationConfig.DEFAULT_PULSE,
    ),
    val calibrationErrorMessage: String? = null,
) {
    val showRecalibrationWarning: Boolean
        get() = calibrationErrorMessage != null ||
            baby.status == TrackingStatus.RECALIBRATION_NEEDED ||
            oximeter.status == TrackingStatus.RECALIBRATION_NEEDED

    val recalibrationWarningMessage: String?
        get() = calibrationErrorMessage ?: when {
            baby.status == TrackingStatus.RECALIBRATION_NEEDED &&
                oximeter.status == TrackingStatus.RECALIBRATION_NEEDED ->
                "Baby and Flight-80 tracking confidence dropped. Open Calibrate to adjust regions."

            baby.status == TrackingStatus.RECALIBRATION_NEEDED ->
                "Baby tracking confidence is low or face moved outside the calibrated zone. Please check and recalibrate."

            oximeter.status == TrackingStatus.RECALIBRATION_NEEDED ->
                "Flight-80 oximeter display lost lock. Open Calibrate to reposition the oximeter or SpO2/Pulse regions."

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
 * Pure-Kotlin tracking coordinator for all 4 independently calibrated rotated regions
 * (Baby, Flight-80 display, SpO2, Pulse), small framing corrections, slight oximeter
 * relocation, baby face relocation inside the baby region, and recalibration warnings.
 */
class TrackingStateMachine(
    private val maxConsecutiveMisses: Int = DEFAULT_MAX_MISSES,
) {
    private var calibration: CalibrationConfig = CalibrationConfig()
    private var snapshot: TrackingSnapshot = TrackingSnapshot()

    fun configure(config: CalibrationConfig): TrackingSnapshot {
        calibration = config
        val validation = if (config.isCalibrated) {
            RegionGeometry.validateCalibration(config, frameWidth = 1600, frameHeight = 900)
        } else {
            null
        }

        snapshot = if (!calibration.isCalibrated) {
            TrackingSnapshot(
                baby = RegionTrackingState(
                    status = TrackingStatus.UNCONFIGURED,
                    activeRegion = calibration.baby.toBoundingRect(),
                    rotatedRegion = calibration.baby,
                    detail = "Calibrate Baby, Flight-80, SpO2 and Pulse regions to begin",
                ),
                activeMouthZone = calibration.baby.toBoundingRect(),
                activeMouthRegion = calibration.baby,
                oximeter = RegionTrackingState(
                    status = TrackingStatus.UNCONFIGURED,
                    activeRegion = calibration.oximeter.toBoundingRect(),
                    rotatedRegion = calibration.oximeter,
                    detail = "Calibrate Baby, Flight-80, SpO2 and Pulse regions to begin",
                ),
                spo2 = RegionTrackingState(
                    status = TrackingStatus.UNCONFIGURED,
                    activeRegion = calibration.spo2.toBoundingRect(),
                    rotatedRegion = calibration.spo2,
                    detail = "Calibrate SpO2 region to begin",
                ),
                pulse = RegionTrackingState(
                    status = TrackingStatus.UNCONFIGURED,
                    activeRegion = calibration.pulse.toBoundingRect(),
                    rotatedRegion = calibration.pulse,
                    detail = "Calibrate Pulse region to begin",
                ),
                calibrationErrorMessage = null,
            )
        } else if (validation != null && !validation.isValid) {
            val errorMsg = validation.firstErrorMessage ?: "Invalid calibration region bounds."
            TrackingSnapshot(
                baby = RegionTrackingState(
                    status = TrackingStatus.RECALIBRATION_NEEDED,
                    activeRegion = calibration.baby.toBoundingRect(),
                    rotatedRegion = calibration.baby,
                    detail = errorMsg,
                ),
                activeMouthZone = calibration.baby.toBoundingRect(),
                activeMouthRegion = calibration.baby,
                oximeter = RegionTrackingState(
                    status = TrackingStatus.RECALIBRATION_NEEDED,
                    activeRegion = calibration.oximeter.toBoundingRect(),
                    rotatedRegion = calibration.oximeter,
                    detail = errorMsg,
                ),
                spo2 = RegionTrackingState(
                    status = TrackingStatus.RECALIBRATION_NEEDED,
                    activeRegion = calibration.spo2.toBoundingRect(),
                    rotatedRegion = calibration.spo2,
                    detail = errorMsg,
                ),
                pulse = RegionTrackingState(
                    status = TrackingStatus.RECALIBRATION_NEEDED,
                    activeRegion = calibration.pulse.toBoundingRect(),
                    rotatedRegion = calibration.pulse,
                    detail = errorMsg,
                ),
                calibrationErrorMessage = errorMsg,
            )
        } else {
            val initialMouthRegion = defaultLowerFaceRegion(calibration.baby)
            TrackingSnapshot(
                baby = RegionTrackingState(
                    status = TrackingStatus.LOCKED,
                    activeRegion = calibration.baby.toBoundingRect(),
                    rotatedRegion = calibration.baby,
                    confidence = 1f,
                    detail = "Using calibrated baby region (${calibration.baby.rotationDegrees.toInt()}°)",
                ),
                activeMouthZone = initialMouthRegion.toBoundingRect(),
                activeMouthRegion = initialMouthRegion,
                oximeter = RegionTrackingState(
                    status = TrackingStatus.LOCKED,
                    activeRegion = calibration.oximeter.toBoundingRect(),
                    rotatedRegion = calibration.oximeter,
                    confidence = 1f,
                    detail = "Using calibrated Flight-80 region (${calibration.oximeter.rotationDegrees.toInt()}°)",
                ),
                spo2 = RegionTrackingState(
                    status = TrackingStatus.LOCKED,
                    activeRegion = calibration.spo2.toBoundingRect(),
                    rotatedRegion = calibration.spo2,
                    confidence = 1f,
                    detail = "SpO2 region (${calibration.spo2.rotationDegrees.toInt()}°)",
                ),
                pulse = RegionTrackingState(
                    status = TrackingStatus.LOCKED,
                    activeRegion = calibration.pulse.toBoundingRect(),
                    rotatedRegion = calibration.pulse,
                    confidence = 1f,
                    detail = "Pulse region (${calibration.pulse.rotationDegrees.toInt()}°)",
                ),
                calibrationErrorMessage = null,
            )
        }
        return snapshot
    }

    fun currentSnapshot(): TrackingSnapshot = snapshot

    fun markCalibrationError(reason: String): TrackingSnapshot {
        snapshot = snapshot.copy(
            calibrationErrorMessage = reason,
            oximeter = snapshot.oximeter.copy(
                status = TrackingStatus.RECALIBRATION_NEEDED,
                detail = reason,
            ),
        )
        return snapshot
    }

    fun applyFramingEstimate(estimate: FramingShiftEstimate) {
        if (!calibration.isCalibrated || snapshot.calibrationErrorMessage != null) return
        val adjustedBaby = calibration.baby.offsetClamped(estimate.dxNormalized, estimate.dyNormalized)
        val adjustedOx = calibration.oximeter.offsetClamped(estimate.dxNormalized, estimate.dyNormalized)
        val adjustedSpo2 = calibration.spo2.offsetClamped(estimate.dxNormalized, estimate.dyNormalized)
        val adjustedPulse = calibration.pulse.offsetClamped(estimate.dxNormalized, estimate.dyNormalized)
        val isShifted = abs(estimate.dxNormalized) > 0.005f || abs(estimate.dyNormalized) > 0.005f

        val adjustedMouthRegion = snapshot.activeMouthRegion.copy(
            centerX = (snapshot.activeMouthRegion.centerX + estimate.dxNormalized)
                .coerceIn(adjustedBaby.toBoundingRect().left, adjustedBaby.toBoundingRect().right),
            centerY = (snapshot.activeMouthRegion.centerY + estimate.dyNormalized)
                .coerceIn(adjustedBaby.toBoundingRect().top, adjustedBaby.toBoundingRect().bottom),
            rotationDegrees = adjustedBaby.rotationDegrees,
        )

        snapshot = snapshot.copy(
            baby = snapshot.baby.copy(
                activeRegion = adjustedBaby.toBoundingRect(),
                rotatedRegion = adjustedBaby,
                status = if (isShifted && snapshot.baby.consecutiveMisses == 0) {
                    TrackingStatus.AUTO_CORRECTED
                } else {
                    snapshot.baby.status
                },
            ),
            activeMouthZone = adjustedMouthRegion.toBoundingRect(),
            activeMouthRegion = adjustedMouthRegion,
            oximeter = if (snapshot.oximeter.consecutiveMisses == 0 && !isShifted) {
                snapshot.oximeter
            } else {
                snapshot.oximeter.copy(
                    activeRegion = adjustedOx.toBoundingRect(),
                    rotatedRegion = adjustedOx,
                )
            },
            spo2 = if (snapshot.oximeter.consecutiveMisses == 0 && !isShifted) {
                snapshot.spo2
            } else {
                snapshot.spo2.copy(
                    activeRegion = adjustedSpo2.toBoundingRect(),
                    rotatedRegion = adjustedSpo2,
                )
            },
            pulse = if (snapshot.oximeter.consecutiveMisses == 0 && !isShifted) {
                snapshot.pulse
            } else {
                snapshot.pulse.copy(
                    activeRegion = adjustedPulse.toBoundingRect(),
                    rotatedRegion = adjustedPulse,
                )
            },
            framingShiftX = estimate.dxNormalized,
            framingShiftY = estimate.dyNormalized,
            framingConfidence = estimate.confidence,
        )
    }

    fun onOximeterObservation(
        hasValidReadingsOrLabels: Boolean,
        relocatedRegion: NormalizedRegion? = null,
        relocatedShiftDx: Float = 0f,
        relocatedShiftDy: Float = 0f,
        calibrationError: String? = null,
    ): RegionTrackingState {
        if (!calibration.isCalibrated) return snapshot.oximeter
        if (calibrationError != null) {
            val invalidState = RegionTrackingState(
                status = TrackingStatus.RECALIBRATION_NEEDED,
                activeRegion = snapshot.oximeter.activeRegion,
                rotatedRegion = snapshot.oximeter.rotatedRegion,
                confidence = 0f,
                consecutiveMisses = maxConsecutiveMisses,
                detail = calibrationError,
            )
            snapshot = snapshot.copy(
                oximeter = invalidState,
                calibrationErrorMessage = calibrationError,
            )
            return invalidState
        }

        val updated = if (hasValidReadingsOrLabels) {
            val baseRotated = relocatedRegion ?: snapshot.oximeter.activeRotatedRegion
            val hasShift = relocatedRegion != null &&
                (abs(relocatedShiftDx) > 0.001f || abs(relocatedShiftDy) > 0.001f)
            val updatedSpo2 = if (hasShift) {
                snapshot.spo2.activeRotatedRegion.offsetClamped(relocatedShiftDx, relocatedShiftDy)
            } else {
                snapshot.spo2.activeRotatedRegion
            }
            val updatedPulse = if (hasShift) {
                snapshot.pulse.activeRotatedRegion.offsetClamped(relocatedShiftDx, relocatedShiftDy)
            } else {
                snapshot.pulse.activeRotatedRegion
            }

            val movedFromSaved = abs(baseRotated.centerX - calibration.oximeter.centerX) > 0.015f ||
                abs(baseRotated.centerY - calibration.oximeter.centerY) > 0.015f

            val status = if (movedFromSaved) TrackingStatus.AUTO_CORRECTED else TrackingStatus.LOCKED
            snapshot = snapshot.copy(
                spo2 = snapshot.spo2.copy(
                    status = status,
                    activeRegion = updatedSpo2.toBoundingRect(),
                    rotatedRegion = updatedSpo2,
                    confidence = if (movedFromSaved) 0.85f else 1f,
                    consecutiveMisses = 0,
                ),
                pulse = snapshot.pulse.copy(
                    status = status,
                    activeRegion = updatedPulse.toBoundingRect(),
                    rotatedRegion = updatedPulse,
                    confidence = if (movedFromSaved) 0.85f else 1f,
                    consecutiveMisses = 0,
                ),
                calibrationErrorMessage = null,
            )

            RegionTrackingState(
                status = status,
                activeRegion = baseRotated.toBoundingRect(),
                rotatedRegion = baseRotated,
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
                rotatedRegion = snapshot.oximeter.rotatedRegion,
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

    fun onOximeterObservation(
        hasValidReadingsOrLabels: Boolean,
        relocatedRect: NormalizedRect,
    ): RegionTrackingState {
        return onOximeterObservation(
            hasValidReadingsOrLabels = hasValidReadingsOrLabels,
            relocatedRegion = NormalizedRegion.fromRect(
                regionId = CalibrationTarget.OXIMETER.regionId,
                rect = relocatedRect,
                rotationDegrees = calibration.oximeter.rotationDegrees,
            ),
        )
    }

    fun onBabyObservation(
        faceOrAnchorDetected: Boolean,
        relocatedMouthZoneInFrame: NormalizedRect? = null,
        similarityConfidence: Float = 1f,
        relocatedMouthRegionInFrame: NormalizedRegion? = null,
        calibrationError: String? = null,
    ): RegionTrackingState {
        if (!calibration.isCalibrated) return snapshot.baby
        if (calibrationError != null) {
            val invalidBaby = RegionTrackingState(
                status = TrackingStatus.RECALIBRATION_NEEDED,
                activeRegion = snapshot.baby.activeRegion,
                rotatedRegion = snapshot.baby.rotatedRegion,
                confidence = 0f,
                consecutiveMisses = maxConsecutiveMisses,
                detail = calibrationError,
            )
            snapshot = snapshot.copy(
                baby = invalidBaby,
                calibrationErrorMessage = calibrationError,
            )
            return invalidBaby
        }

        val babyRot = snapshot.baby.activeRotatedRegion
        val boundedBaby = babyRot.toBoundingRect()
        val updated = if (faceOrAnchorDetected && similarityConfidence >= 0.45f) {
            val nextMouthRegion = relocatedMouthRegionInFrame
                ?.let { clampRegionInside(it, boundedBaby, babyRot.rotationDegrees) }
                ?: relocatedMouthZoneInFrame?.let {
                    NormalizedRegion.fromRect("mouth_zone", clampInside(it, boundedBaby), babyRot.rotationDegrees)
                }
                ?: clampRegionInside(snapshot.activeMouthRegion, boundedBaby, babyRot.rotationDegrees)

            val nextMouthZone = nextMouthRegion.toBoundingRect()

            val shiftedFromDefault = abs(nextMouthZone.centerX - boundedBaby.centerX) > 0.03f ||
                abs(nextMouthZone.centerY - defaultLowerFaceZone(boundedBaby).centerY) > 0.03f

            snapshot = snapshot.copy(
                activeMouthZone = nextMouthZone,
                activeMouthRegion = nextMouthRegion,
            )
            RegionTrackingState(
                status = if (shiftedFromDefault) TrackingStatus.AUTO_CORRECTED else TrackingStatus.LOCKED,
                activeRegion = boundedBaby,
                rotatedRegion = babyRot,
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
                rotatedRegion = babyRot,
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
            spo2 = snapshot.spo2.copy(status = TrackingStatus.PAUSED, detail = reason),
            pulse = snapshot.pulse.copy(status = TrackingStatus.PAUSED, detail = reason),
        )
        return snapshot
    }

    private fun defaultLowerFaceZone(babyRegion: NormalizedRect): NormalizedRect {
        return babyRegion.resolveSubRegion(
            NormalizedRect(
                left = 0.16f,
                top = 0.30f,
                right = 0.84f,
                bottom = 0.90f,
            ),
        )
    }

    private fun defaultLowerFaceRegion(baby: NormalizedRegion): NormalizedRegion {
        val shifted = RegionGeometry.rotateOffsetPx(
            dx = 0f,
            dy = baby.height * 0.10f,
            degrees = baby.rotationDegrees,
        )
        return NormalizedRegion(
            regionId = "mouth_zone",
            centerX = (baby.centerX + shifted.x).coerceIn(0f, 1f),
            centerY = (baby.centerY + shifted.y).coerceIn(0f, 1f),
            width = (baby.width * 0.68f).coerceAtLeast(NormalizedRegion.MIN_SUB_REGION_SIZE),
            height = (baby.height * 0.58f).coerceAtLeast(NormalizedRegion.MIN_SUB_REGION_SIZE),
            rotationDegrees = baby.rotationDegrees,
        )
    }

    private fun clampRegionInside(
        inner: NormalizedRegion,
        outerBounds: NormalizedRect,
        rotationDegrees: Float,
    ): NormalizedRegion {
        val w = inner.width.coerceIn(0.04f, outerBounds.width)
        val h = inner.height.coerceIn(0.04f, outerBounds.height)
        val cx = inner.centerX.coerceIn(outerBounds.left + 0.02f, (outerBounds.right - 0.02f).coerceAtLeast(outerBounds.left + 0.02f))
        val cy = inner.centerY.coerceIn(outerBounds.top + 0.02f, (outerBounds.bottom - 0.02f).coerceAtLeast(outerBounds.top + 0.02f))
        return inner.copy(
            centerX = cx,
            centerY = cy,
            width = w,
            height = h,
            rotationDegrees = rotationDegrees,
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
