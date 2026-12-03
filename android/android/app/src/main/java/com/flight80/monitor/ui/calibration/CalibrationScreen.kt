package com.flight80.monitor.ui.calibration

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.RotateLeft
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.CalibrationTarget
import com.flight80.monitor.calibration.DisplayLayoutMode
import com.flight80.monitor.calibration.NormalizedRegion
import com.flight80.monitor.calibration.Point2D
import com.flight80.monitor.calibration.RegionGeometry
import com.flight80.monitor.ui.camera.CameraUiState
import com.flight80.monitor.ui.camera.LiveCameraFeedBox
import com.flight80.monitor.ui.theme.Flight80Colors
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class DragMode {
    NONE,
    MOVE,
    ROTATE,
    CORNER_0,
    CORNER_1,
    CORNER_2,
    CORNER_3,
}

@Composable
fun CalibrationScreen(
    uiState: CameraUiState,
    player: ExoPlayer?,
    onAttachPlayerView: (PlayerView?) -> Unit,
    onDetachPlayerView: (PlayerView) -> Unit,
    onSelectTarget: (CalibrationTarget) -> Unit,
    onToggleVisibility: (CalibrationTarget) -> Unit,
    onUpdateRegion: (CalibrationTarget, NormalizedRegion) -> Unit,
    onAdjustRotation: (CalibrationTarget, Float) -> Unit,
    onSetRotation: (CalibrationTarget, Float) -> Unit,
    onSelectLayoutMode: (DisplayLayoutMode) -> Unit,
    onResetRegion: (CalibrationTarget) -> Unit,
    onSaveCalibration: () -> Unit,
    onCancelChanges: () -> Unit,
    onResetAll: () -> Unit,
    onOpenDashboard: () -> Unit,
) {
    val draft = uiState.draftCalibration
    val activeTarget = uiState.activeCalibrationTarget
    val activeRegion = draft.regionFor(activeTarget)
    val hasUnsavedChanges = draft != uiState.savedCalibration

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Live camera preview with interactive rotated regions
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
            border = BorderStroke(1.dp, Flight80Colors.Border),
        ) {
            Column {
                LiveCameraFeedBox(
                    uiState = uiState,
                    player = player,
                    onAttachPlayerView = onAttachPlayerView,
                    onDetachPlayerView = onDetachPlayerView,
                ) {
                    InteractiveCalibrationOverlay(
                        draft = draft,
                        activeTarget = activeTarget,
                        visibleTargets = uiState.visibleCalibrationRegions,
                        hasValidationError = uiState.calibrationValidationError != null,
                        onSelectTarget = onSelectTarget,
                        onUpdateRegion = onUpdateRegion,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Flight80Colors.Surface)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CropFree,
                        contentDescription = null,
                        tint = Flight80Colors.Primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Drag inside a box to move, drag corners to resize, or drag the top handle to rotate.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.TextMuted,
                    )
                }
            }
        }

        // Validation error alert if any region is out-of-bounds or too small
        uiState.calibrationValidationError?.let { errorText ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = Flight80Colors.ErrorContainer,
                border = BorderStroke(1.dp, Flight80Colors.ErrorBorder),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = "Calibration error",
                        tint = Flight80Colors.Error,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFECACA),
                    )
                }
            }
        }

        if (uiState.calibrationSavedBanner) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF0A2A20),
                border = BorderStroke(1.dp, Flight80Colors.Connected.copy(alpha = 0.6f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = Flight80Colors.Connected,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Calibration saved locally (${uiState.savedCalibration.displayLayoutMode.label}).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Flight80Colors.TextPrimary,
                        )
                    }
                    Text(
                        text = "Open Dashboard",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Flight80Colors.Primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onOpenDashboard)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
        }

        // 2. Orientation selector (Horizontal / Vertical / Custom)
        DisplayOrientationSelectorCard(
            selectedMode = draft.displayLayoutMode,
            onSelectMode = onSelectLayoutMode,
        )

        // 3. Independent Region Selector with Show/Hide Toggles
        RegionSelectorGrid(
            draft = draft,
            activeTarget = activeTarget,
            visibleTargets = uiState.visibleCalibrationRegions,
            onSelectTarget = onSelectTarget,
            onToggleVisibility = onToggleVisibility,
        )

        // 4. Active Region Rotation, Numeric Control & Individual Reset
        ActiveRegionControlsCard(
            target = activeTarget,
            region = activeRegion,
            onAdjustRotation = { delta -> onAdjustRotation(activeTarget, delta) },
            onSetRotation = { degrees -> onSetRotation(activeTarget, degrees) },
            onResetRegion = { onResetRegion(activeTarget) },
        )

        // 5. Normalized Coordinates Summary
        CalibrationRegionDetailsCard(
            draft = draft,
            saved = uiState.savedCalibration,
            hasUnsavedChanges = hasUnsavedChanges,
        )

        // 6. Save / Cancel / Reset All Action Controls (tablet-friendly >= 48dp touch targets)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onSaveCalibration,
                enabled = uiState.calibrationValidationError == null,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Flight80Colors.Primary,
                    contentColor = Flight80Colors.OnPrimary,
                    disabledContainerColor = Flight80Colors.SurfaceElevated,
                    disabledContentColor = Flight80Colors.TextMuted,
                ),
                modifier = Modifier
                    .weight(1.3f)
                    .heightIn(min = 50.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Save,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Save", fontWeight = FontWeight.SemiBold)
            }

            OutlinedButton(
                onClick = onCancelChanges,
                enabled = hasUnsavedChanges,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Flight80Colors.Border),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = Flight80Colors.TextPrimary,
                    disabledContentColor = Flight80Colors.TextMuted,
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 50.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Cancel")
            }

            OutlinedButton(
                onClick = onResetAll,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Flight80Colors.Border),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = Flight80Colors.TextPrimary,
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 50.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.RestartAlt,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Reset All")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun InteractiveCalibrationOverlay(
    draft: CalibrationConfig,
    activeTarget: CalibrationTarget,
    visibleTargets: Set<CalibrationTarget>,
    hasValidationError: Boolean,
    onSelectTarget: (CalibrationTarget) -> Unit,
    onUpdateRegion: (CalibrationTarget, NormalizedRegion) -> Unit,
) {
    val currentDraft by rememberUpdatedState(draft)
    val currentTarget by rememberUpdatedState(activeTarget)
    val currentVisible by rememberUpdatedState(visibleTargets)
    val textMeasurer = rememberTextMeasurer()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val aspect = widthPx / heightPx

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(widthPx, heightPx) {
                    var activeMode = DragMode.NONE
                    var dragTarget = currentTarget
                    var workingRegion = currentDraft.regionFor(dragTarget)
                    var rotateAnchorRegion = workingRegion
                    var rotateStartPointerAngle = 0f

                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val resolved = pickTargetAndMode(
                                startPx = Point2D(startOffset.x, startOffset.y),
                                draft = currentDraft,
                                preferredTarget = currentTarget,
                                visibleTargets = currentVisible,
                                widthPx = widthPx,
                                heightPx = heightPx,
                            )
                            dragTarget = resolved.first
                            activeMode = resolved.second
                            if (activeMode != DragMode.NONE) {
                                if (dragTarget != currentTarget) {
                                    onSelectTarget(dragTarget)
                                }
                                workingRegion = currentDraft.regionFor(dragTarget)
                                if (activeMode == DragMode.ROTATE) {
                                    rotateAnchorRegion = workingRegion
                                    val cx = workingRegion.centerX * widthPx
                                    val cy = workingRegion.centerY * heightPx
                                    rotateStartPointerAngle = atan2(
                                        startOffset.y - cy,
                                        startOffset.x - cx,
                                    ) * (180f / PI.toFloat())
                                }
                            }
                        },
                        onDragEnd = { activeMode = DragMode.NONE },
                        onDragCancel = { activeMode = DragMode.NONE },
                        onDrag = { change, dragAmount ->
                            if (activeMode == DragMode.NONE) return@detectDragGestures
                            change.consume()

                            workingRegion = when (activeMode) {
                                DragMode.MOVE -> {
                                    val dx = dragAmount.x / widthPx
                                    val dy = dragAmount.y / heightPx
                                    workingRegion.offsetClamped(dx, dy, aspectRatio = aspect)
                                }

                                DragMode.CORNER_0,
                                DragMode.CORNER_1,
                                DragMode.CORNER_2,
                                DragMode.CORNER_3,
                                -> {
                                    val cornerIdx = when (activeMode) {
                                        DragMode.CORNER_0 -> 0
                                        DragMode.CORNER_1 -> 1
                                        DragMode.CORNER_2 -> 2
                                        else -> 3
                                    }
                                    RegionGeometry.resizeRegionCornerFromScreenDelta(
                                        region = workingRegion,
                                        cornerIndex = cornerIdx,
                                        dragDxPx = dragAmount.x,
                                        dragDyPx = dragAmount.y,
                                        canvasWidthPx = widthPx,
                                        canvasHeightPx = heightPx,
                                        minSizeNorm = workingRegion.minSizeDefault,
                                    )
                                }

                                DragMode.ROTATE -> {
                                    val cx = rotateAnchorRegion.centerX * widthPx
                                    val cy = rotateAnchorRegion.centerY * heightPx
                                    val nowAngle = atan2(
                                        change.position.y - cy,
                                        change.position.x - cx,
                                    ) * (180f / PI.toFloat())
                                    val delta = nowAngle - rotateStartPointerAngle
                                    rotateAnchorRegion.withRotation(
                                        degrees = rotateAnchorRegion.rotationDegrees + delta,
                                        clampToFrame = true,
                                        aspectRatio = aspect,
                                    )
                                }

                                DragMode.NONE -> workingRegion
                            }
                            onUpdateRegion(dragTarget, workingRegion)
                        },
                    )
                },
        ) {
            // Draw inactive regions first, then active region on top
            val drawOrder = CalibrationTarget.entries
                .filter { it in visibleTargets }
                .sortedBy { it == activeTarget }

            val handleStalkPx = 30.dp.toPx()

            drawOrder.forEach { target ->
                val region = draft.regionFor(target)
                val isSelected = target == activeTarget
                val baseColor = regionColor(target)
                val cx = region.centerX * size.width
                val cy = region.centerY * size.height
                val w = region.width * size.width
                val h = region.height * size.height
                val topLeft = Offset(cx - w * 0.5f, cy - h * 0.5f)
                val isOximeterOuter = target == CalibrationTarget.OXIMETER

                rotate(degrees = region.rotationDegrees, pivot = Offset(cx, cy)) {
                    drawRect(
                        color = baseColor.copy(alpha = if (isSelected) 0.16f else 0.06f),
                        topLeft = topLeft,
                        size = Size(w, h),
                    )
                    drawRect(
                        color = if (hasValidationError && isSelected) Flight80Colors.Error else baseColor,
                        topLeft = topLeft,
                        size = Size(w, h),
                        style = Stroke(
                            width = if (isSelected) 2.6.dp.toPx() else 1.6.dp.toPx(),
                            pathEffect = if (isOximeterOuter && !isSelected) {
                                PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                            } else {
                                null
                            },
                        ),
                    )
                }

                // Draw crisp upright label badge anchored near top-left rotated corner
                val corners = RegionGeometry.rotatedCornersInPixels(region, size.width, size.height)
                val badgeAnchor = corners.minByOrNull { it.y * 1.2f + it.x * 0.2f } ?: Point2D(topLeft.x, topLeft.y)
                val badgeText = "${shortLabel(target)} ${region.rotationDegrees.roundToInt()}°"
                val layout = textMeasurer.measure(
                    text = badgeText,
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
                val padX = 6.dp.toPx()
                val padY = 2.dp.toPx()
                val bw = layout.size.width + padX * 2f
                val bh = layout.size.height + padY * 2f
                val bx = badgeAnchor.x.coerceIn(4f, (size.width - bw - 4f).coerceAtLeast(4f))
                val by = (badgeAnchor.y - bh - 4.dp.toPx()).coerceIn(4f, (size.height - bh - 4f).coerceAtLeast(4f))

                drawRoundRect(
                    color = baseColor.copy(alpha = if (isSelected) 0.94f else 0.72f),
                    topLeft = Offset(bx, by),
                    size = Size(bw, bh),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                )
                drawText(
                    textLayoutResult = layout,
                    topLeft = Offset(bx + padX, by + padY),
                )

                // Draw 4 corner resize handles and top rotation handle on the selected region
                if (isSelected) {
                    val cornerRadius = 9.dp.toPx()
                    corners.forEach { corner ->
                        drawCircle(
                            color = baseColor,
                            radius = cornerRadius,
                            center = Offset(corner.x, corner.y),
                        )
                        drawCircle(
                            color = Flight80Colors.Background,
                            radius = cornerRadius * 0.45f,
                            center = Offset(corner.x, corner.y),
                        )
                    }

                    val topCenter = RegionGeometry.topEdgeCenterPx(region, size.width, size.height)
                    val rotHandle = RegionGeometry.rotationHandlePositionPx(
                        region = region,
                        canvasWidthPx = size.width,
                        canvasHeightPx = size.height,
                        stalkPx = handleStalkPx,
                    )
                    val clampedRotX = rotHandle.x.coerceIn(14.dp.toPx(), size.width - 14.dp.toPx())
                    val clampedRotY = rotHandle.y.coerceIn(14.dp.toPx(), size.height - 14.dp.toPx())

                    drawLine(
                        color = baseColor,
                        start = Offset(topCenter.x, topCenter.y),
                        end = Offset(clampedRotX, clampedRotY),
                        strokeWidth = 2.dp.toPx(),
                    )
                    drawCircle(
                        color = baseColor,
                        radius = 12.dp.toPx(),
                        center = Offset(clampedRotX, clampedRotY),
                    )
                    drawCircle(
                        color = Flight80Colors.Background,
                        radius = 7.dp.toPx(),
                        center = Offset(clampedRotX, clampedRotY),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
        }
    }
}

private fun pickTargetAndMode(
    startPx: Point2D,
    draft: CalibrationConfig,
    preferredTarget: CalibrationTarget,
    visibleTargets: Set<CalibrationTarget>,
    widthPx: Float,
    heightPx: Float,
): Pair<CalibrationTarget, DragMode> {
    val handleHitRadiusPx = 46f
    val stalkPx = 48f
    val nx = (startPx.x / widthPx).coerceIn(0f, 1f)
    val ny = (startPx.y / heightPx).coerceIn(0f, 1f)
    val aspect = widthPx / heightPx

    // 1. Highest priority: active visible region's rotation handle or corner handles
    if (preferredTarget in visibleTargets) {
        val activeRegion = draft.regionFor(preferredTarget)
        val rotHandle = RegionGeometry.rotationHandlePositionPx(
            region = activeRegion,
            canvasWidthPx = widthPx,
            canvasHeightPx = heightPx,
            stalkPx = stalkPx,
        )
        val clampedRotX = rotHandle.x.coerceIn(18f, widthPx - 18f)
        val clampedRotY = rotHandle.y.coerceIn(18f, heightPx - 18f)
        if (hypot(startPx.x - clampedRotX, startPx.y - clampedRotY) <= handleHitRadiusPx) {
            return preferredTarget to DragMode.ROTATE
        }

        val corners = RegionGeometry.rotatedCornersInPixels(activeRegion, widthPx, heightPx)
        val cornerModes = listOf(
            DragMode.CORNER_0,
            DragMode.CORNER_1,
            DragMode.CORNER_2,
            DragMode.CORNER_3,
        )
        val nearestActiveCorner = corners
            .mapIndexed { idx, pt -> cornerModes[idx] to hypot(startPx.x - pt.x, startPx.y - pt.y) }
            .minByOrNull { it.second }
        if (nearestActiveCorner != null && nearestActiveCorner.second <= handleHitRadiusPx) {
            return preferredTarget to nearestActiveCorner.first
        }

        if (RegionGeometry.containsPointNormalized(
                region = activeRegion,
                nx = nx,
                ny = ny,
                aspectRatio = aspect,
                canvasWidthPx = widthPx,
                canvasHeightPx = heightPx,
            )
        ) {
            return preferredTarget to DragMode.MOVE
        }
    }

    // 2. Next priority: smaller/inner visible regions first so SpO2 & Pulse inside Flight-80 are easy to tap
    val searchOrder = listOf(
        CalibrationTarget.SPO2,
        CalibrationTarget.PULSE,
        CalibrationTarget.BABY,
        CalibrationTarget.OXIMETER,
    ).filter { it in visibleTargets }

    for (target in searchOrder) {
        val region = draft.regionFor(target)
        if (RegionGeometry.containsPointNormalized(
                region = region,
                nx = nx,
                ny = ny,
                aspectRatio = aspect,
                paddingPx = 10f,
                canvasWidthPx = widthPx,
                canvasHeightPx = heightPx,
            )
        ) {
            return target to DragMode.MOVE
        }
    }

    return preferredTarget to DragMode.NONE
}

@Composable
private fun DisplayOrientationSelectorCard(
    selectedMode: DisplayLayoutMode,
    onSelectMode: (DisplayLayoutMode) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Flight-80 Display Layout",
                style = MaterialTheme.typography.titleMedium,
                color = Flight80Colors.TextPrimary,
            )
            Text(
                text = "Choose Horizontal (side by side) or Vertical (stacked) to arrange SpO2 & Pulse inside the display box, or Custom for free placement.",
                style = MaterialTheme.typography.bodySmall,
                color = Flight80Colors.TextMuted,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DisplayLayoutMode.entries.forEach { mode ->
                    val isSelected = selectedMode == mode
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelectMode(mode) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) Flight80Colors.Primary.copy(alpha = 0.16f) else Flight80Colors.SurfaceElevated,
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) Flight80Colors.Primary else Flight80Colors.Border,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isSelected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RegionSelectorGrid(
    draft: CalibrationConfig,
    activeTarget: CalibrationTarget,
    visibleTargets: Set<CalibrationTarget>,
    onSelectTarget: (CalibrationTarget) -> Unit,
    onToggleVisibility: (CalibrationTarget) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val rows = listOf(
            listOf(CalibrationTarget.BABY, CalibrationTarget.OXIMETER),
            listOf(CalibrationTarget.SPO2, CalibrationTarget.PULSE),
        )
        rows.forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                pair.forEach { target ->
                    val isSelected = activeTarget == target
                    val isVisible = target in visibleTargets
                    val accent = regionColor(target)
                    val region = draft.regionFor(target)

                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 64.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectTarget(target) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) accent.copy(alpha = 0.14f) else Flight80Colors.Surface,
                        border = BorderStroke(
                            width = if (isSelected) 1.8.dp else 1.dp,
                            color = if (isSelected) accent else Flight80Colors.Border,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Surface(
                                        modifier = Modifier.size(10.dp),
                                        shape = CircleShape,
                                        color = accent,
                                    ) {}
                                    Text(
                                        text = target.label,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (isSelected) accent else Flight80Colors.TextPrimary,
                                    )
                                }
                                Text(
                                    text = "Angle ${region.rotationDegrees.roundToInt()}° • ${if (isVisible) "Visible" else "Hidden"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Flight80Colors.TextMuted,
                                )
                            }

                            IconButton(
                                onClick = { onToggleVisibility(target) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = if (isVisible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                                    contentDescription = if (isVisible) "Hide ${target.label}" else "Show ${target.label}",
                                    tint = if (isVisible) accent else Flight80Colors.TextMuted,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveRegionControlsCard(
    target: CalibrationTarget,
    region: NormalizedRegion,
    onAdjustRotation: (Float) -> Unit,
    onSetRotation: (Float) -> Unit,
    onResetRegion: () -> Unit,
) {
    val accent = regionColor(target)
    val currentDegrees = region.rotationDegrees.roundToInt()
    var angleInput by remember(target) { mutableStateOf(currentDegrees.toString()) }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(currentDegrees, target) {
        angleInput = currentDegrees.toString()
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        text = "${target.label} Controls",
                        style = MaterialTheme.typography.titleMedium,
                        color = accent,
                    )
                    Text(
                        text = "Rotation: ${currentDegrees}° (fine 1° step or numeric entry)",
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.TextMuted,
                    )
                }
                OutlinedButton(
                    onClick = onResetRegion,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, Flight80Colors.Border),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reset Region")
                }
            }

            // Fine 1-degree and 15-degree rotation steppers (large >= 48dp touch targets)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { onAdjustRotation(-15f) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Flight80Colors.Border),
                ) {
                    Text("-15°", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { onAdjustRotation(-1f) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                ) {
                    Icon(Icons.Outlined.RotateLeft, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("1°", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { onAdjustRotation(1f) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                ) {
                    Text("1°", fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.width(2.dp))
                    Icon(Icons.Outlined.RotateRight, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                OutlinedButton(
                    onClick = { onAdjustRotation(15f) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Flight80Colors.Border),
                ) {
                    Text("+15°", fontWeight = FontWeight.SemiBold)
                }
            }

            // Quick 90-degree presets + optional numeric rotation control
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(0, 90, 180, 270).forEach { preset ->
                    val isPresetActive = currentDegrees == preset
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSetRotation(preset.toFloat()) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isPresetActive) accent.copy(alpha = 0.16f) else Flight80Colors.SurfaceElevated,
                        border = BorderStroke(1.dp, if (isPresetActive) accent else Flight80Colors.Border),
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${preset}°",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isPresetActive) accent else Flight80Colors.TextPrimary,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = angleInput,
                    onValueChange = { raw ->
                        val cleaned = raw.filter { it.isDigit() || it == '-' || it == '.' }.take(6)
                        angleInput = cleaned
                    },
                    singleLine = true,
                    label = { Text("Exact Angle (°)") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            angleInput.toFloatOrNull()?.let { onSetRotation(it) }
                            focusManager.clearFocus()
                        },
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = Flight80Colors.Border,
                        focusedLabelColor = accent,
                        unfocusedLabelColor = Flight80Colors.TextMuted,
                        focusedTextColor = Flight80Colors.TextPrimary,
                        unfocusedTextColor = Flight80Colors.TextPrimary,
                    ),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        angleInput.toFloatOrNull()?.let { onSetRotation(it) }
                        focusManager.clearFocus()
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = Color.Black,
                    ),
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Text("Apply", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun CalibrationRegionDetailsCard(
    draft: CalibrationConfig,
    saved: CalibrationConfig,
    hasUnsavedChanges: Boolean,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Normalized Regions (Saved Locally)",
                    style = MaterialTheme.typography.titleMedium,
                    color = Flight80Colors.TextPrimary,
                )
                Text(
                    text = when {
                        hasUnsavedChanges -> "Unsaved edits"
                        saved.isCalibrated -> "Saved"
                        else -> "Not saved"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        hasUnsavedChanges -> Flight80Colors.Connecting
                        saved.isCalibrated -> Flight80Colors.Connected
                        else -> Flight80Colors.Connecting
                    },
                )
            }

            CalibrationTarget.entries.forEach { target ->
                val region = draft.regionFor(target)
                Text(
                    text = "${shortLabel(target)}: ${formatRegion(region)}",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = regionColor(target),
                )
            }
        }
    }
}

private fun regionColor(target: CalibrationTarget): Color = when (target) {
    CalibrationTarget.BABY -> Flight80Colors.RegionBaby
    CalibrationTarget.OXIMETER -> Flight80Colors.RegionOximeter
    CalibrationTarget.SPO2 -> Flight80Colors.RegionSpo2
    CalibrationTarget.PULSE -> Flight80Colors.RegionPulse
}

private fun shortLabel(target: CalibrationTarget): String = when (target) {
    CalibrationTarget.BABY -> "Baby"
    CalibrationTarget.OXIMETER -> "Flight-80"
    CalibrationTarget.SPO2 -> "SpO2"
    CalibrationTarget.PULSE -> "Pulse"
}

private fun formatRegion(region: NormalizedRegion): String {
    fun pct(v: Float) = "${(v * 100f).roundToInt()}%"
    return "C=(${pct(region.centerX)},${pct(region.centerY)}) ${pct(region.width)}×${pct(region.height)} @ ${region.rotationDegrees.roundToInt()}°"
}
