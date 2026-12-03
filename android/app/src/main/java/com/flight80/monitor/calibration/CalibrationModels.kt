package com.flight80.monitor.calibration

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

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

enum class CalibrationTarget(
    val label: String,
    val regionId: String,
) {
    BABY("Baby Region", "baby_region"),
    OXIMETER("Flight-80 Display", "flight80_display"),
    SPO2("SpO2 Region", "spo2_region"),
    PULSE("Pulse Region", "pulse_region"),
}

enum class DisplayLayoutMode(val label: String) {
    HORIZONTAL("Horizontal"),
    VERTICAL("Vertical"),
    CUSTOM("Custom"),
}

/**
 * Independently configurable calibration region with normalized center, dimensions,
 * region identifier, and rotation angle in degrees.
 */
data class NormalizedRegion(
    val regionId: String,
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
    val rotationDegrees: Float = 0f,
) {
    val minSizeDefault: Float
        get() = if (regionId == CalibrationTarget.SPO2.regionId || regionId == CalibrationTarget.PULSE.regionId) {
            MIN_SUB_REGION_SIZE
        } else {
            MIN_REGION_SIZE
        }

    fun clamped(
        minSize: Float = minSizeDefault,
        aspectRatio: Float = RegionGeometry.DEFAULT_VIDEO_ASPECT_RATIO,
    ): NormalizedRegion {
        return RegionGeometry.clampRegionInsideFrame(
            region = this,
            aspectRatio = aspectRatio,
            minSizeNorm = minSize,
        )
    }

    fun offsetClamped(
        dx: Float,
        dy: Float,
        aspectRatio: Float = RegionGeometry.DEFAULT_VIDEO_ASPECT_RATIO,
    ): NormalizedRegion {
        return copy(
            centerX = centerX + dx,
            centerY = centerY + dy,
        ).clamped(aspectRatio = aspectRatio)
    }

    fun withRotation(
        degrees: Float,
        clampToFrame: Boolean = false,
        aspectRatio: Float = RegionGeometry.DEFAULT_VIDEO_ASPECT_RATIO,
    ): NormalizedRegion {
        val updated = copy(rotationDegrees = RegionGeometry.normalizeAngle360(degrees))
        return if (clampToFrame) updated.clamped(aspectRatio = aspectRatio) else updated
    }

    fun expand(
        marginFraction: Float,
        aspectRatio: Float = RegionGeometry.DEFAULT_VIDEO_ASPECT_RATIO,
    ): NormalizedRegion {
        val expanded = copy(
            width = (width * (1f + marginFraction * 2f)).coerceAtMost(1f),
            height = (height * (1f + marginFraction * 2f)).coerceAtMost(1f),
        )
        return expanded.clamped(aspectRatio = aspectRatio)
    }

    fun toUnrotatedRect(): NormalizedRect {
        val halfW = width * 0.5f
        val halfH = height * 0.5f
        return NormalizedRect(
            left = (centerX - halfW).coerceIn(0f, 1f),
            top = (centerY - halfH).coerceIn(0f, 1f),
            right = (centerX + halfW).coerceIn(0f, 1f),
            bottom = (centerY + halfH).coerceIn(0f, 1f),
        )
    }

    fun toBoundingRect(aspectRatio: Float = RegionGeometry.DEFAULT_VIDEO_ASPECT_RATIO): NormalizedRect {
        return if (RegionGeometry.normalizeAngle360(rotationDegrees) == 0f) {
            toUnrotatedRect()
        } else {
            RegionGeometry.axisAlignedBoundingBoxNormalized(this, aspectRatio)
        }
    }

    companion object {
        const val MIN_REGION_SIZE = NormalizedRect.MIN_REGION_SIZE
        const val MIN_SUB_REGION_SIZE = 0.04f

        fun fromRect(
            regionId: String,
            rect: NormalizedRect,
            rotationDegrees: Float = 0f,
        ): NormalizedRegion = NormalizedRegion(
            regionId = regionId,
            centerX = rect.centerX,
            centerY = rect.centerY,
            width = rect.width,
            height = rect.height,
            rotationDegrees = RegionGeometry.normalizeAngle360(rotationDegrees),
        )
    }
}

