package com.flight80.monitor.ui.calibration

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.CalibrationTarget
import com.flight80.monitor.calibration.NormalizedRect
import com.flight80.monitor.ui.camera.CameraUiState
import com.flight80.monitor.ui.camera.LiveCameraFeedBox
import com.flight80.monitor.ui.theme.Flight80Colors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class DragMode {
    NONE,
    MOVE,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
}

@Composable
fun CalibrationScreen(
    uiState: CameraUiState,
    player: ExoPlayer?,
    onAttachPlayerView: (PlayerView?) -> Unit,
    onDetachPlayerView: (PlayerView) -> Unit,
    onSelectTarget: (CalibrationTarget) -> Unit,
    onUpdateRegion: (CalibrationTarget, NormalizedRect) -> Unit,
    onSaveCalibration: () -> Unit,
    onResetDraft: () -> Unit,
    onOpenDashboard: () -> Unit,
) {
    val draft = uiState.draftCalibration

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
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
                        activeTarget = uiState.activeCalibrationTarget,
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
                        text = "Drag inside a box to move it, or drag any corner handle to resize.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.TextMuted,
                    )
                }
            }
        }

        TargetRegionSelectorRow(
            activeTarget = uiState.activeCalibrationTarget,
            onSelectTarget = onSelectTarget,
        )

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
                            text = "Calibration saved locally.",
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
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }

        CalibrationRegionDetailsCard(
            draft = draft,
            saved = uiState.savedCalibration,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Button(
                onClick = onSaveCalibration,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Flight80Colors.Primary,
                    contentColor = Flight80Colors.OnPrimary,
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Save,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Save Calibration", fontWeight = FontWeight.SemiBold)
            }

            OutlinedButton(
                onClick = onResetDraft,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, Flight80Colors.Border),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = Flight80Colors.TextPrimary,
                ),
                modifier = Modifier.height(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.RestartAlt,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Reset")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun InteractiveCalibrationOverlay(
    draft: CalibrationConfig,
    activeTarget: CalibrationTarget,
    onSelectTarget: (CalibrationTarget) -> Unit,
    onUpdateRegion: (CalibrationTarget, NormalizedRect) -> Unit,
) {
    val currentDraft by rememberUpdatedState(draft)
    val currentTarget by rememberUpdatedState(activeTarget)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(widthPx, heightPx) {
                    var activeMode = DragMode.NONE
                    var dragTarget = currentTarget
                    var workingRect = when (dragTarget) {
                        CalibrationTarget.BABY -> currentDraft.babyRegion
                        CalibrationTarget.OXIMETER -> currentDraft.oximeterRegion
                    }

                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val nx = (startOffset.x / widthPx).coerceIn(0f, 1f)
                            val ny = (startOffset.y / heightPx).coerceIn(0f, 1f)

                            val resolved = pickTargetAndMode(
                                nx = nx,
                                ny = ny,
                                draft = currentDraft,
                                preferredTarget = currentTarget,
                                widthPx = widthPx,
                                heightPx = heightPx,
                            )
                            dragTarget = resolved.first
                            activeMode = resolved.second
                            if (dragTarget != currentTarget) {
                                onSelectTarget(dragTarget)
                            }
                            workingRect = when (dragTarget) {
                                CalibrationTarget.BABY -> currentDraft.babyRegion
                                CalibrationTarget.OXIMETER -> currentDraft.oximeterRegion
                            }
                        },
                        onDragEnd = { activeMode = DragMode.NONE },
                        onDragCancel = { activeMode = DragMode.NONE },
                        onDrag = { change, dragAmount ->
                            if (activeMode == DragMode.NONE) return@detectDragGestures
                            change.consume()

                            val dx = dragAmount.x / widthPx
                            val dy = dragAmount.y / heightPx
                            val minSize = NormalizedRect.MIN_REGION_SIZE

                            workingRect = when (activeMode) {
                                DragMode.MOVE -> workingRect.offsetClamped(dx, dy)
                                DragMode.TOP_LEFT -> workingRect.copy(
                                    left = (workingRect.left + dx).coerceIn(0f, workingRect.right - minSize),
                                    top = (workingRect.top + dy).coerceIn(0f, workingRect.bottom - minSize),
                                )
                                DragMode.TOP_RIGHT -> workingRect.copy(
                                    right = (workingRect.right + dx).coerceIn(workingRect.left + minSize, 1f),
                                    top = (workingRect.top + dy).coerceIn(0f, workingRect.bottom - minSize),
                                )
                                DragMode.BOTTOM_LEFT -> workingRect.copy(
                                    left = (workingRect.left + dx).coerceIn(0f, workingRect.right - minSize),
                                    bottom = (workingRect.bottom + dy).coerceIn(workingRect.top + minSize, 1f),
                                )
                                DragMode.BOTTOM_RIGHT -> workingRect.copy(
                                    right = (workingRect.right + dx).coerceIn(workingRect.left + minSize, 1f),
                                    bottom = (workingRect.bottom + dy).coerceIn(workingRect.top + minSize, 1f),
                                )
                                DragMode.NONE -> workingRect
                            }
                            onUpdateRegion(dragTarget, workingRect)
                        },
                    )
                },
        ) {
            // Draw inactive first, active on top
            val drawOrder = if (activeTarget == CalibrationTarget.BABY) {
                listOf(CalibrationTarget.OXIMETER, CalibrationTarget.BABY)
            } else {
                listOf(CalibrationTarget.BABY, CalibrationTarget.OXIMETER)
            }

            drawOrder.forEach { target ->
                val rect = if (target == CalibrationTarget.BABY) draft.babyRegion else draft.oximeterRegion
                val isSelected = target == activeTarget
                val baseColor = if (target == CalibrationTarget.BABY) {
                    Flight80Colors.Primary
                } else {
                    Flight80Colors.Connected
                }

                val left = rect.left * size.width
                val top = rect.top * size.height
                val w = rect.width * size.width
                val h = rect.height * size.height

                drawRect(
                    color = baseColor.copy(alpha = if (isSelected) 0.14f else 0.06f),
                    topLeft = Offset(left, top),
                    size = Size(w, h),
                )
                drawRect(
                    color = baseColor,
                    topLeft = Offset(left, top),
                    size = Size(w, h),
                    style = Stroke(width = if (isSelected) 2.5.dp.toPx() else 1.5.dp.toPx()),
                )

                // Show separate SpO2 (top) and Pulse (bottom) sub-regions inside Flight-80 box
                if (target == CalibrationTarget.OXIMETER) {
                    val spo2Rect = rect.resolveSubRegion(draft.spo2SubRegion)
                    val pulseRect = rect.resolveSubRegion(draft.pulseSubRegion)
                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)

                    drawRect(
                        color = Flight80Colors.Connected.copy(alpha = 0.85f),
                        topLeft = Offset(spo2Rect.left * size.width, spo2Rect.top * size.height),
                        size = Size(spo2Rect.width * size.width, spo2Rect.height * size.height),
                        style = Stroke(width = 1.2.dp.toPx(), pathEffect = dash),
                    )
                    drawRect(
                        color = Flight80Colors.Primary.copy(alpha = 0.85f),
                        topLeft = Offset(pulseRect.left * size.width, pulseRect.top * size.height),
                        size = Size(pulseRect.width * size.width, pulseRect.height * size.height),
                        style = Stroke(width = 1.2.dp.toPx(), pathEffect = dash),
                    )
                }

                if (isSelected) {
                    val handleRadius = 7.dp.toPx()
                    val corners = listOf(
                        Offset(left, top),
                        Offset(left + w, top),
                        Offset(left, top + h),
                        Offset(left + w, top + h),
                    )
                    corners.forEach { corner ->
                        drawCircle(color = baseColor, radius = handleRadius, center = corner)
                        drawCircle(color = Flight80Colors.Background, radius = handleRadius * 0.45f, center = corner)
                    }
                }
            }
        }
    }
}

