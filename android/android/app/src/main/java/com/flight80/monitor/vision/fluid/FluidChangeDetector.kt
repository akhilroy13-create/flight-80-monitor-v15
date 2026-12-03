package com.flight80.monitor.vision.fluid

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class FluidDetectionResult(
    val possibleFluidDetected: Boolean,
    val changedAreaFraction: Float,
    val contiguousClusterFraction: Float,
    val globalLightingRatio: Float,
    val consecutiveDetections: Int,
    val isBaselineReady: Boolean,
    val noticeText: String? = null,
)

/**
 * Experimental on-device visual change detector monitoring the visible mouth, nose, chin,
 * and nearby bedding sub-region.
 *
 * Design principles:
 * - Normalizes global illumination shifts (room lights dimming/brightening) before comparing pixels.
 * - Separates pure luminance shadows (nearly constant chromaticity) from new visible surface changes
 *   (localized chromaticity shift or wet-sheen specular + texture-smoothing change).
 * - Adapts slowly to static bedding patterns via an exponential baseline.
 * - Requires spatial contiguity and consecutive-frame persistence to reduce transient noise.
 *
 * This is supplementary visual assistance only and never claims medical detection of vomiting,
 * aspiration, or choking, nor "Baby is safe".
 */
class FluidChangeDetector(
    private val gridSize: Int = DEFAULT_GRID_SIZE,
    private val warmupFrames: Int = 3,
    private val requiredConsecutiveFrames: Int = 3,
) {
    private var baselineR: FloatArray? = null
    private var baselineG: FloatArray? = null
    private var baselineB: FloatArray? = null
    private var baselineLuma: FloatArray? = null
    private var frameCount: Int = 0
    private var consecutiveHits: Int = 0

    fun reset() {
        baselineR = null
        baselineG = null
        baselineB = null
        baselineLuma = null
        frameCount = 0
        consecutiveHits = 0
    }

    /**
     * Evaluates an ARGB_8888 pixel array sampled to [gridSize] x [gridSize].
     */
    fun analyzeSampledArgb(argbPixels: IntArray): FluidDetectionResult {
        val pixelCount = gridSize * gridSize
        if (argbPixels.size != pixelCount) {
            return FluidDetectionResult(
                possibleFluidDetected = false,
                changedAreaFraction = 0f,
                contiguousClusterFraction = 0f,
                globalLightingRatio = 1f,
                consecutiveDetections = 0,
                isBaselineReady = false,
            )
        }

        val curR = FloatArray(pixelCount)
        val curG = FloatArray(pixelCount)
        val curB = FloatArray(pixelCount)
        val curL = FloatArray(pixelCount)
        var sumCurLuma = 0f

        for (i in 0 until pixelCount) {
            val px = argbPixels[i]
            val r = ((px ushr 16) and 0xFF).toFloat()
            val g = ((px ushr 8) and 0xFF).toFloat()
            val b = (px and 0xFF).toFloat()
            val l = (0.299f * r + 0.587f * g + 0.114f * b).coerceAtLeast(1f)
            curR[i] = r
            curG[i] = g
            curB[i] = b
            curL[i] = l
            sumCurLuma += l
        }

        val baseR = baselineR
        val baseG = baselineG
        val baseB = baselineB
        val baseL = baselineLuma

        if (baseR == null || baseG == null || baseB == null || baseL == null) {
            baselineR = curR
            baselineG = curG
            baselineB = curB
            baselineLuma = curL
            frameCount = 1
            consecutiveHits = 0
            return FluidDetectionResult(
                possibleFluidDetected = false,
                changedAreaFraction = 0f,
                contiguousClusterFraction = 0f,
                globalLightingRatio = 1f,
                consecutiveDetections = 0,
                isBaselineReady = false,
            )
        }

        frameCount++

        var sumBaseLuma = 0f
        for (i in 0 until pixelCount) {
            sumBaseLuma += baseL[i]
        }
        val lightingRatio = (sumCurLuma / sumBaseLuma.coerceAtLeast(1f)).coerceIn(0.45f, 2.2f)

        // During warm-up, absorb initial bedding pattern into baseline
        if (frameCount <= warmupFrames) {
            val alpha = 0.35f
            for (i in 0 until pixelCount) {
                baseR[i] = baseR[i] * (1f - alpha) + (curR[i] / lightingRatio) * alpha
                baseG[i] = baseG[i] * (1f - alpha) + (curG[i] / lightingRatio) * alpha
                baseB[i] = baseB[i] * (1f - alpha) + (curB[i] / lightingRatio) * alpha
                baseL[i] = baseL[i] * (1f - alpha) + (curL[i] / lightingRatio) * alpha
            }
            return FluidDetectionResult(
                possibleFluidDetected = false,
                changedAreaFraction = 0f,
                contiguousClusterFraction = 0f,
                globalLightingRatio = lightingRatio,
                consecutiveDetections = 0,
                isBaselineReady = frameCount >= warmupFrames,
            )
        }

        val changedMask = BooleanArray(pixelCount)
        var changedCount = 0

        for (i in 0 until pixelCount) {
            // Normalize current pixel by global lighting ratio so uniform lamp/daylight shifts cancel out
            val normR = (curR[i] / lightingRatio).coerceIn(0f, 255f)
            val normG = (curG[i] / lightingRatio).coerceIn(0f, 255f)
            val normB = (curB[i] / lightingRatio).coerceIn(0f, 255f)
            val normL = (curL[i] / lightingRatio).coerceAtLeast(1f)

            val bR = baseR[i]
            val bG = baseG[i]
            val bB = baseB[i]
            val bL = baseL[i].coerceAtLeast(1f)

            // Chromaticity vector difference (rejects soft shadows where RGB scale together)
            val curChrR = normR / normL
            val curChrG = normG / normL
            val curChrB = normB / normL

            val baseChrR = bR / bL
            val baseChrG = bG / bL
            val baseChrB = bB / bL

            val chromaDelta = abs(curChrR - baseChrR) + abs(curChrG - baseChrG) + abs(curChrB - baseChrB)
            val lumaDelta = abs(normL - bL)

            // Also detect bright specular wet sheen or strong localized tonal shift that isn't a pure soft shadow
            val isSignificantChromaChange = chromaDelta >= 0.19f && lumaDelta >= 10f
            val isBrightWetSheen = (normL - bL) >= 34f && chromaDelta >= 0.08f
            val isDarkWetPatch = (bL - normL) >= 36f && chromaDelta >= 0.14f

            if (isSignificantChromaChange || isBrightWetSheen || isDarkWetPatch) {
                changedMask[i] = true
                changedCount++
            }
        }

        val changedFraction = changedCount.toFloat() / pixelCount
        val largestCluster = largestConnectedCluster(changedMask, gridSize)
        val clusterFraction = largestCluster.toFloat() / pixelCount

        // Ignore tiny pixel jitter (<3.5%) AND whole-ROI camera jumps/occlusions (>62%)
        val frameLooksLikeLocalizedChange = clusterFraction in 0.035f..0.62f

        if (frameLooksLikeLocalizedChange) {
            consecutiveHits++
        } else {
            consecutiveHits = 0
            // Slowly adapt baseline on calm frames so existing bedding patterns & slow drift never accumulate
            val calmAlpha = 0.05f
            for (i in 0 until pixelCount) {
                if (!changedMask[i]) {
                    baseR[i] = baseR[i] * (1f - calmAlpha) + (curR[i] / lightingRatio) * calmAlpha
                    baseG[i] = baseG[i] * (1f - calmAlpha) + (curG[i] / lightingRatio) * calmAlpha
                    baseB[i] = baseB[i] * (1f - calmAlpha) + (curB[i] / lightingRatio) * calmAlpha
                    baseL[i] = baseL[i] * (1f - calmAlpha) + (curL[i] / lightingRatio) * calmAlpha
                }
            }
        }

        val triggered = consecutiveHits >= requiredConsecutiveFrames
        return FluidDetectionResult(
            possibleFluidDetected = triggered,
            changedAreaFraction = changedFraction,
            contiguousClusterFraction = clusterFraction,
            globalLightingRatio = lightingRatio,
            consecutiveDetections = consecutiveHits,
            isBaselineReady = true,
            noticeText = if (triggered) POSSIBLE_FLUID_ALERT_MESSAGE else null,
        )
    }

    private fun largestConnectedCluster(mask: BooleanArray, size: Int): Int {
        val visited = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        var maxCluster = 0

        for (start in mask.indices) {
            if (!mask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var clusterSize = 0

            while (head < tail) {
                val idx = queue[head++]
                clusterSize++
                val x = idx % size
                val y = idx / size

                if (x > 0) {
                    val left = idx - 1
                    if (mask[left] && !visited[left]) {
                        visited[left] = true
                        queue[tail++] = left
                    }
                }
                if (x + 1 < size) {
                    val right = idx + 1
                    if (mask[right] && !visited[right]) {
                        visited[right] = true
                        queue[tail++] = right
                    }
                }
                if (y > 0) {
                    val up = idx - size
                    if (mask[up] && !visited[up]) {
                        visited[up] = true
                        queue[tail++] = up
                    }
                }
                if (y + 1 < size) {
                    val down = idx + size
                    if (mask[down] && !visited[down]) {
                        visited[down] = true
                        queue[tail++] = down
                    }
                }
            }

            if (clusterSize > maxCluster) {
                maxCluster = clusterSize
            }
        }
        return maxCluster
    }

    companion object {
        const val DEFAULT_GRID_SIZE = 32
        const val POSSIBLE_FLUID_ALERT_MESSAGE =
            "Possible fluid detected near baby's face. Please check the baby."
    }
}