data class CalibrationConfig(
    val baby: NormalizedRegion = DEFAULT_BABY,
    val oximeter: NormalizedRegion = DEFAULT_OXIMETER,
    val spo2: NormalizedRegion = DEFAULT_SPO2,
    val pulse: NormalizedRegion = DEFAULT_PULSE,
    val displayLayoutMode: DisplayLayoutMode = DisplayLayoutMode.HORIZONTAL,
    val isCalibrated: Boolean = false,
    val updatedAtEpochMs: Long = 0L,
) {
    /**
     * Legacy compatibility constructor preserving existing test and caller construction patterns.
     */
    constructor(
        babyRegion: NormalizedRect,
        oximeterRegion: NormalizedRect,
        spo2SubRegion: NormalizedRect = DEFAULT_SPO2_SUB_REGION,
        pulseSubRegion: NormalizedRect = DEFAULT_PULSE_SUB_REGION,
        isCalibrated: Boolean = false,
        updatedAtEpochMs: Long = 0L,
    ) : this(
        baby = NormalizedRegion.fromRect(CalibrationTarget.BABY.regionId, babyRegion, 0f),
        oximeter = NormalizedRegion.fromRect(CalibrationTarget.OXIMETER.regionId, oximeterRegion, 0f),
        spo2 = NormalizedRegion.fromRect(
            CalibrationTarget.SPO2.regionId,
            oximeterRegion.resolveSubRegion(spo2SubRegion),
            0f,
        ),
        pulse = NormalizedRegion.fromRect(
            CalibrationTarget.PULSE.regionId,
            oximeterRegion.resolveSubRegion(pulseSubRegion),
            0f,
        ),
        displayLayoutMode = inferLayoutMode(
            spo2 = NormalizedRegion.fromRect(
                CalibrationTarget.SPO2.regionId,
                oximeterRegion.resolveSubRegion(spo2SubRegion),
                0f,
            ),
            pulse = NormalizedRegion.fromRect(
                CalibrationTarget.PULSE.regionId,
                oximeterRegion.resolveSubRegion(pulseSubRegion),
                0f,
            ),
        ),
        isCalibrated = isCalibrated,
        updatedAtEpochMs = updatedAtEpochMs,
    )

    val babyRegion: NormalizedRect
        get() = baby.toBoundingRect()

    val oximeterRegion: NormalizedRect
        get() = oximeter.toBoundingRect()

    val spo2SubRegion: NormalizedRect
        get() = relativeRectWithinOximeter(spo2)

    val pulseSubRegion: NormalizedRect
        get() = relativeRectWithinOximeter(pulse)

    fun regionFor(target: CalibrationTarget): NormalizedRegion = when (target) {
        CalibrationTarget.BABY -> baby
        CalibrationTarget.OXIMETER -> oximeter
        CalibrationTarget.SPO2 -> spo2
        CalibrationTarget.PULSE -> pulse
    }

    fun withRegion(target: CalibrationTarget, region: NormalizedRegion): CalibrationConfig {
        val normalizedRegion = region.copy(
            regionId = target.regionId,
            rotationDegrees = RegionGeometry.normalizeAngle360(region.rotationDegrees),
        )
        return when (target) {
            CalibrationTarget.BABY -> copy(baby = normalizedRegion)
            CalibrationTarget.OXIMETER -> copy(oximeter = normalizedRegion)
            CalibrationTarget.SPO2 -> copy(spo2 = normalizedRegion)
            CalibrationTarget.PULSE -> copy(pulse = normalizedRegion)
        }
    }

    /**
     * Arranges SpO2 and Pulse inside the current Flight-80 display region (inheriting its rotation)
     * when switching to Horizontal or Vertical, or preserves current positions in Custom mode.
     */
    fun withLayoutOrientation(
        mode: DisplayLayoutMode,
        aspectRatio: Float = RegionGeometry.DEFAULT_VIDEO_ASPECT_RATIO,
    ): CalibrationConfig {
        if (mode == DisplayLayoutMode.CUSTOM) {
            return copy(displayLayoutMode = DisplayLayoutMode.CUSTOM)
        }

        val safeAspect = aspectRatio.coerceIn(0.25f, 4f)
        val oxPxW = oximeter.width * safeAspect
        val oxPxH = oximeter.height
        val rad = oximeter.rotationDegrees * (PI.toFloat() / 180f)
        val cosA = cos(rad)
        val sinA = sin(rad)

        fun placeInsideOximeter(
            regionId: String,
            localOffsetXFraction: Float,
            localOffsetYFraction: Float,
            localWidthFraction: Float,
            localHeightFraction: Float,
        ): NormalizedRegion {
            val lx = localOffsetXFraction * oxPxW
            val ly = localOffsetYFraction * oxPxH
            val rx = lx * cosA - ly * sinA
            val ry = lx * sinA + ly * cosA
            return NormalizedRegion(
                regionId = regionId,
                centerX = oximeter.centerX + rx / safeAspect,
                centerY = oximeter.centerY + ry,
                width = (oxPxW * localWidthFraction / safeAspect).coerceIn(NormalizedRegion.MIN_SUB_REGION_SIZE, 1f),
                height = (oxPxH * localHeightFraction).coerceIn(NormalizedRegion.MIN_SUB_REGION_SIZE, 1f),
                rotationDegrees = oximeter.rotationDegrees,
            ).clamped(minSize = NormalizedRegion.MIN_SUB_REGION_SIZE, aspectRatio = safeAspect)
        }

        return when (mode) {
            DisplayLayoutMode.HORIZONTAL -> copy(
                displayLayoutMode = DisplayLayoutMode.HORIZONTAL,
                spo2 = placeInsideOximeter(
                    regionId = CalibrationTarget.SPO2.regionId,
                    localOffsetXFraction = -0.24f,
                    localOffsetYFraction = 0f,
                    localWidthFraction = 0.44f,
                    localHeightFraction = 0.84f,
                ),
                pulse = placeInsideOximeter(
                    regionId = CalibrationTarget.PULSE.regionId,
                    localOffsetXFraction = 0.24f,
                    localOffsetYFraction = 0f,
                    localWidthFraction = 0.44f,
                    localHeightFraction = 0.84f,
                ),
            )

            DisplayLayoutMode.VERTICAL -> copy(
                displayLayoutMode = DisplayLayoutMode.VERTICAL,
                spo2 = placeInsideOximeter(
                    regionId = CalibrationTarget.SPO2.regionId,
                    localOffsetXFraction = 0f,
                    localOffsetYFraction = -0.23f,
                    localWidthFraction = 0.88f,
                    localHeightFraction = 0.42f,
                ),
                pulse = placeInsideOximeter(
                    regionId = CalibrationTarget.PULSE.regionId,
                    localOffsetXFraction = 0f,
                    localOffsetYFraction = 0.23f,
                    localWidthFraction = 0.88f,
                    localHeightFraction = 0.42f,
                ),
            )

            DisplayLayoutMode.CUSTOM -> this
        }
    }

    fun resetRegion(
        target: CalibrationTarget,
        aspectRatio: Float = RegionGeometry.DEFAULT_VIDEO_ASPECT_RATIO,
    ): CalibrationConfig {
        return when (target) {
            CalibrationTarget.BABY -> copy(baby = DEFAULT_BABY)
            CalibrationTarget.OXIMETER -> copy(oximeter = DEFAULT_OXIMETER)
            CalibrationTarget.SPO2 -> {
                val layoutBase = if (displayLayoutMode == DisplayLayoutMode.CUSTOM) {
                    DisplayLayoutMode.HORIZONTAL
                } else {
                    displayLayoutMode
                }
                val arranged = withLayoutOrientation(layoutBase, aspectRatio)
                copy(spo2 = arranged.spo2)
            }
            CalibrationTarget.PULSE -> {
                val layoutBase = if (displayLayoutMode == DisplayLayoutMode.CUSTOM) {
                    DisplayLayoutMode.HORIZONTAL
                } else {
                    displayLayoutMode
                }
                val arranged = withLayoutOrientation(layoutBase, aspectRatio)
                copy(pulse = arranged.pulse)
            }
        }
    }

    fun normalized(aspectRatio: Float = RegionGeometry.DEFAULT_VIDEO_ASPECT_RATIO): CalibrationConfig = copy(
        baby = baby.clamped(minSize = NormalizedRegion.MIN_REGION_SIZE, aspectRatio = aspectRatio),
        oximeter = oximeter.clamped(minSize = NormalizedRegion.MIN_REGION_SIZE, aspectRatio = aspectRatio),
        spo2 = spo2.clamped(minSize = NormalizedRegion.MIN_SUB_REGION_SIZE, aspectRatio = aspectRatio),
        pulse = pulse.clamped(minSize = NormalizedRegion.MIN_SUB_REGION_SIZE, aspectRatio = aspectRatio),
    )

    private fun relativeRectWithinOximeter(sub: NormalizedRegion): NormalizedRect {
        val oxRect = oximeter.toUnrotatedRect()
        val subRect = sub.toBoundingRect()
        val oxW = oxRect.width.coerceAtLeast(0.01f)
        val oxH = oxRect.height.coerceAtLeast(0.01f)
        return NormalizedRect(
            left = ((subRect.left - oxRect.left) / oxW).coerceIn(0f, 0.98f),
            top = ((subRect.top - oxRect.top) / oxH).coerceIn(0f, 0.98f),
            right = ((subRect.right - oxRect.left) / oxW).coerceIn(0.02f, 1f),
            bottom = ((subRect.bottom - oxRect.top) / oxH).coerceIn(0.02f, 1f),
        ).clamped(minSize = 0.02f)
    }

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
        // Horizontal sub-region defaults (first-run default layout: SpO2 left, Pulse right)
        val DEFAULT_HORIZONTAL_SPO2_SUB_REGION = NormalizedRect(
            left = 0.04f,
            top = 0.08f,
            right = 0.48f,
            bottom = 0.92f,
        )
        val DEFAULT_HORIZONTAL_PULSE_SUB_REGION = NormalizedRect(
            left = 0.52f,
            top = 0.08f,
            right = 0.96f,
            bottom = 0.92f,
        )

        // Legacy vertical relative sub-region defaults preserved for v1 migration & existing unit tests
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

        val DEFAULT_BABY = NormalizedRegion.fromRect(
            regionId = CalibrationTarget.BABY.regionId,
            rect = DEFAULT_BABY_REGION,
            rotationDegrees = 0f,
        )
        val DEFAULT_OXIMETER = NormalizedRegion.fromRect(
            regionId = CalibrationTarget.OXIMETER.regionId,
            rect = DEFAULT_OXIMETER_REGION,
            rotationDegrees = 0f,
        )
        val DEFAULT_SPO2 = NormalizedRegion.fromRect(
            regionId = CalibrationTarget.SPO2.regionId,
            rect = DEFAULT_OXIMETER_REGION.resolveSubRegion(DEFAULT_HORIZONTAL_SPO2_SUB_REGION),
            rotationDegrees = DEFAULT_OXIMETER.rotationDegrees,
        )
        val DEFAULT_PULSE = NormalizedRegion.fromRect(
            regionId = CalibrationTarget.PULSE.regionId,
            rect = DEFAULT_OXIMETER_REGION.resolveSubRegion(DEFAULT_HORIZONTAL_PULSE_SUB_REGION),
            rotationDegrees = DEFAULT_OXIMETER.rotationDegrees,
        )

        fun inferLayoutMode(
            spo2: NormalizedRegion,
            pulse: NormalizedRegion,
        ): DisplayLayoutMode {
            val dx = abs(spo2.centerX - pulse.centerX)
            val dy = abs(spo2.centerY - pulse.centerY)
            return when {
                dx > dy * 1.4f -> DisplayLayoutMode.HORIZONTAL
                dy > dx * 1.4f -> DisplayLayoutMode.VERTICAL
                else -> DisplayLayoutMode.CUSTOM
            }
        }
    }
}