private fun pickTargetAndMode(
    nx: Float,
    ny: Float,
    draft: CalibrationConfig,
    preferredTarget: CalibrationTarget,
    widthPx: Float,
    heightPx: Float,
): Pair<CalibrationTarget, DragMode> {
    val handleHitRadiusPx = 36f
    val pxX = nx * widthPx
    val pxY = ny * heightPx

    val orderedTargets = if (preferredTarget == CalibrationTarget.BABY) {
        listOf(CalibrationTarget.BABY, CalibrationTarget.OXIMETER)
    } else {
        listOf(CalibrationTarget.OXIMETER, CalibrationTarget.BABY)
    }

    for (target in orderedTargets) {
        val rect = if (target == CalibrationTarget.BABY) draft.babyRegion else draft.oximeterRegion
        val l = rect.left * widthPx
        val t = rect.top * heightPx
        val r = rect.right * widthPx
        val b = rect.bottom * heightPx

        val cornerCandidates = listOf(
            DragMode.TOP_LEFT to hypot(pxX - l, pxY - t),
            DragMode.TOP_RIGHT to hypot(pxX - r, pxY - t),
            DragMode.BOTTOM_LEFT to hypot(pxX - l, pxY - b),
            DragMode.BOTTOM_RIGHT to hypot(pxX - r, pxY - b),
        )
        val closestCorner = cornerCandidates.minByOrNull { it.second }
        if (closestCorner != null && closestCorner.second <= handleHitRadiusPx) {
            return target to closestCorner.first
        }

        if (nx in rect.left..rect.right && ny in rect.top..rect.bottom) {
            return target to DragMode.MOVE
        }
    }

    // Fallback: pick nearest center if tapped slightly outside
    val babyDist = abs(nx - draft.babyRegion.centerX) + abs(ny - draft.babyRegion.centerY)
    val oxDist = abs(nx - draft.oximeterRegion.centerX) + abs(ny - draft.oximeterRegion.centerY)
    return (if (babyDist <= oxDist) CalibrationTarget.BABY else CalibrationTarget.OXIMETER) to DragMode.NONE
}

