package com.flight80.monitor.vision.tracking

import com.flight80.monitor.alerts.MovementSensitivity
import kotlin.math.abs
import kotlin.math.hypot

enum class BabyMovementState(val label: String, val isNotableMotion: Boolean, val isVisibilityIssue: Boolean) {
    DISABLED("Disabled by settings", isNotableMotion = false, isVisibilityIssue = false),
    INITIALIZING("Initializing visual baseline", isNotableMotion = false, isVisibilityIssue = false),
    NO_OBSERVABLE_MOVEMENT("No observable movement", isNotableMotion = false, isVisibilityIssue = false),
    SMALL_HEAD_MOVEMENT("Small head movement", isNotableMotion = true, isVisibilityIssue = false),
    RAPID_REPEATED_HEAD_MOVEMENT("Rapid / repeated head movement", isNotableMotion = true, isVisibilityIssue = false),
    LARGER_BODY_MOVEMENT("Larger baby movement", isNotableMotion = true, isVisibilityIssue = false),
    FACE_OUTSIDE_REGION("Face outside calibrated zone", isNotableMotion = false, isVisibilityIssue = true),
    TRACKING_LOST("Baby visual tracking lost", isNotableMotion = false, isVisibilityIssue = true),
    CAMERA_OBSTRUCTION_OR_LOW_VISIBILITY("Camera obstructed or low visibility", isNotableMotion = false, isVisibilityIssue = true),
}

data class FacePosePoint(
    val centerXNorm: Float,
    val centerYNorm: Float,
    val faceWidthNorm: Float,
    val timestampMs: Long,
)

data class BabyMovementObservation(
    val state: BabyMovementState = BabyMovementState.INITIALIZING,
    val confidence: Float = 0f,
    val headDisplacementRatio: Float = 0f,
    val regionMotionScore: Float = 0f,
    val repeatedHeadOscillations: Int = 0,
    val detail: String = "Experimental visual assistance — does not detect breathing or apnea.",
    val shouldNotifyUser: Boolean = false,
)

/**
 * Pure-Kotlin multi-frame temporal baby movement analyzer.
 * Compensates for global lighting drift, minor video compression noise, and small global
 * camera mount shifts while distinguishing head motion, larger body motion, tracking loss,
 * and camera obstruction. Never claims breathing, apnea, choking, or "baby is safe".
 */
