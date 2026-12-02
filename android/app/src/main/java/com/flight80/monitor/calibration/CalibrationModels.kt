package com.flight80.monitor.calibration

import kotlin.math.max
import kotlin.math.min

/**
 * Resolution-independent normalized rectangle in [0f, 1f] video frame coordinates.
 */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun clamped(minSize: Float = MIN_REGION_SIZE): NormalizedRect {
        val safeMin = minSize.coerceIn(0.02f, 0.5f)
        var l = left.coerceIn(0f, 1f - safeMin)
        var t = top.coerceIn(0f, 1f - safeMin)
        var r = right.coerceIn(l + safeMin, 1f)
        var b = bottom.coerceIn(t + safeMin, 1f)
        if (r - l < safeMin) {
            l = (r - safeMin).coerceAtLeast(0f)
            r = (l + safeMin).coerceAtMost(1f)
        }
        if (b - t < safeMin) {
            t = (b - safeMin).coerceAtLeast(0f)
            b = (t + safeMin).coerceAtMost(1f)
        }
        return NormalizedRect(l, t, r, b)
    }

    fun offsetClamped(dx: Float, dy: Float): NormalizedRect {
        val w = width.coerceIn(MIN_REGION_SIZE, 1f)
        val h = height.coerceIn(MIN_REGION_SIZE, 1f)
        val newLeft = (left + dx).coerceIn(0f, 1f - w)
        val newTop = (top + dy).coerceIn(0f, 1f - h)
        return NormalizedRect(
            left = newLeft,
            top = newTop,
            right = (newLeft + w).coerceAtMost(1f),
            bottom = (newTop + h).coerceAtMost(1f),
        )
    }

    fun offsetInside(bounds: NormalizedRect, dx: Float, dy: Float): NormalizedRect {
        val w = width.coerceAtMost(bounds.width)
        val h = height.coerceAtMost(bounds.height)
        val newLeft = (left + dx).coerceIn(bounds.left, (bounds.right - w).coerceAtLeast(bounds.left))
        val newTop = (top + dy).coerceIn(bounds.top, (bounds.bottom - h).coerceAtLeast(bounds.top))
        return NormalizedRect(
            left = newLeft,
            top = newTop,
            right = newLeft + w,
            bottom = newTop + h,
        )
    }

    fun resolveSubRegion(relativeSubRect: NormalizedRect): NormalizedRect {
        return NormalizedRect(
            left = left + width * relativeSubRect.left,
            top = top + height * relativeSubRect.top,
            right = left + width * relativeSubRect.right,
            bottom = top + height * relativeSubRect.bottom,
        ).clamped(minSize = 0.02f)
    }

    fun expand(marginFraction: Float): NormalizedRect {
        val mx = width * marginFraction
        val my = height * marginFraction
        return NormalizedRect(
            left = (left - mx).coerceAtLeast(0f),
            top = (top - my).coerceAtLeast(0f),
            right = (right + mx).coerceAtMost(1f),
            bottom = (bottom + my).coerceAtMost(1f),
        )
    }

    fun toPixelBounds(frameWidth: Int, frameHeight: Int): PixelBounds {
        val safeW = max(1, frameWidth)
        val safeH = max(1, frameHeight)
        val pxLeft = (left * safeW).toInt().coerceIn(0, safeW - 1)
        val pxTop = (top * safeH).toInt().coerceIn(0, safeH - 1)
        val pxRight = (right * safeW).toInt().coerceIn(pxLeft + 1, safeW)
        val pxBottom = (bottom * safeH).toInt().coerceIn(pxTop + 1, safeH)
        return PixelBounds(pxLeft, pxTop, pxRight, pxBottom)
    }

    companion object {
        const val MIN_REGION_SIZE = 0.08f
    }
}

data class PixelBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = max(1, right - left)
    val height: Int get() = max(1, bottom - top)
}

enum class CalibrationTarget(val label: String) {
    BABY("Baby Region"),
    OXIMETER("Flight-80 Region"),
}

