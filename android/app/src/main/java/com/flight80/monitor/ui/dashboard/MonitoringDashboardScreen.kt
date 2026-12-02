package com.flight80.monitor.ui.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.flight80.monitor.events.MonitoringEvent
import com.flight80.monitor.events.MonitoringEventType
import com.flight80.monitor.ui.camera.CameraUiState
import com.flight80.monitor.ui.camera.ConnectionStatus
import com.flight80.monitor.ui.camera.LiveCameraFeedBox
import com.flight80.monitor.ui.camera.TrackingOverlayCanvas
import com.flight80.monitor.ui.theme.Flight80Colors
import com.flight80.monitor.vision.ocr.MetricReadingState
import com.flight80.monitor.vision.ocr.OcrValidationStatus
import com.flight80.monitor.vision.tracking.TrackingStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MonitoringDashboardScreen(
    uiState: CameraUiState,
    player: ExoPlayer?,
    onAttachPlayerView: (PlayerView?) -> Unit,
    onDetachPlayerView: (PlayerView) -> Unit,
    onToggleOverlay: () -> Unit,
    onOpenCalibration: () -> Unit,
    onOpenConnect: () -> Unit,
    onAcknowledgeFluidAlert: () -> Unit,
    onSilenceLocalAlarm: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (uiState.localAlarmActive) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = Flight80Colors.ErrorContainer,
                border = BorderStroke(1.5.dp, Flight80Colors.Error),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Local Tablet Alarm Active (${uiState.localAlarmPriority?.label ?: "Alert"})",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color(0xFFFECACA),
                        )
                        Text(
                            text = "Check the baby and Flight-80 display. Remote phone acknowledgements never silence this tablet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFCA5A5),
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Button(
                        onClick = onSilenceLocalAlarm,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Flight80Colors.Error,
                            contentColor = Color.White,
                        ),
                    ) {
                        Text("Silence")
                    }
                }
            }
        }
        // 1. Live camera feed with optional tracking & ROI overlay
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
                    if (uiState.showOverlayOnDashboard) {
                        TrackingOverlayCanvas(
                            tracking = uiState.tracking,
                            calibration = uiState.savedCalibration,
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Flight80Colors.Surface)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (uiState.status == ConnectionStatus.CONNECTED) {
                            "Camera: ${uiState.status.label} (${uiState.selectedStream.label})"
                        } else {
                            "Camera: ${uiState.status.label}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.TextMuted,
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onToggleOverlay)
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = if (uiState.showOverlayOnDashboard) {
                                    Icons.Outlined.Visibility
                                } else {
                                    Icons.Outlined.VisibilityOff
                                },
                                contentDescription = "Toggle region overlay",
                                tint = Flight80Colors.Primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (uiState.showOverlayOnDashboard) "Regions On" else "Regions Off",
                                style = MaterialTheme.typography.bodySmall,
                                color = Flight80Colors.Primary,
                            )
                        }
                    }
                }
            }
        }

        // Calibration prompt if user hasn't saved calibration yet
        if (!uiState.savedCalibration.isCalibrated) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF1E293B),
                border = BorderStroke(1.dp, Flight80Colors.Primary.copy(alpha = 0.5f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Camera Calibration Required",
                            style = MaterialTheme.typography.titleMedium,
                            color = Flight80Colors.TextPrimary,
                        )
                        Text(
                            text = "Set the Baby region and Flight-80 display region before OCR and visual monitoring begin.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Flight80Colors.TextMuted,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Button(
                        onClick = onOpenCalibration,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Flight80Colors.Primary,
                            contentColor = Flight80Colors.OnPrimary,
                        ),
                    ) {
                        Text("Calibrate")
                    }
                }
            }
        } else if (uiState.status != ConnectionStatus.CONNECTED) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = Flight80Colors.SurfaceElevated,
                border = BorderStroke(1.dp, Flight80Colors.Border),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Connect the camera feed to resume live OCR and visual monitoring.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.TextMuted,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    OutlinedButton(onClick = onOpenConnect) {
                        Text("Connect")
                    }
                }
            }
        }

        // 2. Possible fluid event notification (if active)
        uiState.activeFluidAlertMessage?.let { alertMessage ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = Flight80Colors.ErrorContainer,
                border = BorderStroke(1.5.dp, Flight80Colors.Error),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = "Visual fluid notice",
                            tint = Flight80Colors.Error,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = alertMessage,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color(0xFFFECACA),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        OutlinedButton(
                            onClick = onAcknowledgeFluidAlert,
                            border = BorderStroke(1.dp, Flight80Colors.ErrorBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = Color(0xFFFECACA),
                            ),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Acknowledge")
                        }
                    }
                }
            }
        }

        // 3. Recalibration warning or invalid calibration error
        uiState.tracking.recalibrationWarningMessage?.let { warningText ->
            val isCalibrationError = uiState.tracking.calibrationErrorMessage != null ||
                uiState.ocr.calibrationError != null
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = if (isCalibrationError) Flight80Colors.ErrorContainer else Color(0xFF2B200B),
                border = BorderStroke(
                    1.dp,
                    if (isCalibrationError) Flight80Colors.Error else Flight80Colors.Connecting.copy(alpha = 0.7f),
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CenterFocusStrong,
                            contentDescription = null,
                            tint = if (isCalibrationError) Flight80Colors.Error else Flight80Colors.Connecting,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (isCalibrationError) "Calibration Error" else "Recalibration Recommended",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isCalibrationError) Color(0xFFFECACA) else Color(0xFFFDE68A),
                            )
                            Text(
                                text = uiState.ocr.calibrationError ?: warningText,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isCalibrationError) Color(0xFFFCA5A5) else Color(0xFFFCD34D),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onOpenCalibration,
                        border = BorderStroke(1.dp, if (isCalibrationError) Flight80Colors.Error else Flight80Colors.Connecting),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = if (isCalibrationError) Color(0xFFFECACA) else Flight80Colors.Connecting,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Recalibrate")
                    }
                }
            }
        }

        // 4. Flight-80 OCR Readings (SpO2 & Pulse) + OCR validation status
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
            border = BorderStroke(1.dp, Flight80Colors.Border),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MonitorHeart,
                            contentDescription = null,
                            tint = Flight80Colors.Primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Flight-80 OCR Readings",
                            style = MaterialTheme.typography.titleMedium,
                            color = Flight80Colors.TextPrimary,
                        )
                    }
                    Text(
                        text = uiState.ocr.overallStatusLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.TextMuted,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MetricReadingTile(
                        metric = uiState.ocr.spo2,
                        accentColor = Flight80Colors.Connected,
                        modifier = Modifier.weight(1f),
                    )
                    MetricReadingTile(
                        metric = uiState.ocr.pulse,
                        accentColor = Flight80Colors.Primary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 5. Status Grid: Connection, Baby Tracking, Oximeter Tracking, Visual Monitoring
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
            border = BorderStroke(1.dp, Flight80Colors.Border),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "System & Tracking Status",
                    style = MaterialTheme.typography.titleMedium,
                    color = Flight80Colors.TextPrimary,
                )

                StatusLineRow(
                    title = "Camera Connection",
                    value = uiState.status.label,
                    detail = uiState.selectedStream.label,
                    dotColor = when (uiState.status) {
                        ConnectionStatus.CONNECTED -> Flight80Colors.Connected
                        ConnectionStatus.CONNECTING, ConnectionStatus.RECONNECTING -> Flight80Colors.Connecting
                        ConnectionStatus.ERROR -> Flight80Colors.Error
                        ConnectionStatus.DISCONNECTED -> Flight80Colors.TextMuted
                    },
                )

                HorizontalDivider(color = Flight80Colors.Border)

                StatusLineRow(
                    title = "Baby Tracking",
                    value = uiState.tracking.baby.status.label,
                    detail = uiState.tracking.baby.detail,
                    dotColor = trackingStatusColor(uiState.tracking.baby.status),
                )

                HorizontalDivider(color = Flight80Colors.Border)

                StatusLineRow(
                    title = "Oximeter Tracking",
                    value = uiState.tracking.oximeter.status.label,
                    detail = uiState.tracking.oximeter.detail,
                    dotColor = trackingStatusColor(uiState.tracking.oximeter.status),
                )

                HorizontalDivider(color = Flight80Colors.Border)

                // Never display "Baby is safe" or assume no vomiting
                StatusLineRow(
                    title = "Visual Fluid Check (Experimental)",
                    value = when {
                        uiState.activeFluidAlertMessage != null -> "Check baby"
                        uiState.status != ConnectionStatus.CONNECTED -> "Paused"
                        !uiState.savedCalibration.isCalibrated -> "Calibration required"
                        uiState.fluidMonitoringBaselineReady -> "Active (no change flagged)"
                        else -> "Initializing baseline"
                    },
                    detail = "Visual assistance only — absence of notification does not confirm absence of fluid or vomiting.",
                    dotColor = if (uiState.activeFluidAlertMessage != null) {
                        Flight80Colors.Error
                    } else if (uiState.fluidMonitoringBaselineReady && uiState.status == ConnectionStatus.CONNECTED) {
                        Flight80Colors.Primary
                    } else {
                        Flight80Colors.TextMuted
                    },
                )
            }
        }

        // 6. Event History
        EventHistoryCard(events = uiState.eventHistory)

        // 7. Mandatory Safety Notice
        SafetyDisclaimerCard()

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun MetricReadingTile(
    metric: MetricReadingState,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val statusColor = when (metric.validationStatus) {
        OcrValidationStatus.VALIDATED -> Flight80Colors.Connected
        OcrValidationStatus.CONFIRMING -> Flight80Colors.Connecting
        OcrValidationStatus.INVALID_REJECTED,
        OcrValidationStatus.PAUSED_TRACKING_LOST,
        -> Flight80Colors.Error

        OcrValidationStatus.IDLE,
        OcrValidationStatus.NO_DIGITS,
        -> Flight80Colors.TextMuted
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Flight80Colors.SurfaceElevated,
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "${metric.label} (${metric.unit})",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = Flight80Colors.TextMuted,
            )
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = metric.displayValue,
                    fontSize = 34.sp,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = if (metric.validatedValue != null) accentColor else Flight80Colors.TextMuted,
                )
                Text(
                    text = metric.unit,
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                    modifier = Modifier.padding(bottom = 5.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Text(
                    text = when (metric.validationStatus) {
                        OcrValidationStatus.CONFIRMING ->
                            "Confirming (${metric.consecutiveMatches}/${metric.requiredMatches})"
                        OcrValidationStatus.INVALID_REJECTED ->
                            "Rejected (${metric.lastRejectedToken ?: "invalid"})"
                        else -> metric.validationStatus.label
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = statusColor,
                )
            }
        }
    }
}

