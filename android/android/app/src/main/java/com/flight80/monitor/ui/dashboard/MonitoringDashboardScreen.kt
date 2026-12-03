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
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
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
import com.flight80.monitor.alerts.ActiveConditionRecord
import com.flight80.monitor.alerts.AlertClassification
import com.flight80.monitor.alerts.AlertLifecycleState
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.alerts.SustainedPhase
import com.flight80.monitor.alerts.SustainedRuleEvaluation
import com.flight80.monitor.events.MonitoringEvent
import com.flight80.monitor.events.MonitoringEventType
import com.flight80.monitor.ui.camera.CameraUiState
import com.flight80.monitor.ui.camera.ConnectionStatus
import com.flight80.monitor.ui.camera.LiveCameraFeedBox
import com.flight80.monitor.ui.camera.TrackingOverlayCanvas
import com.flight80.monitor.ui.theme.Flight80Colors
import com.flight80.monitor.vision.ocr.MetricReadingState
import com.flight80.monitor.vision.ocr.OcrValidationStatus
import com.flight80.monitor.vision.tracking.BabyMovementState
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
    onOpenTrends: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onAcknowledgeFluidAlert: () -> Unit,
    onSilenceLocalAlarm: () -> Unit = {},
    onOpenConditionDetails: (ActiveConditionRecord) -> Unit = {},
    onCloseConditionDetails: () -> Unit = {},
    onAcknowledgeConditionLocally: (String) -> Unit = {},
    onDismissConditionBanner: (String) -> Unit = {},
) {
    val features = uiState.featureSettings
    val physiologicalActive = uiState.activeConditions.filter {
        it.classification == AlertClassification.PHYSIOLOGICAL &&
            it.lifecycleState != AlertLifecycleState.DISMISSED_BANNER
    }
    val visualActive = uiState.activeConditions.filter {
        it.classification == AlertClassification.VISUAL_OBSERVATION &&
            it.lifecycleState != AlertLifecycleState.DISMISSED_BANNER
    }
    val technicalActive = uiState.activeConditions.filter {
        it.classification == AlertClassification.TECHNICAL &&
            it.lifecycleState != AlertLifecycleState.DISMISSED_BANNER
    }

    uiState.selectedConditionDetails?.let { selected ->
        ConditionDetailsDialog(
            condition = selected,
            onDismissDialog = onCloseConditionDetails,
            onAckLocally = { onAcknowledgeConditionLocally(selected.conditionKey) },
            onDismissBanner = {
                onDismissConditionBanner(selected.conditionKey)
                onCloseConditionDetails()
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (uiState.localAlarmActive) {
            val isTech = uiState.localAlarmClassification == AlertClassification.TECHNICAL
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = if (isTech) Color(0xFF2B200B) else Flight80Colors.ErrorContainer,
                border = BorderStroke(1.5.dp, if (isTech) Flight80Colors.Connecting else Flight80Colors.Error),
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
                            text = if (isTech) {
                                "Technical Sound Active (${uiState.localAlarmPriority?.label ?: "Notice"})"
                            } else {
                                "Local Tablet Alarm Active (${uiState.localAlarmPriority?.label ?: "Alert"})"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = if (isTech) Color(0xFFFDE68A) else Color(0xFFFECACA),
                        )
                        Text(
                            text = "Silencing stops tablet audio only; unresolved alerts remain visible until vitals/tracking recover. Remote phone acknowledgements never silence this tablet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isTech) Color(0xFFFCD34D) else Color(0xFFFCA5A5),
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Button(
                        onClick = onSilenceLocalAlarm,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isTech) Flight80Colors.Connecting else Flight80Colors.Error,
                            contentColor = if (isTech) Color.Black else Color.White,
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

        // Calibration or Connection prompt
        if (!uiState.savedCalibration.isCalibrated) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF1E293B),
                border = BorderStroke(1.dp, Flight80Colors.Primary.copy(alpha = 0.5f)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Camera Calibration Required", style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
                        Text(
                            "Set the Baby region and Flight-80 display region before OCR and visual monitoring begin.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Flight80Colors.TextMuted,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Button(
                        onClick = onOpenCalibration,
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
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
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

        // 2. Active Physiological Alerts (strictly separated from technical/missing-data events)
        physiologicalActive.forEach { condition ->
            ActiveConditionCard(
                condition = condition,
                isTechnical = false,
                onDetails = { onOpenConditionDetails(condition) },
                onAckLocally = { onAcknowledgeConditionLocally(condition.conditionKey) },
                onDismissBanner = { onDismissConditionBanner(condition.conditionKey) },
            )
        }

        // 3. Visual Observation Notices (Fluid Check + Optional Baby Movement)
        if (uiState.activeFluidAlertMessage != null && visualActive.none { it.title == uiState.activeFluidAlertMessage }) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = Flight80Colors.ErrorContainer,
                border = BorderStroke(1.5.dp, Flight80Colors.Error),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = Flight80Colors.Error, modifier = Modifier.size(22.dp))
                        Text(uiState.activeFluidAlertMessage, style = MaterialTheme.typography.titleMedium, color = Color(0xFFFECACA), modifier = Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        OutlinedButton(onClick = onAcknowledgeFluidAlert) {
                            Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Acknowledge")
                        }
                    }
                }
            }
        }
        visualActive.forEach { condition ->
            ActiveConditionCard(
                condition = condition,
                isTechnical = false,
                onDetails = { onOpenConditionDetails(condition) },
                onAckLocally = { onAcknowledgeConditionLocally(condition.conditionKey) },
                onDismissBanner = { onDismissConditionBanner(condition.conditionKey) },
            )
        }

        // 4. Technical & Tracking Notices (never shown as false low vitals / red Critical alarm)
        technicalActive.forEach { condition ->
            ActiveConditionCard(
                condition = condition,
                isTechnical = true,
                onDetails = { onOpenConditionDetails(condition) },
                onAckLocally = { onAcknowledgeConditionLocally(condition.conditionKey) },
                onDismissBanner = { onDismissConditionBanner(condition.conditionKey) },
            )
        }

        uiState.tracking.recalibrationWarningMessage?.let { warningText ->
            val isCalibrationError = uiState.tracking.calibrationErrorMessage != null ||
                uiState.ocr.calibrationError != null
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF2B200B),
                border = BorderStroke(1.dp, Flight80Colors.Connecting.copy(alpha = 0.7f)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.CenterFocusStrong, contentDescription = null, tint = Flight80Colors.Connecting, modifier = Modifier.size(20.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (isCalibrationError) "Technical Notice • Calibration Error" else "Technical Notice • Recalibrate Recommended",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = Color(0xFFFDE68A),
                            )
                            Text(
                                text = uiState.ocr.calibrationError ?: warningText,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFFCD34D),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onOpenCalibration,
                        border = BorderStroke(1.dp, Flight80Colors.Connecting),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Flight80Colors.Connecting),
                    ) {
                        Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Recalibrate")
                    }
                }
            }
        }

        // 5. Flight-80 OCR Readings (SpO2 & Pulse independently controlled)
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
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.MonitorHeart, contentDescription = null, tint = Flight80Colors.Primary, modifier = Modifier.size(18.dp))
                        Text("Flight-80 Vitals (OCR)", style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = onOpenTrends) {
                            Icon(Icons.Outlined.ShowChart, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Trends")
                        }
                        OutlinedButton(onClick = onOpenSettings) {
                            Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
                        }
                    }
                }

                Text(
                    text = uiState.ocr.overallStatusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MetricReadingTile(
                        metric = uiState.ocr.spo2,
                        measurementEnabled = features.spo2MeasurementEnabled,
                        alertsEnabled = features.spo2AlertsEnabled,
                        thresholdLabel = uiState.immediateThresholds.spo2WarningBelow?.let { "< $it%" }
                            ?: uiState.immediateThresholds.spo2HighPriorityBelow?.let { "< $it%" }
                            ?: "No imm. limit",
                        sustainedEval = uiState.sustainedSpo2Evaluation,
                        accentColor = Flight80Colors.Connected,
                        modifier = Modifier.weight(1f),
                    )
                    MetricReadingTile(
                        metric = uiState.ocr.pulse,
                        measurementEnabled = features.pulseMeasurementEnabled,
                        alertsEnabled = features.pulseAlertsEnabled,
                        thresholdLabel = buildString {
                            uiState.immediateThresholds.pulseLowBelow?.let { append("<$it ") }
                            uiState.immediateThresholds.pulseHighAbove?.let { append(">$it") }
                        }.trim().ifBlank { "No imm. limit" },
                        sustainedEval = uiState.sustainedPulseEvaluation,
                        accentColor = Flight80Colors.Primary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 6. Baby Visual Tracking & Multi-Frame Movement Analysis Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
            border = BorderStroke(1.dp, Flight80Colors.Border),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Baby Visual Movement (Experimental)", style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
                    Text(
                        text = if (features.babyVisualMovementEnabled) {
                            "${(uiState.babyMovement.confidence * 100).toInt()}% conf"
                        } else {
                            "Disabled"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = Flight80Colors.TextMuted,
                    )
                }

                val movementColor = when {
                    !features.babyVisualMovementEnabled -> Flight80Colors.TextMuted
                    uiState.babyMovement.state == BabyMovementState.FACE_OUTSIDE_REGION ||
                        uiState.babyMovement.state == BabyMovementState.CAMERA_OBSTRUCTION_OR_LOW_VISIBILITY ||
                        uiState.babyMovement.state == BabyMovementState.TRACKING_LOST -> Flight80Colors.Connecting
                    uiState.babyMovement.state.isNotableMotion -> Flight80Colors.Primary
                    else -> Flight80Colors.Connected
                }

                StatusLineRow(
                    title = "Visual Movement State",
                    value = if (features.babyVisualMovementEnabled) uiState.babyMovement.state.label else "Disabled",
                    detail = uiState.babyMovement.detail,
                    dotColor = movementColor,
                )

                HorizontalDivider(color = Flight80Colors.Border)

                StatusLineRow(
                    title = "Baby Region Lock",
                    value = uiState.tracking.baby.status.label,
                    detail = uiState.tracking.baby.detail,
                    dotColor = trackingStatusColor(uiState.tracking.baby.status),
                )

                Text(
                    text = "Experimental visual assistance only — filters brightness shifts and camera shake; does not detect breathing, apnea, choking, or oxygen deprivation.",
                    style = MaterialTheme.typography.labelMedium,
                    color = Flight80Colors.TextMuted,
                )
            }
        }

        // 7. System, Sensor Switches & Tracking Grid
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
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("System & Active Sensor Status", style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
                    TextButton(onClick = onOpenSettings) {
                        Text("Configure")
                    }
                }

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
                    title = "Oximeter Display Tracking",
                    value = if (features.spo2MeasurementEnabled || features.pulseMeasurementEnabled) {
                        uiState.tracking.oximeter.status.label
                    } else {
                        "Disabled"
                    },
                    detail = uiState.tracking.oximeter.detail,
                    dotColor = if (features.spo2MeasurementEnabled || features.pulseMeasurementEnabled) {
                        trackingStatusColor(uiState.tracking.oximeter.status)
                    } else {
                        Flight80Colors.TextMuted
                    },
                )

                HorizontalDivider(color = Flight80Colors.Border)

                StatusLineRow(
                    title = "Visual Fluid Check (Experimental)",
                    value = when {
                        !features.experimentalFluidDetectionEnabled -> "Disabled"
                        uiState.activeFluidAlertMessage != null -> "Check baby"
                        uiState.status != ConnectionStatus.CONNECTED -> "Paused"
                        !uiState.savedCalibration.isCalibrated -> "Calibration required"
                        uiState.fluidMonitoringBaselineReady -> "Active (no change flagged)"
                        else -> "Initializing baseline"
                    },
                    detail = "Visual assistance only — absence of notification does not confirm absence of fluid or vomiting.",
                    dotColor = when {
                        !features.experimentalFluidDetectionEnabled -> Flight80Colors.TextMuted
                        uiState.activeFluidAlertMessage != null -> Flight80Colors.Error
                        uiState.fluidMonitoringBaselineReady && uiState.status == ConnectionStatus.CONNECTED -> Flight80Colors.Primary
                        else -> Flight80Colors.TextMuted
                    },
                )

                HorizontalDivider(color = Flight80Colors.Border)

                StatusLineRow(
                    title = "Alert Summary",
                    value = "${physiologicalActive.size} Phys • ${technicalActive.size} Tech",
                    detail = "Technical notices are isolated from vital-sign alarms. History & calibration stay intact if a module is disabled.",
                    dotColor = when {
                        physiologicalActive.isNotEmpty() -> Flight80Colors.Error
                        technicalActive.isNotEmpty() -> Flight80Colors.Connecting
                        else -> Flight80Colors.Connected
                    },
                )
            }
        }

        // 8. Event History
        EventHistoryCard(events = uiState.eventHistory)

        // 9. Mandatory Safety Notice
        SafetyDisclaimerCard()

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun ActiveConditionCard(
    condition: ActiveConditionRecord,
    isTechnical: Boolean,
    onDetails: () -> Unit,
    onAckLocally: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val borderColor = if (isTechnical) Flight80Colors.Connecting else {
        when (condition.priority) {
            AlertPriority.CRITICAL -> Flight80Colors.Error
            AlertPriority.HIGH -> Flight80Colors.Error
            AlertPriority.WARNING -> Flight80Colors.Connecting
            AlertPriority.LOW -> Flight80Colors.Primary
        }
    }
    val bgColor = if (isTechnical) Color(0xFF2B200B) else Flight80Colors.ErrorContainer
    val titleColor = if (isTechnical) Color(0xFFFDE68A) else Color(0xFFFECACA)
    val bodyColor = if (isTechnical) Color(0xFFFCD34D) else Color(0xFFFCA5A5)

    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onDetails),
        shape = RoundedCornerShape(12.dp),
        color = bgColor,
        border = BorderStroke(1.5.dp, borderColor),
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
                    text = "${condition.classification.label.uppercase()} • ${condition.priority.label}",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = borderColor,
                )
                Text(
                    text = "${condition.lifecycleState.label} • ${condition.durationSec}s",
                    style = MaterialTheme.typography.labelMedium,
                    color = bodyColor,
                )
            }
            Text(text = condition.title, style = MaterialTheme.typography.titleMedium, color = titleColor)
            Text(text = condition.description, style = MaterialTheme.typography.bodySmall, color = bodyColor)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = onDetails, modifier = Modifier.weight(1f)) {
                    Text("Details")
                }
                if (condition.lifecycleState == AlertLifecycleState.ACTIVE) {
                    OutlinedButton(onClick = onAckLocally, modifier = Modifier.weight(1f)) {
                        Text("Local Ack")
                    }
                }
                TextButton(onClick = onDismissBanner) {
                    Text("Hide", color = bodyColor)
                }
            }
        }
    }
}