data class CalibrationConfig(
    val babyRegion: NormalizedRect = DEFAULT_BABY_REGION,
    val oximeterRegion: NormalizedRect = DEFAULT_OXIMETER_REGION,
    val spo2SubRegion: NormalizedRect = DEFAULT_SPO2_SUB_REGION,
    val pulseSubRegion: NormalizedRect = DEFAULT_PULSE_SUB_REGION,
    val isCalibrated: Boolean = false,
    val updatedAtEpochMs: Long = 0L,
) {
    fun normalized(): CalibrationConfig = copy(
        babyRegion = babyRegion.clamped(),
        oximeterRegion = oximeterRegion.clamped(),
        spo2SubRegion = spo2SubRegion.clamped(minSize = 0.15f),
        pulseSubRegion = pulseSubRegion.clamped(minSize = 0.15f),
    )

    companion object {
        val DEFAULT_BABY_REGION = NormalizedRect(
            left = 0.08f,
            top = 0.14f,
            right = 0.52f,
            bottom = 0.78f,
        )
        val DEFAULT_OXIMETER_REGION = NormalizedRect(
            left = 0.58f,
            top = 0.20f,
            right = 0.93f,
            bottom = 0.76f,
        )
        // Relative inside oximeterRegion: top half for SpO2, bottom half for Pulse
        val DEFAULT_SPO2_SUB_REGION = NormalizedRect(
            left = 0.05f,
            top = 0.06f,
            right = 0.95f,
            bottom = 0.49f,
        )
        val DEFAULT_PULSE_SUB_REGION = NormalizedRect(
            left = 0.05f,
            top = 0.51f,
            right = 0.95f,
            bottom = 0.94f,
        )
    }
}

/**
 * Deterministic serializer for storing normalized calibration coordinates locally without reflection.
 */
object CalibrationCodec {
    private const val FIELD_SEPARATOR = "|"

    fun encode(config: CalibrationConfig): String {
        val safe = config.normalized()
        return listOf(
            safe.babyRegion.left,
            safe.babyRegion.top,
            safe.babyRegion.right,
            safe.babyRegion.bottom,
            safe.oximeterRegion.left,
            safe.oximeterRegion.top,
            safe.oximeterRegion.right,
            safe.oximeterRegion.bottom,
            safe.spo2SubRegion.left,
            safe.spo2SubRegion.top,
            safe.spo2SubRegion.right,
            safe.spo2SubRegion.bottom,
            safe.pulseSubRegion.left,
            safe.pulseSubRegion.top,
            safe.pulseSubRegion.right,
            safe.pulseSubRegion.bottom,
            if (safe.isCalibrated) 1 else 0,
            safe.updatedAtEpochMs,
        ).joinToString(FIELD_SEPARATOR)
    }

    fun decode(raw: String?): CalibrationConfig {
        if (raw.isNullOrBlank()) return CalibrationConfig()
        val parts = raw.split(FIELD_SEPARATOR)
        if (parts.size < 18) return CalibrationConfig()

        return try {
            val baby = NormalizedRect(
                left = parts[0].toFloat(),
                top = parts[1].toFloat(),
                right = parts[2].toFloat(),
                bottom = parts[3].toFloat(),
            )
            val oximeter = NormalizedRect(
                left = parts[4].toFloat(),
                top = parts[5].toFloat(),
                right = parts[6].toFloat(),
                bottom = parts[7].toFloat(),
            )
            val spo2Sub = NormalizedRect(
                left = parts[8].toFloat(),
                top = parts[9].toFloat(),
                right = parts[10].toFloat(),
                bottom = parts[11].toFloat(),
            )
            val pulseSub = NormalizedRect(
                left = parts[12].toFloat(),
                top = parts[13].toFloat(),
                right = parts[14].toFloat(),
                bottom = parts[15].toFloat(),
            )
            val allFinite = listOf(
                baby.left, baby.top, baby.right, baby.bottom,
                oximeter.left, oximeter.top, oximeter.right, oximeter.bottom,
                spo2Sub.left, spo2Sub.top, spo2Sub.right, spo2Sub.bottom,
                pulseSub.left, pulseSub.top, pulseSub.right, pulseSub.bottom,
            ).all { it.isFinite() }

            if (!allFinite) return CalibrationConfig()

            CalibrationConfig(
                babyRegion = baby,
                oximeterRegion = oximeter,
                spo2SubRegion = spo2Sub,
                pulseSubRegion = pulseSub,
                isCalibrated = parts[16] == "1",
                updatedAtEpochMs = parts[17].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            ).normalized()
        } catch (_: NumberFormatException) {
            CalibrationConfig()
        }
    }
}