@Composable
private fun TargetRegionSelectorRow(
    activeTarget: CalibrationTarget,
    onSelectTarget: (CalibrationTarget) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        listOf(CalibrationTarget.BABY, CalibrationTarget.OXIMETER).forEach { target ->
            val isSelected = activeTarget == target
            val accent = if (target == CalibrationTarget.BABY) {
                Flight80Colors.Primary
            } else {
                Flight80Colors.Connected
            }
            val subtitle = if (target == CalibrationTarget.BABY) {
                "Face, mouth, nose & bedding"
            } else {
                "Entire display (SpO2 top, Pulse bottom)"
            }

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelectTarget(target) },
                shape = RoundedCornerShape(10.dp),
                color = if (isSelected) accent.copy(alpha = 0.14f) else Flight80Colors.Surface,
                border = BorderStroke(
                    width = if (isSelected) 1.5.dp else 1.dp,
                    color = if (isSelected) accent else Flight80Colors.Border,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = target.label,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (isSelected) accent else Flight80Colors.TextPrimary,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.TextMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun CalibrationRegionDetailsCard(
    draft: CalibrationConfig,
    saved: CalibrationConfig,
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Normalized Coordinates (Saved Locally)",
                    style = MaterialTheme.typography.titleMedium,
                    color = Flight80Colors.TextPrimary,
                )
                Text(
                    text = if (saved.isCalibrated) "Saved" else "Not saved",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (saved.isCalibrated) Flight80Colors.Connected else Flight80Colors.Connecting,
                )
            }

            Text(
                text = "Baby Region: ${formatNormalized(draft.babyRegion)}",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = Flight80Colors.Primary,
            )
            Text(
                text = "Flight-80 Region: ${formatNormalized(draft.oximeterRegion)}",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = Flight80Colors.Connected,
            )
            Text(
                text = "Note: Position the Flight-80 box so SpO2 (%) sits in the upper half and Pulse (bpm) sits in the lower half.",
                style = MaterialTheme.typography.bodySmall,
                color = Flight80Colors.TextMuted,
            )
        }
    }
}

private fun formatNormalized(rect: NormalizedRect): String {
    fun pct(v: Float) = "${(v * 100f).roundToInt()}%"
    return "L=${pct(rect.left)} T=${pct(rect.top)} W=${pct(rect.width)} H=${pct(rect.height)}"
}