/**
 * Deterministic serializer for local calibration persistence without reflection.
 * Supports v2 rotated multi-region payloads and safely migrates legacy v1 payloads.
 */
object CalibrationCodec {
    private const val FIELD_SEPARATOR = "|"
    private const val V2_HEADER = "v2"

    fun encode(config: CalibrationConfig): String {
        val safe = config.normalized()
        return buildList {
            add(V2_HEADER)
            add(safe.displayLayoutMode.name)
            add(if (safe.isCalibrated) "1" else "0")
            add(safe.updatedAtEpochMs.toString())
            appendRegionFields(this, safe.baby)
            appendRegionFields(this, safe.oximeter)
            appendRegionFields(this, safe.spo2)
            appendRegionFields(this, safe.pulse)
        }.joinToString(FIELD_SEPARATOR)
    }

    /**
     * Encodes the legacy v1 18-field format (used by migration tests to verify safe v1 -> v2 upgrade).
     */
    fun encodeLegacyV1(
        babyRegion: NormalizedRect,
        oximeterRegion: NormalizedRect,
        spo2SubRegion: NormalizedRect,
        pulseSubRegion: NormalizedRect,
        isCalibrated: Boolean,
        updatedAtEpochMs: Long,
    ): String {
        val safeBaby = babyRegion.clamped()
        val safeOx = oximeterRegion.clamped()
        val safeSpo2 = spo2SubRegion.clamped(minSize = 0.15f)
        val safePulse = pulseSubRegion.clamped(minSize = 0.15f)
        return listOf(
            safeBaby.left,
            safeBaby.top,
            safeBaby.right,
            safeBaby.bottom,
            safeOx.left,
            safeOx.top,
            safeOx.right,
            safeOx.bottom,
            safeSpo2.left,
            safeSpo2.top,
            safeSpo2.right,
            safeSpo2.bottom,
            safePulse.left,
            safePulse.top,
            safePulse.right,
            safePulse.bottom,
            if (isCalibrated) 1 else 0,
            updatedAtEpochMs,
        ).joinToString(FIELD_SEPARATOR)
    }