@Composable
private fun StatusLineRow(
    title: String,
    value: String,
    detail: String,
    dotColor: Color,
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = Flight80Colors.TextPrimary,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Flight80Colors.TextPrimary,
                )
            }
        }
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = Flight80Colors.TextMuted,
        )
    }
}

@Composable
private fun EventHistoryCard(events: List<MonitoringEvent>) {
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.History,
                    contentDescription = null,
                    tint = Flight80Colors.Primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Event History",
                    style = MaterialTheme.typography.titleMedium,
                    color = Flight80Colors.TextPrimary,
                )
            }

            if (events.isEmpty()) {
                Text(
                    text = "No events recorded in this session yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )
            } else {
                events.take(15).forEachIndexed { index, event ->
                    if (index > 0) {
                        HorizontalDivider(color = Flight80Colors.Border.copy(alpha = 0.7f))
                    }
                    val badgeColor = when (event.type) {
                        MonitoringEventType.POSSIBLE_FLUID -> Flight80Colors.Error
                        MonitoringEventType.TRACKING_WARNING -> Flight80Colors.Connecting
                        MonitoringEventType.OCR_ALERT -> Flight80Colors.Primary
                        MonitoringEventType.CAMERA_STATUS -> Flight80Colors.TextMuted
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = event.type.title + if (event.occurrences > 1) " (×${event.occurrences})" else "",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = badgeColor,
                            )
                            Text(
                                text = timeFormatter.format(Date(event.timestampEpochMs)),
                                style = MaterialTheme.typography.labelMedium,
                                color = Flight80Colors.TextMuted,
                            )
                        }
                        Text(
                            text = event.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = Flight80Colors.TextPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SafetyDisclaimerCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Flight80Colors.SurfaceElevated,
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = "Safety disclaimer",
                tint = Flight80Colors.Primary,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Supplementary Visual Assistance Only",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Flight80Colors.TextPrimary,
                )
                Text(
                    text = "Flight-80 Monitor is not a medical device or a replacement for direct supervision. It cannot reliably detect aspiration, choking, breathing difficulty, or all vomiting events. Keep prescribed clinical monitoring and the Flight-80 oximeter's own alarms active at all times.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )
            }
        }
    }
}

private fun trackingStatusColor(status: TrackingStatus): Color = when (status) {
    TrackingStatus.LOCKED -> Flight80Colors.Connected
    TrackingStatus.AUTO_CORRECTED -> Flight80Colors.Primary
    TrackingStatus.LOW_CONFIDENCE -> Flight80Colors.Connecting
    TrackingStatus.RECALIBRATION_NEEDED -> Flight80Colors.Error
    TrackingStatus.UNCONFIGURED, TrackingStatus.PAUSED -> Flight80Colors.TextMuted
}
