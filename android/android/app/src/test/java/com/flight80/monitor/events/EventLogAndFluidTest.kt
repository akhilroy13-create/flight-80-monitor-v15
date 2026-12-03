package com.flight80.monitor.events

import com.flight80.monitor.vision.fluid.FluidChangeDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventLogAndFluidTest {

    @Test
    fun eventLoggerDeduplicatesRepeatedEventsWithinCooldownWindow() {
        val logger = MonitoringEventLogger(dedupWindowMs = 30_000L)

        logger.record(
            type = MonitoringEventType.POSSIBLE_FLUID,
            message = FluidChangeDetector.POSSIBLE_FLUID_ALERT_MESSAGE,
            timestampMs = 10_000L,
        )
        logger.record(
            type = MonitoringEventType.POSSIBLE_FLUID,
            message = FluidChangeDetector.POSSIBLE_FLUID_ALERT_MESSAGE,
            timestampMs = 15_000L,
        )
        val afterThird = logger.record(
            type = MonitoringEventType.POSSIBLE_FLUID,
            message = FluidChangeDetector.POSSIBLE_FLUID_ALERT_MESSAGE,
            timestampMs = 22_000L,
        )

        assertEquals(1, afterThird.size)
        assertEquals(3, afterThird.first().occurrences)

        // Outside dedup window creates a new distinct entry
        val afterCooldown = logger.record(
            type = MonitoringEventType.POSSIBLE_FLUID,
            message = FluidChangeDetector.POSSIBLE_FLUID_ALERT_MESSAGE,
            timestampMs = 60_000L,
        )
        assertEquals(2, afterCooldown.size)
    }

    @Test
    fun fluidDetectorIgnoresStaticPatternUniformLightingAndSoftShadows() {
        val size = 16
        val detector = FluidChangeDetector(gridSize = size, warmupFrames = 2, requiredConsecutiveFrames = 3)

        fun patternedBedding(scale: Float = 1f, shadowBox: Boolean = false): IntArray {
            return IntArray(size * size) { idx ->
                val x = idx % size
                val y = idx / size
                val isStripe = (x + y) % 4 == 0
                var r = if (isStripe) 160f else 110f
                var g = if (isStripe) 150f else 105f
                var b = if (isStripe) 140f else 100f
                val shadowFactor = if (shadowBox && x in 4..9 && y in 4..9) 0.72f else 1f
                r = (r * scale * shadowFactor).coerceIn(0f, 255f)
                g = (g * scale * shadowFactor).coerceIn(0f, 255f)
                b = (b * scale * shadowFactor).coerceIn(0f, 255f)
                (0xFF shl 24) or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
            }
        }

        // Warmup + calm patterned baseline
        detector.analyzeSampledArgb(patternedBedding(1.0f))
        detector.analyzeSampledArgb(patternedBedding(1.0f))
        val calm = detector.analyzeSampledArgb(patternedBedding(1.0f))
        assertFalse(calm.possibleFluidDetected)

        // Uniform lighting shift (+35% brighter) must not trigger
        val lit = detector.analyzeSampledArgb(patternedBedding(scale = 1.35f))
        assertFalse(lit.possibleFluidDetected)

        // Pure luminance shadow preserving RGB ratios must not trigger
        repeat(4) {
            val shadow = detector.analyzeSampledArgb(patternedBedding(scale = 1.0f, shadowBox = true))
            assertFalse(shadow.possibleFluidDetected)
            assertNull(shadow.noticeText)
        }
    }

    @Test
    fun fluidDetectorTriggersNotificationOnPersistentLocalizedColorChange() {
        val size = 16
        val detector = FluidChangeDetector(gridSize = size, warmupFrames = 2, requiredConsecutiveFrames = 3)

        val baseline = IntArray(size * size) {
            (0xFF shl 24) or (130 shl 16) or (130 shl 8) or 130
        }
        detector.analyzeSampledArgb(baseline)
        detector.analyzeSampledArgb(baseline)
        detector.analyzeSampledArgb(baseline)

        // Localized contiguous discolored patch (5x5 out of 16x16 ~= 9.7%)
        val withNewPatch = IntArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            if (x in 5..9 && y in 5..9) {
                (0xFF shl 24) or (210 shl 16) or (195 shl 8) or 120
            } else {
                (0xFF shl 24) or (130 shl 16) or (130 shl 8) or 130
            }
        }

        val hit1 = detector.analyzeSampledArgb(withNewPatch)
        assertFalse(hit1.possibleFluidDetected)
        val hit2 = detector.analyzeSampledArgb(withNewPatch)
        assertFalse(hit2.possibleFluidDetected)
        val hit3 = detector.analyzeSampledArgb(withNewPatch)
        assertTrue(hit3.possibleFluidDetected)
        assertEquals(
            "Possible fluid detected near baby's face. Please check the baby.",
            hit3.noticeText,
        )
    }
}
