package com.flight80.monitor.calibration

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class Point2D(
    val x: Float,
    val y: Float,
)

data class CropPlan(
    val regionId: String,
    val srcCenterX: Float,
    val srcCenterY: Float,
    val srcWidthPx: Float,
    val srcHeightPx: Float,
    val rotationDegrees: Float,
    val outputWidth: Int,
    val outputHeight: Int,
    val scale: Float,
)

sealed interface CropPlanResult {
    data class Valid(val plan: CropPlan) : CropPlanResult
    data class Invalid(val regionId: String, val reason: String) : CropPlanResult
}

sealed interface RegionValidationResult {
    data object Valid : RegionValidationResult
    data class Invalid(val regionId: String, val reason: String) : RegionValidationResult
}

data class CalibrationValidationSummary(
    val isValid: Boolean,
    val errors: List<RegionValidationResult.Invalid>,
) {
    val firstErrorMessage: String?
        get() = errors.firstOrNull()?.reason
}

/**
 * Pure-Kotlin geometric math for rotated normalized regions, frame-to-crop / crop-to-frame
 * mappings, bounds validation, and OCR crop resolution planning.
 */
object RegionGeometry {
    const val DEFAULT_VIDEO_ASPECT_RATIO = 16f / 9f
    const val MIN_CROP_PIXEL_EXTENT = 10
    const val BOUNDS_EPSILON_PX = 1.5f
    const val BOUNDS_EPSILON_NORM = 0.002f

    fun normalizeAngle360(degrees: Float): Float {
        if (!degrees.isFinite()) return 0f
        val mod = ((degrees % 360f) + 360f) % 360f
        return if (abs(mod - 360f) < 0.0005f || abs(mod) < 0.0005f) 0f else mod
    }

    fun shortestAngleDelta(fromDegrees: Float, toDegrees: Float): Float {
        val diff = normalizeAngle360(toDegrees - fromDegrees)
        return if (diff > 180f) diff - 360f else diff
    }

    fun rotateOffsetPx(dx: Float, dy: Float, degrees: Float): Point2D {
        val norm = normalizeAngle360(degrees)
        if (norm == 0f) return Point2D(dx, dy)
        val rad = norm * (PI.toFloat() / 180f)
        val cosA = cos(rad)
        val sinA = sin(rad)
        return Point2D(
            x = dx * cosA - dy * sinA,
            y = dx * sinA + dy * cosA,
        )
    }

    fun rotatedCornersInPixels(
        region: NormalizedRegion,
        frameWidth: Float,
        frameHeight: Float,
    ): List<Point2D> {
        val cx = region.centerX * frameWidth
        val cy = region.centerY * frameHeight
        val hw = region.width * frameWidth * 0.5f
        val hh = region.height * frameHeight * 0.5f

        val localCorners = listOf(
            Point2D(-hw, -hh), // Top-Left
            Point2D(+hw, -hh), // Top-Right
            Point2D(+hw, +hh), // Bottom-Right
            Point2D(-hw, +hh), // Bottom-Left
        )
        return localCorners.map { local ->
            val rotated = rotateOffsetPx(local.x, local.y, region.rotationDegrees)
            Point2D(cx + rotated.x, cy + rotated.y)
        }
    }

    fun rotatedCornersNormalized(
        region: NormalizedRegion,
        aspectRatio: Float = DEFAULT_VIDEO_ASPECT_RATIO,
    ): List<Point2D> {
        val safeAspect = aspectRatio.coerceIn(0.25f, 4f)
        val pxCorners = rotatedCornersInPixels(
            region = region,
            frameWidth = safeAspect,
            frameHeight = 1f,
        )
        return pxCorners.map { pt ->
            Point2D(pt.x / safeAspect, pt.y)
        }
    }

