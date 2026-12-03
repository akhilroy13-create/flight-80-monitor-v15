package com.flight80.monitor.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import com.flight80.monitor.calibration.CropPlan
import com.flight80.monitor.calibration.NormalizedRegion
import com.flight80.monitor.calibration.RegionGeometry
import com.flight80.monitor.calibration.RegionValidationResult

/**
 * Extracts and un-rotates only the calibrated target region from a camera frame bitmap
 * using an affine Matrix transform, without rotating the full camera image.
 */
object BitmapRegionCropper {

    fun cropRotatedRegion(
        frameBitmap: Bitmap,
        plan: CropPlan,
        highContrastForOcr: Boolean = false,
    ): Bitmap {
        val output = Bitmap.createBitmap(
            plan.outputWidth.coerceAtLeast(1),
            plan.outputHeight.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        val canvas = Canvas(output)
        val matrix = Matrix().apply {
            postTranslate(-plan.srcCenterX, -plan.srcCenterY)
            postRotate(-plan.rotationDegrees)
            postScale(plan.scale, plan.scale)
            postTranslate(plan.outputWidth * 0.5f, plan.outputHeight * 0.5f)
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            isFilterBitmap = true
            if (highContrastForOcr) {
                colorFilter = highContrastGrayscaleFilter()
            }
        }
        canvas.drawBitmap(frameBitmap, matrix, paint)
        return output
    }

    /**
     * Samples a rotated [region] directly into a fixed [gridW] x [gridH] upright bitmap
     * for lightweight similarity or visual fluid-change analysis.
     */
    fun cropRegionToExactGrid(
        frameBitmap: Bitmap,
        region: NormalizedRegion,
        gridW: Int,
        gridH: Int,
        minSizeNorm: Float = NormalizedRegion.MIN_SUB_REGION_SIZE,
    ): Bitmap? {
        val validation = RegionGeometry.validateRegion(
            region = region,
            frameWidth = frameBitmap.width,
            frameHeight = frameBitmap.height,
            minSizeNorm = minSizeNorm,
        )
        if (validation is RegionValidationResult.Invalid) {
            return null
        }

        val safeGridW = gridW.coerceAtLeast(1)
        val safeGridH = gridH.coerceAtLeast(1)
        val srcCenterX = region.centerX * frameBitmap.width
        val srcCenterY = region.centerY * frameBitmap.height
        val srcW = (region.width * frameBitmap.width).coerceAtLeast(1f)
        val srcH = (region.height * frameBitmap.height).coerceAtLeast(1f)

        val output = Bitmap.createBitmap(safeGridW, safeGridH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val matrix = Matrix().apply {
            postTranslate(-srcCenterX, -srcCenterY)
            postRotate(-RegionGeometry.normalizeAngle360(region.rotationDegrees))
            postScale(safeGridW / srcW, safeGridH / srcH)
            postTranslate(safeGridW * 0.5f, safeGridH * 0.5f)
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            isFilterBitmap = true
        }
        canvas.drawBitmap(frameBitmap, matrix, paint)
        return output
    }

    private fun highContrastGrayscaleFilter(): ColorMatrixColorFilter {
        val contrastMatrix = ColorMatrix().apply {
            setSaturation(0f)
            val contrast = 1.45f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            postConcat(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
        }
        return ColorMatrixColorFilter(contrastMatrix)
    }
}