    fun decode(raw: String?): CalibrationConfig {
        if (raw.isNullOrBlank()) return CalibrationConfig()
        val parts = raw.split(FIELD_SEPARATOR)
        if (parts.firstOrNull() == V2_HEADER) {
            return decodeV2(parts)
        }
        return decodeLegacyV1(parts)
    }

    private fun decodeV2(parts: List<String>): CalibrationConfig {
        // 4 header fields + 4 * 6 region fields = 28 fields
        if (parts.size < 28) return CalibrationConfig()
        return try {
            val layoutMode = runCatching {
                DisplayLayoutMode.valueOf(parts[1])
            }.getOrDefault(DisplayLayoutMode.CUSTOM)
            val isCalibrated = parts[2] == "1"
            val updatedAt = parts[3].toLongOrNull()?.coerceAtLeast(0L) ?: 0L

            val baby = parseRegion(parts, offset = 4, fallbackId = CalibrationTarget.BABY.regionId) ?: return CalibrationConfig()
            val oximeter = parseRegion(parts, offset = 10, fallbackId = CalibrationTarget.OXIMETER.regionId) ?: return CalibrationConfig()
            val spo2 = parseRegion(parts, offset = 16, fallbackId = CalibrationTarget.SPO2.regionId) ?: return CalibrationConfig()
            val pulse = parseRegion(parts, offset = 22, fallbackId = CalibrationTarget.PULSE.regionId) ?: return CalibrationConfig()

            CalibrationConfig(
                baby = baby,
                oximeter = oximeter,
                spo2 = spo2,
                pulse = pulse,
                displayLayoutMode = layoutMode,
                isCalibrated = isCalibrated,
                updatedAtEpochMs = updatedAt,
            ).normalized()
        } catch (_: NumberFormatException) {
            CalibrationConfig()
        }
    }

    private fun decodeLegacyV1(parts: List<String>): CalibrationConfig {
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

    private fun appendRegionFields(list: MutableList<String>, region: NormalizedRegion) {
        list.add(region.regionId)
        list.add(region.centerX.toString())
        list.add(region.centerY.toString())
        list.add(region.width.toString())
        list.add(region.height.toString())
        list.add(region.rotationDegrees.toString())
    }

    private fun parseRegion(parts: List<String>, offset: Int, fallbackId: String): NormalizedRegion? {
        val id = parts[offset].ifBlank { fallbackId }
        val cx = parts[offset + 1].toFloat()
        val cy = parts[offset + 2].toFloat()
        val w = parts[offset + 3].toFloat()
        val h = parts[offset + 4].toFloat()
        val rot = parts[offset + 5].toFloat()
        if (!listOf(cx, cy, w, h, rot).all { it.isFinite() }) return null
        return NormalizedRegion(
            regionId = id,
            centerX = cx,
            centerY = cy,
            width = w,
            height = h,
            rotationDegrees = RegionGeometry.normalizeAngle360(rot),
        )
    }
}