    fun axisAlignedBoundingBoxNormalized(
        region: NormalizedRegion,
        aspectRatio: Float = DEFAULT_VIDEO_ASPECT_RATIO,
    ): NormalizedRect {
        val corners = rotatedCornersNormalized(region, aspectRatio)
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (c in corners) {
            minX = min(minX, c.x)
            minY = min(minY, c.y)
            maxX = max(maxX, c.x)
            maxY = max(maxY, c.y)
        }
        return NormalizedRect(
            left = minX.coerceIn(0f, 1f),
            top = minY.coerceIn(0f, 1f),
            right = maxX.coerceIn(0f, 1f),
            bottom = maxY.coerceIn(0f, 1f),
        )
    }

    fun containsPointNormalized(
        region: NormalizedRegion,
        nx: Float,
        ny: Float,
        aspectRatio: Float = DEFAULT_VIDEO_ASPECT_RATIO,
        paddingPx: Float = 0f,
        canvasWidthPx: Float = 1600f,
        canvasHeightPx: Float = 900f,
    ): Boolean {
        val safeW = max(1f, canvasWidthPx)
        val safeH = max(1f, canvasHeightPx)
        val dxPx = (nx - region.centerX) * safeW
        val dyPx = (ny - region.centerY) * safeH
        val local = rotateOffsetPx(dxPx, dyPx, -region.rotationDegrees)
        val hw = region.width * safeW * 0.5f + paddingPx
        val hh = region.height * safeH * 0.5f + paddingPx
        return abs(local.x) <= hw && abs(local.y) <= hh
    }

    fun rotationHandlePositionPx(
        region: NormalizedRegion,
        canvasWidthPx: Float,
        canvasHeightPx: Float,
        stalkPx: Float = 56f,
    ): Point2D {
        val cx = region.centerX * canvasWidthPx
        val cy = region.centerY * canvasHeightPx
        val hh = region.height * canvasHeightPx * 0.5f
        val rotated = rotateOffsetPx(0f, -(hh + stalkPx), region.rotationDegrees)
        return Point2D(cx + rotated.x, cy + rotated.y)
    }

    fun topEdgeCenterPx(
        region: NormalizedRegion,
        canvasWidthPx: Float,
        canvasHeightPx: Float,
    ): Point2D {
        val cx = region.centerX * canvasWidthPx
        val cy = region.centerY * canvasHeightPx
        val hh = region.height * canvasHeightPx * 0.5f
        val rotated = rotateOffsetPx(0f, -hh, region.rotationDegrees)
        return Point2D(cx + rotated.x, cy + rotated.y)
    }

