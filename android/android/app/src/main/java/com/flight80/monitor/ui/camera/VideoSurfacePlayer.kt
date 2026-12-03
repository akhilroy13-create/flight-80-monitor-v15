package com.flight80.monitor.ui.camera

import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.NormalizedRegion
import com.flight80.monitor.ui.theme.Flight80Colors
import com.flight80.monitor.vision.tracking.TrackingSnapshot
import com.flight80.monitor.vision.tracking.TrackingStatus

@OptIn(UnstableApi::class)
@Composable
fun LiveCameraFeedBox(
    uiState: CameraUiState,
    player: ExoPlayer?,
    onAttachPlayerView: (PlayerView?) -> Unit,
    onDetachPlayerView: (PlayerView) -> Unit,
    modifier: Modifier = Modifier,
    overlayContent: @Composable BoxScope.() -> Unit = {},
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(uiState.videoAspectRatio)
            .background(Flight80Colors.VideoSurface),
        contentAlignment = Alignment.Center,
    ) {
        if (player != null) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShutterBackgroundColor(AndroidColor.BLACK)
                        keepScreenOn = true
                        onAttachPlayerView(this)
                    }
                },
                update = { playerView ->
                    if (playerView.player !== player) {
                        playerView.player = player
                    }
                    playerView.keepScreenOn = uiState.isConnectingOrConnected
                    onAttachPlayerView(playerView)
                },
                onRelease = { playerView ->
                    playerView.keepScreenOn = false
                    onDetachPlayerView(playerView)
                    playerView.player = null
                },
            )
        }

        when (uiState.status) {
            ConnectionStatus.DISCONNECTED -> {
                FeedOverlayMessage(
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.VideocamOff,
                            contentDescription = null,
                            tint = Flight80Colors.TextMuted,
                            modifier = Modifier.size(34.dp),
                        )
                    },
                    title = "No active camera stream",
                    subtitle = "Connect your Imou camera on the Connect tab.",
                )
            }

            ConnectionStatus.CONNECTING, ConnectionStatus.RECONNECTING -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(horizontal = 24.dp),
                    ) {
                        CircularProgressIndicator(
                            color = Flight80Colors.Primary,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(34.dp),
                        )
                        Text(
                            text = if (uiState.status == ConnectionStatus.CONNECTING) {
                                "Connecting to ${uiState.selectedStream.label}…"
                            } else {
                                "Buffering ${uiState.selectedStream.label}…"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Flight80Colors.TextPrimary,
                        )
                    }
                }
            }

            ConnectionStatus.ERROR -> {
                FeedOverlayMessage(
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = Flight80Colors.Error,
                            modifier = Modifier.size(34.dp),
                        )
                    },
                    title = "Stream unavailable",
                    subtitle = "Check the error message on the Connect tab to retry.",
                )
            }

            ConnectionStatus.CONNECTED -> {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.68f))
                        .border(1.dp, Flight80Colors.Border, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Flight80Colors.Connected),
                    )
                    Text(
                        text = if (uiState.hasVideoDimensions) {
                            "LIVE • ${uiState.selectedStream.label} • ${uiState.videoWidth}×${uiState.videoHeight}"
                        } else {
                            "LIVE • ${uiState.selectedStream.label}"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = Flight80Colors.TextPrimary,
                    )
                }
            }
        }

        overlayContent()
    }
}

@Composable
fun TrackingOverlayCanvas(
    tracking: TrackingSnapshot,
    calibration: CalibrationConfig,
    modifier: Modifier = Modifier,
) {
    if (!calibration.isCalibrated) return

    Canvas(modifier = modifier.fillMaxSize()) {
        val babyRegion = tracking.baby.rotatedRegion ?: calibration.baby
        val babyColor = if (tracking.baby.status == TrackingStatus.RECALIBRATION_NEEDED) {
            Flight80Colors.Error
        } else {
            Flight80Colors.RegionBaby
        }

        drawRotatedNormalizedBox(
            region = babyRegion,
            color = babyColor,
            strokeWidthPx = 2.dp.toPx(),
        )

        // Active mouth / nose / chin + bedding monitoring sub-zone (rotated with baby region)
        drawRotatedNormalizedBox(
            region = tracking.activeMouthRegion,
            color = Color(0xFFF59E0B),
            strokeWidthPx = 1.5.dp.toPx(),
            dashed = true,
        )

        val oxRegion = tracking.oximeter.rotatedRegion ?: calibration.oximeter
        val oxColor = if (tracking.oximeter.status == TrackingStatus.RECALIBRATION_NEEDED) {
            Flight80Colors.Error
        } else {
            Flight80Colors.RegionOximeter
        }

        drawRotatedNormalizedBox(
            region = oxRegion,
            color = oxColor,
            strokeWidthPx = 2.dp.toPx(),
        )

        val spo2Region = tracking.spo2.rotatedRegion ?: calibration.spo2
        val pulseRegion = tracking.pulse.rotatedRegion ?: calibration.pulse

        drawRotatedNormalizedBox(
            region = spo2Region,
            color = Flight80Colors.RegionSpo2,
            strokeWidthPx = 1.6.dp.toPx(),
            dashed = true,
        )
        drawRotatedNormalizedBox(
            region = pulseRegion,
            color = Flight80Colors.RegionPulse,
            strokeWidthPx = 1.6.dp.toPx(),
            dashed = true,
        )
    }
}

private fun DrawScope.drawRotatedNormalizedBox(
    region: NormalizedRegion,
    color: Color,
    strokeWidthPx: Float,
    dashed: Boolean = false,
) {
    val cx = region.centerX * size.width
    val cy = region.centerY * size.height
    val w = region.width * size.width
    val h = region.height * size.height
    val topLeft = Offset(cx - w * 0.5f, cy - h * 0.5f)

    val pathEffect = if (dashed) {
        PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
    } else {
        null
    }

    rotate(degrees = region.rotationDegrees, pivot = Offset(cx, cy)) {
        drawRect(
            color = color,
            topLeft = topLeft,
            size = Size(w, h),
            style = Stroke(width = strokeWidthPx, pathEffect = pathEffect),
        )
    }
}

@Composable
private fun FeedOverlayMessage(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
) {
    Column(
        modifier = Modifier.padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        icon()
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = Flight80Colors.TextPrimary,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = Flight80Colors.TextMuted,
        )
    }
}