class BabyMovementAnalyzer(
    private val historyWindowSize: Int = 6,
) {
    private val motionHistory = ArrayDeque<Float>()
    private val headDisplacementHistory = ArrayDeque<Float>()
    private val recentHeadAngles = ArrayDeque<Pair<Float, Float>>()
    private var previousFacePose: FacePosePoint? = null
    private var consecutiveLowVisibilityFrames = 0
    private var consecutiveTrackingLossFrames = 0
    private var consecutiveFaceOutsideFrames = 0

    fun reset() {
        motionHistory.clear()
        headDisplacementHistory.clear()
        recentHeadAngles.clear()
        previousFacePose = null
        consecutiveLowVisibilityFrames = 0
        consecutiveTrackingLossFrames = 0
        consecutiveFaceOutsideFrames = 0
    }

    fun analyzeFrame(
        referenceBabyLuma: FloatArray?,
        currentBabyLuma: FloatArray?,
        facePose: FacePosePoint?,
        faceDetected: Boolean,
        faceInsideCalibratedZone: Boolean,
        globalCameraShiftNorm: Float,
        babyTrackingStatus: TrackingStatus,
        sensitivity: MovementSensitivity,
        timestampMs: Long,
    ): BabyMovementObservation {
        // 1. Check obstruction / low-contrast / blocked view in baby region
        if (currentBabyLuma == null || currentBabyLuma.isEmpty()) {
            consecutiveTrackingLossFrames++
            return BabyMovementObservation(
                state = BabyMovementState.TRACKING_LOST,
                confidence = 0.25f,
                detail = "Unable to sample baby region pixels. Verify calibration.",
            )
        }

        val stats = computeLumaStats(currentBabyLuma)
        val isLowVisibility = stats.mean < 14f || stats.mean > 246f || stats.stdDev < 5.2f
        if (isLowVisibility) {
            consecutiveLowVisibilityFrames++
            if (consecutiveLowVisibilityFrames >= 3) {
                return BabyMovementObservation(
                    state = BabyMovementState.CAMERA_OBSTRUCTION_OR_LOW_VISIBILITY,
                    confidence = 0.86f,
                    detail = "Very low contrast or darkened view inside Baby region (possible cover, darkness, or obstruction).",
                )
            }
        } else {
            consecutiveLowVisibilityFrames = 0
        }

        // 2. Check face outside region or tracking lost
        if (faceDetected && !faceInsideCalibratedZone) {
            consecutiveFaceOutsideFrames++
            if (consecutiveFaceOutsideFrames >= 2) {
                return BabyMovementObservation(
                    state = BabyMovementState.FACE_OUTSIDE_REGION,
                    confidence = 0.80f,
                    detail = "Detected face near or outside Baby region boundary. Consider expanding Baby calibration box.",
                )
            }
        } else {
            consecutiveFaceOutsideFrames = 0
        }

        if (babyTrackingStatus == TrackingStatus.RECALIBRATION_NEEDED) {
            consecutiveTrackingLossFrames++
            return BabyMovementObservation(
                state = BabyMovementState.TRACKING_LOST,
                confidence = 0.78f,
                detail = "Visual tracking confidence lost across consecutive frames. Recalibrate or check framing.",
            )
        }
        consecutiveTrackingLossFrames = 0

        // 3. Reject global camera vibration/bump (if framing shifted noticeably in same cycle)
        val isCameraVibrationFrame = globalCameraShiftNorm > 0.012f

        // 4. Brightness-compensated regional motion energy (ignores uniform exposure/lighting shifts + deadband for compression noise)
        val rawRegionDelta = if (referenceBabyLuma != null && referenceBabyLuma.size == currentBabyLuma.size) {
            computeCompensatedMotionScore(referenceBabyLuma, currentBabyLuma)
        } else {
            0f
        }
        val effectiveRegionMotion = if (isCameraVibrationFrame) {
            (rawRegionDelta * 0.25f).coerceAtLeast(0f)
        } else {
            rawRegionDelta
        }

        pushBounded(motionHistory, effectiveRegionMotion, historyWindowSize)

        // 5. Head / face centroid trajectory relative to face size
        var headDispRatio = 0f
        var dxHead = 0f
        var dyHead = 0f
        if (faceDetected && facePose != null) {
            val prev = previousFacePose
            if (prev != null && !isCameraVibrationFrame && (timestampMs - prev.timestampMs) in 100L..10_000L) {
                val safeFaceW = facePose.faceWidthNorm.coerceAtLeast(0.04f)
                dxHead = (facePose.centerXNorm - prev.centerXNorm) / safeFaceW
                dyHead = (facePose.centerYNorm - prev.centerYNorm) / safeFaceW
                val rawDisp = hypot(dxHead, dyHead)
                // Ignore tiny ML Kit landmark jitter < 3.5% of face width
                headDispRatio = if (rawDisp > 0.035f) rawDisp else 0f
            }
            previousFacePose = facePose
        } else if (!faceDetected && (previousFacePose != null && timestampMs - previousFacePose!!.timestampMs > 12_000L)) {
            previousFacePose = null
        }

        pushBounded(headDisplacementHistory, headDispRatio, historyWindowSize)
        if (headDispRatio > 0.04f) {
            pushPairBounded(recentHeadAngles, dxHead to dyHead, historyWindowSize)
        } else if (recentHeadAngles.size > 0 && motionHistory.takeLast(2).all { it < 0.04f }) {
            recentHeadAngles.removeFirst()
        }

        if (motionHistory.size < 2) {
            return BabyMovementObservation(
                state = BabyMovementState.INITIALIZING,
                confidence = 0.5f,
                detail = "Gathering baseline frames in Baby region.",
            )
        }

        // Temporal smoothing over recent window (multi-frame agreement suppresses single-frame compression spikes)
        val recentTwoRegion = motionHistory.takeLast(2)
        val sustainedRegionEnergy = recentTwoRegion.minOrNull() ?: 0f
        val avgRegionEnergy = motionHistory.average().toFloat()
        val recentTwoHead = headDisplacementHistory.takeLast(2)
        val sustainedHeadDisp = recentTwoHead.maxOrNull() ?: 0f

        var reversals = 0
        val vectors = recentHeadAngles.toList()
        for (i in 1 until vectors.size) {
            val dot = vectors[i - 1].first * vectors[i].first + vectors[i - 1].second * vectors[i].second
            if (dot < -0.002f) reversals++
        }

        val scale = sensitivity.multiplier
        val largeMotionThreshold = 0.22f * scale
        val rapidHeadDispThreshold = 0.14f * scale
        val smallHeadDispThreshold = 0.065f * scale
        val smallRegionThreshold = 0.085f * scale

        return when {
            sustainedRegionEnergy >= largeMotionThreshold && avgRegionEnergy >= (largeMotionThreshold * 0.72f) -> {
                BabyMovementObservation(
                    state = BabyMovementState.LARGER_BODY_MOVEMENT,
                    confidence = (0.68f + (sustainedRegionEnergy - largeMotionThreshold)).coerceIn(0.65f, 0.96f),
                    headDisplacementRatio = headDispRatio,
                    regionMotionScore = avgRegionEnergy,
                    repeatedHeadOscillations = reversals,
                    detail = "Multi-frame larger visual movement observed in Baby region (experimental visual assistance).",
                    shouldNotifyUser = true,
                )
            }

            (reversals >= 2 && sustainedHeadDisp >= smallHeadDispThreshold) ||
                (headDisplacementHistory.count { it >= rapidHeadDispThreshold } >= 2) -> {
                BabyMovementObservation(
                    state = BabyMovementState.RAPID_REPEATED_HEAD_MOVEMENT,
                    confidence = 0.82f,
                    headDisplacementRatio = headDispRatio,
                    regionMotionScore = avgRegionEnergy,
                    repeatedHeadOscillations = reversals,
                    detail = "Repeated or rapid head displacement observed across consecutive frames (experimental visual assistance).",
                    shouldNotifyUser = true,
                )
            }

            (sustainedHeadDisp >= smallHeadDispThreshold && headDisplacementHistory.count { it >= smallHeadDispThreshold } >= 2) ||
                (sustainedRegionEnergy >= smallRegionThreshold && recentTwoRegion.count { it >= smallRegionThreshold } >= 2) -> {
                BabyMovementObservation(
                    state = BabyMovementState.SMALL_HEAD_MOVEMENT,
                    confidence = 0.74f,
                    headDisplacementRatio = headDispRatio,
                    regionMotionScore = avgRegionEnergy,
                    repeatedHeadOscillations = reversals,
                    detail = "Small visual movement detected in head/baby zone (experimental visual assistance).",
                    shouldNotifyUser = false,
                )
            }

            else -> {
                BabyMovementObservation(
                    state = BabyMovementState.NO_OBSERVABLE_MOVEMENT,
                    confidence = 0.85f,
                    headDisplacementRatio = headDispRatio,
                    regionMotionScore = avgRegionEnergy,
                    repeatedHeadOscillations = 0,
                    detail = "No observable visual movement above noise floor. Visual assistance only — not a breathing or apnea monitor.",
                    shouldNotifyUser = false,
                )
            }
        }
    }

    private data class LumaStats(val mean: Float, val stdDev: Float)

    private fun computeLumaStats(luma: FloatArray): LumaStats {
        var sum = 0f
        for (v in luma) sum += v
        val mean = sum / luma.size
        var sq = 0f
        for (v in luma) {
            val d = v - mean
            sq += d * d
        }
        val std = kotlin.math.sqrt((sq / luma.size).toDouble()).toFloat()
        return LumaStats(mean = mean, stdDev = std)
    }

    /**
     * Brightness-compensated SAD with compression-noise deadband (> 14 luma levels).
     * Returns normalized fraction of changed energy in [0f, 1f].
     */
    private fun computeCompensatedMotionScore(ref: FloatArray, cur: FloatArray): Float {
        val refMean = ref.average().toFloat()
        val curMean = cur.average().toFloat()
        val brightnessShift = curMean - refMean

        // Uniform exposure shift only -> no true movement energy if residuals stay low
        var activeEnergy = 0f
        var changedCount = 0
        for (i in ref.indices) {
            val diff = abs((ref[i] + brightnessShift) - cur[i])
            if (diff > 14f) {
                changedCount++
                activeEnergy += (diff - 14f).coerceAtMost(70f) / 70f
            }
        }
        val changedFraction = changedCount.toFloat() / ref.size.toFloat()
        val meanIntensity = activeEnergy / ref.size.toFloat()
        return ((changedFraction * 0.65f + meanIntensity * 1.4f)).coerceIn(0f, 1f)
    }

    private fun pushBounded(queue: ArrayDeque<Float>, value: Float, maxSize: Int) {
        if (queue.size >= maxSize) queue.removeFirst()
        queue.addLast(value)
    }

    private fun pushPairBounded(queue: ArrayDeque<Pair<Float, Float>>, value: Pair<Float, Float>, maxSize: Int) {
        if (queue.size >= maxSize) queue.removeFirst()
        queue.addLast(value)
    }
}