    /**
     * Resizes [region] when dragging [cornerIndex] (0=TL, 1=TR, 2=BR, 3=BL) in screen pixel deltas
     * while keeping the diagonally opposite corner fixed in screen space regardless of rotation angle.
     */
    fun resizeRegionCornerFromScreenDelta(
        region: NormalizedRegion,
        cornerIndex: Int,
        dragDxPx: Float,
        dragDyPx: Float,
        canvasWidthPx: Float,
        canvasHeightPx: Float,
        minSizeNorm: Float,
    ): NormalizedRegion {
        val safeW = max(1f, canvasWidthPx)
        val safeH = max(1f, canvasHeightPx)
        val safeMinNorm = minSizeNorm.coerceIn(0.02f, 0.5f)
        val minPxW = safeMinNorm * safeW
        val minPxH = safeMinNorm * safeH

        val oldHalfW = (region.width * safeW * 0.5f).coerceAtLeast(minPxW * 0.5f)
        val oldHalfH = (region.height * safeH * 0.5f).coerceAtLeast(minPxH * 0.5f)

        val localDrag = rotateOffsetPx(dragDxPx, dragDyPx, -region.rotationDegrees)

        // Opposite corner stays pinned in local coordinates of the old box
        val pinnedSignX = if (cornerIndex == 0 || cornerIndex == 3) 1f else -1f
        val pinnedSignY = if (cornerIndex == 0 || cornerIndex == 1) 1f else -1f
        val dragSignX = -pinnedSignX
        val dragSignY = -pinnedSignY

        val pinnedLocalX = pinnedSignX * oldHalfW
        val pinnedLocalY = pinnedSignY * oldHalfH
        val rawMovedLocalX = dragSignX * oldHalfW + localDrag.x
        val rawMovedLocalY = dragSignY * oldHalfH + localDrag.y

        val clampedMovedLocalX = if (dragSignX < 0f) {
            min(rawMovedLocalX, pinnedLocalX - minPxW).coerceAtLeast(pinnedLocalX - safeW)
        } else {
            max(rawMovedLocalX, pinnedLocalX + minPxW).coerceAtMost(pinnedLocalX + safeW)
        }
        val clampedMovedLocalY = if (dragSignY < 0f) {
            min(rawMovedLocalY, pinnedLocalY - minPxH).coerceAtLeast(pinnedLocalY - safeH)
        } else {
            max(rawMovedLocalY, pinnedLocalY + minPxH).coerceAtMost(pinnedLocalY + safeH)
        }

        val newWidthPx = abs(clampedMovedLocalX - pinnedLocalX)
        val newHeightPx = abs(clampedMovedLocalY - pinnedLocalY)
        val localCenterShiftX = (clampedMovedLocalX + pinnedLocalX) * 0.5f
        val localCenterShiftY = (clampedMovedLocalY + pinnedLocalY) * 0.5f

        val screenCenterShift = rotateOffsetPx(localCenterShiftX, localCenterShiftY, region.rotationDegrees)
        val newCenterX = region.centerX + screenCenterShift.x / safeW
        val newCenterY = region.centerY + screenCenterShift.y / safeH

        val candidate = region.copy(
            centerX = newCenterX,
            centerY = newCenterY,
            width = (newWidthPx / safeW).coerceIn(safeMinNorm, 1f),
            height = (newHeightPx / safeH).coerceIn(safeMinNorm, 1f),
        )
        return clampRegionInsideFrame(candidate, aspectRatio = safeW / safeH, minSizeNorm = safeMinNorm)
    }

    /**
     * Keeps all 4 rotated corners of [region] inside [0f, 1f] x [0f, 1f].
     */
    fun clampRegionInsideFrame(
        region: NormalizedRegion,
        aspectRatio: Float = DEFAULT_VIDEO_ASPECT_RATIO,
        minSizeNorm: Float = NormalizedRegion.MIN_SUB_REGION_SIZE,
    ): NormalizedRegion {
        val safeAspect = aspectRatio.coerceIn(0.25f, 4f)
        val safeMin = minSizeNorm.coerceIn(0.02f, 0.5f)
        var w = region.width.takeIf { it.isFinite() }?.coerceIn(safeMin, 1f) ?: safeMin
        var h = region.height.takeIf { it.isFinite() }?.coerceIn(safeMin, 1f) ?: safeMin
        val rot = normalizeAngle360(region.rotationDegrees)
        var cx = region.centerX.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f
        var cy = region.centerY.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f

        var corners = rotatedCornersNormalized(
            NormalizedRegion(region.regionId, cx, cy, w, h, rot),
            aspectRatio = safeAspect,
        )
        var spanX = (corners.maxOf { it.x } - corners.minOf { it.x }).coerceAtLeast(0.001f)
        var spanY = (corners.maxOf { it.y } - corners.minOf { it.y }).coerceAtLeast(0.001f)
        if (spanX > 1f || spanY > 1f) {
            val shrink = min(0.995f / spanX, 0.995f / spanY)
            w = (w * shrink).coerceAtLeast(safeMin)
            h = (h * shrink).coerceAtLeast(safeMin)
            corners = rotatedCornersNormalized(
                NormalizedRegion(region.regionId, cx, cy, w, h, rot),
                aspectRatio = safeAspect,
            )
        }

        val minX = corners.minOf { it.x }
        val maxX = corners.maxOf { it.x }
        val minY = corners.minOf { it.y }
        val maxY = corners.maxOf { it.y }

        if (minX < 0f) cx += -minX
        else if (maxX > 1f) cx -= (maxX - 1f)

        if (minY < 0f) cy += -minY
        else if (maxY > 1f) cy -= (maxY - 1f)

        return NormalizedRegion(
            regionId = region.regionId,
            centerX = cx.coerceIn(0f, 1f),
            centerY = cy.coerceIn(0f, 1f),
            width = w,
            height = h,
            rotationDegrees = rot,
        )
    }