@Composable
private fun ConditionDetailsDialog(
    condition: ActiveConditionRecord,
    onDismissDialog: () -> Unit,
    onAckLocally: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val timeFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    AlertDialog(
        onDismissRequest = onDismissDialog,
        containerColor = Flight80Colors.Surface,
        title = {
            Text(text = condition.title, color = Flight80Colors.TextPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Classification: ${condition.classification.label}", style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextMuted)
                Text("Priority: ${condition.priority.label}", style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextMuted)
                condition.metricName?.let {
                    Text("Metric: $it", style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextPrimary)
                }
                condition.observedValueText?.let {
                    Text("Latest Validated Value: $it", style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextPrimary)
                }
                condition.thresholdText?.let {
                    Text("Configured Threshold: $it", style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextPrimary)
                }
                Text("Started: ${timeFmt.format(Date(condition.firstStartedAtMs))}", style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextMuted)
                Text("Active Duration: ${condition.durationSec}s", style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextMuted)
                Text("State: ${condition.lifecycleState.label}", style = MaterialTheme.typography.bodySmall, color = Flight80Colors.Primary)
                HorizontalDivider(color = Flight80Colors.Border)
                Text(condition.description, style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextPrimary)
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (condition.lifecycleState == AlertLifecycleState.ACTIVE) {
                    TextButton(onClick = onAckLocally) { Text("Ack Locally") }
                }
                TextButton(onClick = onDismissBanner) { Text("Hide Banner") }
                Button(onClick = onDismissDialog) { Text("Close") }
            }
        },
    )
}