    fun validateRegion(
        region: NormalizedRegion,
        frameWidth: Int,
        frameHeight: Int,
        minSizeNorm: Float = NormalizedRegion.MIN_SUB_REGION_SIZE,
        minPixelExtent: Int = MIN_CROP_PIXEL_EXTENT,
    ): RegionValidationResult {
        if (frameWidth <= 0 || frameHeight <= 0) {
            return RegionValidationResult.Invalid(region.regionId, "Invalid camera frame dimensions (${frameWidth}x$frameHeight).")
        }
        val finite = listOf(
            region.centerX,
            region.centerY,
            region.width,
            region.height,
            region.rotationDegrees,
        ).all { it.isFinite() }

        if (!finite) {
            return RegionValidationResult.Invalid(region.regionId, "${displayName(region.regionId)} contains non-finite coordinates.")
        }
        if (region.width < minSizeNorm - 1e-4f || region.height < minSizeNorm - 1e-4f) {
            return RegionValidationResult.Invalid(
                region.regionId,
                "${displayName(region.regionId)} is too small for reliable detection.",
            )
        }
        if (region.width > 1f + BOUNDS_EPSILON_NORM || region.height > 1f + BOUNDS_EPSILON_NORM) {
            return RegionValidationResult.Invalid(
                region.regionId,
                "${displayName(region.regionId)} exceeds frame dimensions.",
            )
        }
        if (region.centerX !in 0f..1f || region.centerY !in 0f..1f) {
            return RegionValidationResult.Invalid(
                region.regionId,
                "${displayName(region.regionId)} center is outside the camera frame.",
            )
        }

        val srcWidthPx = region.width * frameWidth
        val srcHeightPx = region.height * frameHeight
        if (srcWidthPx < minPixelExtent || srcHeightPx < minPixelExtent) {
            return RegionValidationResult.Invalid(
                region.regionId,
                "${displayName(region.regionId)} has insufficient pixel resolution (${srcWidthPx.roundToInt()}x${srcHeightPx.roundToInt()}px).",
            )
        }

        val corners = rotatedCornersInPixels(region, frameWidth.toFloat(), frameHeight.toFloat())
        val outOfBounds = corners.any { pt ->
            pt.x < -BOUNDS_EPSILON_PX ||
                pt.y < -BOUNDS_EPSILON_PX ||
                pt.x > frameWidth + BOUNDS_EPSILON_PX ||
                pt.y > frameHeight + BOUNDS_EPSILON_PX
        }
        if (outOfBounds) {
            return RegionValidationResult.Invalid(
                region.regionId,
                "${displayName(region.regionId)} extends outside the camera image bounds.",
            )
        }

        return RegionValidationResult.Valid
    }

    fun validateCalibration(
        config: CalibrationConfig,
        frameWidth: Int,
        frameHeight: Int,
    ): CalibrationValidationSummary {
        val checks = listOf(
            validateRegion(
                region = config.baby,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                minSizeNorm = NormalizedRegion.MIN_REGION_SIZE,
            ),
            validateRegion(
                region = config.oximeter,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                minSizeNorm = NormalizedRegion.MIN_REGION_SIZE,
            ),
            validateRegion(
                region = config.spo2,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                minSizeNorm = NormalizedRegion.MIN_SUB_REGION_SIZE,
            ),
            validateRegion(
                region = config.pulse,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                minSizeNorm = NormalizedRegion.MIN_SUB_REGION_SIZE,
            ),
        )
        val errors = checks.filterIsInstance<RegionValidationResult.Invalid>()
        return CalibrationValidationSummary(
            isValid = errors.isEmpty(),
            errors = errors,
        )
    }

    /**
     * Computes exact crop & un-rotation dimensions for [region], preserving aspect ratio
     * and ensuring sufficient OCR resolution without rotating the full camera image.
     */
    fun planRotatedCrop(
        region: NormalizedRegion,
        frameWidth: Int,
        frameHeight: Int,
        minOutputWidth: Int = 240,
        minOutputHeight: Int = 120,
        maxOutputDim: Int = 960,
        minSizeNorm: Float = NormalizedRegion.MIN_SUB_REGION_SIZE,
    ): CropPlanResult {
        val validation = validateRegion(
            region = region,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            minSizeNorm = minSizeNorm,
        )
        if (validation is RegionValidationResult.Invalid) {
            return CropPlanResult.Invalid(validation.regionId, validation.reason)
        }

        val srcWidthPx = region.width * frameWidth
        val srcHeightPx = region.height * frameHeight
        val minScaleW = minOutputWidth.toFloat() / srcWidthPx
        val minScaleH = minOutputHeight.toFloat() / srcHeightPx
        val desiredScale = max(2.0f, max(minScaleW, minScaleH))
        val maxAllowedScale = maxOutputDim.toFloat() / max(srcWidthPx, srcHeightPx)
        val uniformScale = desiredScale.coerceAtMost(maxAllowedScale).coerceAtLeast(1.0f)

        val outputW = (srcWidthPx * uniformScale).roundToInt().coerceIn(16, maxOutputDim)
        val outputH = (srcHeightPx * uniformScale).roundToInt().coerceIn(16, maxOutputDim)

        return CropPlanResult.Valid(
            CropPlan(
                regionId = region.regionId,
                srcCenterX = region.centerX * frameWidth,
                srcCenterY = region.centerY * frameHeight,
                srcWidthPx = srcWidthPx,
                srcHeightPx = srcHeightPx,
                rotationDegrees = normalizeAngle360(region.rotationDegrees),
                outputWidth = outputW,
                outputHeight = outputH,
                scale = uniformScale,
            ),
        )
    }

    /**
     * Exact forward affine transform matching Matrix:
     * translate(-srcCenter) -> rotate(-rotationDegrees) -> scale(scale) -> translate(+outputCenter).
     */
    fun framePointToCropPoint(plan: CropPlan, frameX: Float, frameY: Float): Point2D {
        val dx = frameX - plan.srcCenterX
        val dy = frameY - plan.srcCenterY
        val unrotated = rotateOffsetPx(dx, dy, -plan.rotationDegrees)
        return Point2D(
            x = unrotated.x * plan.scale + plan.outputWidth * 0.5f,
            y = unrotated.y * plan.scale + plan.outputHeight * 0.5f,
        )
    }

    /**
     * Exact inverse affine transform mapping upright crop pixel coordinates back to camera frame pixel coordinates.
     */
    fun cropPointToFramePoint(plan: CropPlan, cropX: Float, cropY: Float): Point2D {
        val localDx = (cropX - plan.outputWidth * 0.5f) / plan.scale
        val localDy = (cropY - plan.outputHeight * 0.5f) / plan.scale
        val rotated = rotateOffsetPx(localDx, localDy, plan.rotationDegrees)
        return Point2D(
            x = rotated.x + plan.srcCenterX,
            y = rotated.y + plan.srcCenterY,
        )
    }

    private fun displayName(regionId: String): String = when (regionId) {
        CalibrationTarget.BABY.regionId -> CalibrationTarget.BABY.label
        CalibrationTarget.OXIMETER.regionId -> CalibrationTarget.OXIMETER.label
        CalibrationTarget.SPO2.regionId -> CalibrationTarget.SPO2.label
        CalibrationTarget.PULSE.regionId -> CalibrationTarget.PULSE.label
        else -> regionId
    }
}