@Composable
private fun MetricReadingTile(
    metric: MetricReadingState,
    measurementEnabled: Boolean,
    alertsEnabled: Boolean,
    thresholdLabel: String,
    sustainedEval: SustainedRuleEvaluation?,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val statusColor = when {
        !measurementEnabled -> Flight80Colors.TextMuted
        metric.validationStatus == OcrValidationStatus.VALIDATED -> Flight80Colors.Connected
        metric.validationStatus == OcrValidationStatus.CONFIRMING -> Flight80Colors.Connecting
        metric.validationStatus == OcrValidationStatus.INVALID_REJECTED ||
            metric.validationStatus == OcrValidationStatus.PAUSED_TRACKING_LOST -> Flight80Colors.Connecting
        else -> Flight80Colors.TextMuted
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Flight80Colors.SurfaceElevated,
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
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
                    text = if (!measurementEnabled) "Off" else metric.displayValue,
                    fontSize = 32.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = if (measurementEnabled && metric.validatedValue != null) accentColor else Flight80Colors.TextMuted,
                )
                Text(
                    text = if (measurementEnabled) metric.unit else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                    modifier = Modifier.padding(bottom = 5.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(statusColor))
                Text(
                    text = when {
                        !measurementEnabled -> "Disabled"
                        metric.validationStatus == OcrValidationStatus.CONFIRMING ->
                            "Confirming (${metric.consecutiveMatches}/${metric.requiredMatches})"
                        metric.validationStatus == OcrValidationStatus.INVALID_REJECTED ->
                            "Rejected (${metric.lastRejectedToken ?: "invalid"})"
                        metric.validationStatus == OcrValidationStatus.PAUSED_TRACKING_LOST ->
                            "Reading unavailable"
                        else -> metric.validationStatus.label
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = statusColor,
                )
            }
            Text(
                text = if (!measurementEnabled || !alertsEnabled) {
                    "Alerts paused"
                } else if (sustainedEval?.phase == SustainedPhase.TIMING) {
                    "Sustained timer: ${sustainedEval.elapsedViolationSec}s"
                } else {
                    "Limit: $thresholdLabel"
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (sustainedEval?.phase == SustainedPhase.TIMING) Flight80Colors.Connecting else Flight80Colors.TextMuted,
            )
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
            Text(text = title, style = MaterialTheme.typography.bodyMedium, color = Flight80Colors.TextPrimary)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Flight80Colors.TextPrimary,
                )
            }
        }
        Text(text = detail, style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextMuted)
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
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.History, contentDescription = null, tint = Flight80Colors.Primary, modifier = Modifier.size(18.dp))
                Text("Event History", style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
            }

            if (events.isEmpty()) {
                Text("No events recorded in this session yet.", style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextMuted)
            } else {
                events.take(15).forEachIndexed { index, event ->
                    if (index > 0) HorizontalDivider(color = Flight80Colors.Border.copy(alpha = 0.7f))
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
                        Text(event.message, style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextPrimary)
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
                modifier = Modifier.padding(top = 2.dp).size(18.dp),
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
