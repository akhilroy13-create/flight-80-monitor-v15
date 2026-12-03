package com.flight80.monitor.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.flight80.monitor.alerts.AlertNotificationGroup
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.alerts.AlertSoundPreset
import com.flight80.monitor.alerts.AlertThresholds
import com.flight80.monitor.alerts.DataGapPolicy
import com.flight80.monitor.alerts.MonitoringFeatureSettings
import com.flight80.monitor.alerts.MovementSensitivity
import com.flight80.monitor.alerts.NotificationSoundConfig
import com.flight80.monitor.alerts.RecoveryPolicy
import com.flight80.monitor.alerts.SustainedPhase
import com.flight80.monitor.alerts.SustainedRuleConfig
import com.flight80.monitor.alerts.SustainedRuleEvaluation
import com.flight80.monitor.alerts.SustainedRuleSet
import com.flight80.monitor.alerts.ThresholdComparison
import com.flight80.monitor.ui.camera.CameraUiState
import com.flight80.monitor.ui.theme.Flight80Colors

@Composable
fun MonitoringSettingsScreen(
    uiState: CameraUiState,
    onUpdateFeatureSettings: ((MonitoringFeatureSettings) -> MonitoringFeatureSettings) -> Unit,
    onSaveImmediateThresholds: (AlertThresholds) -> Unit,
    onSaveSustainedRules: (SustainedRuleSet) -> Unit,
    onUpdateSoundConfig: (AlertNotificationGroup, NotificationSoundConfig) -> Unit,
    onPreviewSound: (AlertSoundPreset, Boolean) -> Unit,
    onOpenChannelSettings: (AlertNotificationGroup) -> Unit,
) {
    val features = uiState.featureSettings
    val savedImm = uiState.immediateThresholds
    val savedSust = uiState.sustainedRules

    var spo2Warn by remember { mutableStateOf(savedImm.spo2WarningBelow?.toString().orEmpty()) }
    var spo2High by remember { mutableStateOf(savedImm.spo2HighPriorityBelow?.toString().orEmpty()) }
    var spo2Crit by remember { mutableStateOf(savedImm.spo2VeryHighPriorityBelow?.toString().orEmpty()) }
    var pulseLow by remember { mutableStateOf(savedImm.pulseLowBelow?.toString().orEmpty()) }
    var pulseHigh by remember { mutableStateOf(savedImm.pulseHighAbove?.toString().orEmpty()) }
    var repeatSec by remember { mutableStateOf(savedImm.repeatAlertIntervalSec.toString()) }

    LaunchedEffect(savedImm) {
        spo2Warn = savedImm.spo2WarningBelow?.toString().orEmpty()
        spo2High = savedImm.spo2HighPriorityBelow?.toString().orEmpty()
        spo2Crit = savedImm.spo2VeryHighPriorityBelow?.toString().orEmpty()
        pulseLow = savedImm.pulseLowBelow?.toString().orEmpty()
        pulseHigh = savedImm.pulseHighAbove?.toString().orEmpty()
        repeatSec = savedImm.repeatAlertIntervalSec.toString()
    }

    var spo2RuleDraft by remember { mutableStateOf(savedSust.spo2Rule) }
    var pulseRuleDraft by remember { mutableStateOf(savedSust.pulseRule) }

    LaunchedEffect(savedSust) {
        spo2RuleDraft = savedSust.spo2Rule
        pulseRuleDraft = savedSust.pulseRule
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        uiState.settingsSavedBanner?.let { msg ->
            FeedbackBanner(text = msg, isError = false)
        }
        uiState.settingsErrorBanner?.let { msg ->
            FeedbackBanner(text = msg, isError = true)
        }

        // 1. Independent Monitoring Controls
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
            border = BorderStroke(1.dp, Flight80Colors.Border),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Sensors, contentDescription = null, tint = Flight80Colors.Primary)
                    Text(
                        text = "Independent Sensor & Feature Controls",
                        style = MaterialTheme.typography.titleMedium,
                        color = Flight80Colors.TextPrimary,
                    )
                }
                Text(
                    text = "Each sensor runs independently. Turning a module off stops detection or alerts cleanly without erasing saved history or calibration.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )

                HorizontalDivider(color = Flight80Colors.Border)

                ToggleSettingRow(
                    title = "SpO2 OCR Measurement",
                    subtitle = "Reads Flight-80 SpO2 percentage from the calibrated region.",
                    checked = features.spo2MeasurementEnabled,
                    onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(spo2MeasurementEnabled = v) } },
                )
                ToggleSettingRow(
                    title = "SpO2 Alerts",
                    subtitle = "Evaluates immediate and sustained SpO2 thresholds when measurement is active.",
                    checked = features.spo2AlertsEnabled,
                    enabled = features.spo2MeasurementEnabled,
                    onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(spo2AlertsEnabled = v) } },
                )

                HorizontalDivider(color = Flight80Colors.Border)

                ToggleSettingRow(
                    title = "Pulse Rate OCR Measurement",
                    subtitle = "Reads Flight-80 pulse rate (bpm) independently from SpO2.",
                    checked = features.pulseMeasurementEnabled,
                    onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(pulseMeasurementEnabled = v) } },
                )
                ToggleSettingRow(
                    title = "Pulse Rate Alerts",
                    subtitle = "Evaluates immediate and sustained Pulse thresholds independently.",
                    checked = features.pulseAlertsEnabled,
                    enabled = features.pulseMeasurementEnabled,
                    onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(pulseAlertsEnabled = v) } },
                )

                HorizontalDivider(color = Flight80Colors.Border)

                ToggleSettingRow(
                    title = "Baby Visual Movement Monitoring (Experimental)",
                    subtitle = "Tracks subtle/notable visual motion within the baby region; filters lighting and camera shake.",
                    checked = features.babyVisualMovementEnabled,
                    onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(babyVisualMovementEnabled = v) } },
                )
                if (features.babyVisualMovementEnabled) {
                    Text(
                        text = "Movement Sensitivity",
                        style = MaterialTheme.typography.labelMedium,
                        color = Flight80Colors.TextMuted,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MovementSensitivity.entries.forEach { sens ->
                            val selected = features.movementSensitivity == sens
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        onUpdateFeatureSettings { it.copy(movementSensitivity = sens) }
                                    },
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) Flight80Colors.Primary.copy(alpha = 0.16f) else Flight80Colors.SurfaceElevated,
                                border = BorderStroke(1.dp, if (selected) Flight80Colors.Primary else Flight80Colors.Border),
                            ) {
                                Text(
                                    text = sens.name.lowercase().replaceFirstChar { it.uppercase() },
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (selected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                    ToggleSettingRow(
                        title = "Baby Movement Notifications",
                        subtitle = "Optional notification when notable visual movement persists.",
                        checked = features.babyMovementNotificationsEnabled,
                        onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(babyMovementNotificationsEnabled = v) } },
                    )
                }

                HorizontalDivider(color = Flight80Colors.Border)

                ToggleSettingRow(
                    title = "Experimental Visual Fluid Check",
                    subtitle = "Monitors localized persistent bedding/mouth-zone visual changes.",
                    checked = features.experimentalFluidDetectionEnabled,
                    onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(experimentalFluidDetectionEnabled = v) } },
                )

                HorizontalDivider(color = Flight80Colors.Border)

                ToggleSettingRow(
                    title = "Technical Notifications",
                    subtitle = "Alerts for camera disconnect, tracking loss, or unreadable display (separate from physiological vitals).",
                    checked = features.technicalNotificationsEnabled,
                    onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(technicalNotificationsEnabled = v) } },
                )
                if (features.technicalNotificationsEnabled) {
                    ToggleSettingRow(
                        title = "Audible Sound for Technical Notices",
                        subtitle = "When off, technical problems appear as silent/visual banners only.",
                        checked = features.technicalNotificationsAudible,
                        onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(technicalNotificationsAudible = v) } },
                    )
                }
            }
        }

        // 2. Clinician-Instructed Immediate Thresholds
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
            border = BorderStroke(1.dp, Flight80Colors.Border),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Tune, contentDescription = null, tint = Flight80Colors.Primary)
                    Text(
                        text = "Immediate Clinician Thresholds",
                        style = MaterialTheme.typography.titleMedium,
                        color = Flight80Colors.TextPrimary,
                    )
                }
                Text(
                    text = "Leave blank to keep immediate numeric alarms disabled. Thresholds are never guessed by the app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField(
                        label = "SpO2 Warn <",
                        value = spo2Warn,
                        onValueChange = { spo2Warn = it.filterDigits() },
                        modifier = Modifier.weight(1f),
                    )
                    NumberField(
                        label = "SpO2 High <",
                        value = spo2High,
                        onValueChange = { spo2High = it.filterDigits() },
                        modifier = Modifier.weight(1f),
                    )
                    NumberField(
                        label = "SpO2 Crit <",
                        value = spo2Crit,
                        onValueChange = { spo2Crit = it.filterDigits() },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField(
                        label = "Pulse Low <",
                        value = pulseLow,
                        onValueChange = { pulseLow = it.filterDigits() },
                        modifier = Modifier.weight(1f),
                    )
                    NumberField(
                        label = "Pulse High >",
                        value = pulseHigh,
                        onValueChange = { pulseHigh = it.filterDigits() },
                        modifier = Modifier.weight(1f),
                    )
                    NumberField(
                        label = "Repeat (s)",
                        value = repeatSec,
                        onValueChange = { repeatSec = it.filterDigits() },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            spo2Warn = ""
                            spo2High = ""
                            spo2Crit = ""
                            pulseLow = ""
                            pulseHigh = ""
                            onSaveImmediateThresholds(savedImm.copy(
                                spo2WarningBelow = null,
                                spo2HighPriorityBelow = null,
                                spo2VeryHighPriorityBelow = null,
                                pulseLowBelow = null,
                                pulseHighAbove = null,
                            ))
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Clear Limits")
                    }
                    Button(
                        onClick = {
                            onSaveImmediateThresholds(
                                savedImm.copy(
                                    spo2WarningBelow = spo2Warn.toIntOrNull(),
                                    spo2HighPriorityBelow = spo2High.toIntOrNull(),
                                    spo2VeryHighPriorityBelow = spo2Crit.toIntOrNull(),
                                    pulseLowBelow = pulseLow.toIntOrNull(),
                                    pulseHighAbove = pulseHigh.toIntOrNull(),
                                    repeatAlertIntervalSec = repeatSec.toIntOrNull()
                                        ?: AlertThresholds.DEFAULT_REPEAT_INTERVAL_SEC,
                                ),
                            )
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Flight80Colors.Primary,
                            contentColor = Flight80Colors.OnPrimary,
                        ),
                        modifier = Modifier.weight(1.4f),
                    ) {
                        Text("Save Immediate Thresholds")
                    }
                }
            }
        }

        // 3. Duration-Based Sustained Alert Rules
        SustainedRuleEditorCard(
            title = "Sustained SpO2 Rule",
            rule = spo2RuleDraft,
            liveEval = uiState.sustainedSpo2Evaluation,
            onChange = { spo2RuleDraft = it },
        )
        SustainedRuleEditorCard(
            title = "Sustained Pulse Rule",
            rule = pulseRuleDraft,
            liveEval = uiState.sustainedPulseEvaluation,
            onChange = { pulseRuleDraft = it },
        )
        Button(
            onClick = {
                onSaveSustainedRules(
                    SustainedRuleSet(
                        spo2Rule = spo2RuleDraft,
                        pulseRule = pulseRuleDraft,
                    ),
                )
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = Flight80Colors.Primary,
                contentColor = Flight80Colors.OnPrimary,
            ),
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            Icon(Icons.Outlined.Timer, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Save Sustained Duration Rules")
        }

        // 4. Notification Sounds, Vibration & Android Channels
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
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.NotificationsActive, contentDescription = null, tint = Flight80Colors.Primary)
                    Text(
                        text = "Alert Sounds & Notification Channels",
                        style = MaterialTheme.typography.titleMedium,
                        color = Flight80Colors.TextPrimary,
                    )
                }
                Text(
                    text = "Assign distinct sounds per alert group. On Android 8+, changing a sound preset creates an updated versioned channel ID automatically so system notification sounds update reliably.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )

                AlertNotificationGroup.entries.forEachIndexed { idx, group ->
                    if (idx > 0) HorizontalDivider(color = Flight80Colors.Border)
                    val cfg = uiState.soundPreferences.forGroup(group)
                    SoundGroupEditorRow(
                        group = group,
                        config = cfg,
                        onUpdate = { onUpdateSoundConfig(group, it) },
                        onPreview = { onPreviewSound(cfg.soundPreset, cfg.vibrationEnabled) },
                        onOpenChannel = { onOpenChannelSettings(group) },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun SustainedRuleEditorCard(
    title: String,
    rule: SustainedRuleConfig,
    liveEval: SustainedRuleEvaluation?,
    onChange: (SustainedRuleConfig) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = title, style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
                    Text(
                        text = "Live state: " + when (liveEval?.phase) {
                            SustainedPhase.TIMING -> "Timing (${liveEval.elapsedViolationSec}/${rule.requiredDurationSec}s)"
                            SustainedPhase.ACTIVE_ALERT -> "Triggered (Active)"
                            else -> if (rule.enabled) "Watching" else "Disabled"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (liveEval?.phase == SustainedPhase.ACTIVE_ALERT) Flight80Colors.Error else Flight80Colors.TextMuted,
                    )
                }
                Switch(
                    checked = rule.enabled,
                    onCheckedChange = { onChange(rule.copy(enabled = it)) },
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThresholdComparison.entries.forEach { cmp ->
                    val selected = rule.comparison == cmp
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onChange(rule.copy(comparison = cmp)) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) Flight80Colors.Primary.copy(alpha = 0.16f) else Flight80Colors.SurfaceElevated,
                        border = BorderStroke(1.dp, if (selected) Flight80Colors.Primary else Flight80Colors.Border),
                    ) {
                        Text(
                            text = "${cmp.label} (${cmp.symbol})",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (selected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField(
                    label = "Threshold (${rule.metric.unit})",
                    value = rule.thresholdValue?.toString().orEmpty(),
                    onValueChange = { v ->
                        val cleaned = v.filterDigits()
                        onChange(rule.copy(thresholdValue = cleaned.toIntOrNull()))
                    },
                    modifier = Modifier.weight(1f),
                )
                NumberField(
                    label = "Duration (sec)",
                    value = rule.requiredDurationSec.toString(),
                    onValueChange = { v ->
                        val parsed = v.filterDigits().toIntOrNull() ?: 15
                        onChange(rule.copy(requiredDurationSec = parsed))
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            Text(text = "Priority", style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(AlertPriority.WARNING, AlertPriority.HIGH, AlertPriority.CRITICAL).forEach { prio ->
                    val selected = rule.priority == prio
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onChange(rule.copy(priority = prio)) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) Flight80Colors.Primary.copy(alpha = 0.16f) else Flight80Colors.SurfaceElevated,
                        border = BorderStroke(1.dp, if (selected) Flight80Colors.Primary else Flight80Colors.Border),
                    ) {
                        Text(
                            text = prio.label,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (selected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            Text(text = "Missing / Stale OCR Gap Handling", style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DataGapPolicy.entries.forEach { policy ->
                    val selected = rule.dataGapPolicy == policy
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onChange(rule.copy(dataGapPolicy = policy)) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) Flight80Colors.Primary.copy(alpha = 0.16f) else Flight80Colors.SurfaceElevated,
                        border = BorderStroke(1.dp, if (selected) Flight80Colors.Primary else Flight80Colors.Border),
                    ) {
                        Text(
                            text = if (policy == DataGapPolicy.RESET_TIMER) "Reset Timer" else "Suspend Brief Gap",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (selected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            if (rule.dataGapPolicy == DataGapPolicy.SUSPEND_TIMER) {
                NumberField(
                    label = "Max Gap Before Reset (sec)",
                    value = rule.maxGapSuspendSec.toString(),
                    onValueChange = { v ->
                        onChange(rule.copy(maxGapSuspendSec = v.filterDigits().toIntOrNull() ?: 10))
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Text(text = "Recovery Rule", style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RecoveryPolicy.entries.forEach { rec ->
                    val selected = rule.recoveryPolicy == rec
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onChange(rule.copy(recoveryPolicy = rec)) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) Flight80Colors.Primary.copy(alpha = 0.16f) else Flight80Colors.SurfaceElevated,
                        border = BorderStroke(1.dp, if (selected) Flight80Colors.Primary else Flight80Colors.Border),
                    ) {
                        Text(
                            text = when (rec) {
                                RecoveryPolicy.IMMEDIATE_CLEAR -> "1st Normal Frame"
                                RecoveryPolicy.CONSECUTIVE_NORMAL -> "${rule.recoveryRequiredNormalCount}x Normal Frames"
                                RecoveryPolicy.RECOVERY_DELAY -> "${rule.recoveryDelaySec}s Normal Delay"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (selected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SoundGroupEditorRow(
    group: AlertNotificationGroup,
    config: NotificationSoundConfig,
    onUpdate: (NotificationSoundConfig) -> Unit,
    onPreview: () -> Unit,
    onOpenChannel: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = group.label,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Flight80Colors.TextPrimary,
        )
        Text(
            text = group.description,
            style = MaterialTheme.typography.bodySmall,
            color = Flight80Colors.TextMuted,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AlertSoundPreset.entries.forEach { preset ->
                val selected = config.soundPreset == preset
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onUpdate(config.copy(soundPreset = preset)) },
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) Flight80Colors.Primary.copy(alpha = 0.16f) else Flight80Colors.SurfaceElevated,
                    border = BorderStroke(1.dp, if (selected) Flight80Colors.Primary else Flight80Colors.Border),
                ) {
                    Text(
                        text = preset.label,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = if (selected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Vibrate", style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextPrimary)
                Switch(
                    checked = config.vibrationEnabled,
                    onCheckedChange = { onUpdate(config.copy(vibrationEnabled = it)) },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = onPreview) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("Preview")
                }
                OutlinedButton(onClick = onOpenChannel) {
                    Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("Channel")
                }
            }
        }
    }
}

@Composable
private fun ToggleSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = if (enabled) Flight80Colors.TextPrimary else Flight80Colors.TextMuted,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Flight80Colors.TextMuted,
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Flight80Colors.Primary,
            unfocusedBorderColor = Flight80Colors.Border,
            focusedLabelColor = Flight80Colors.Primary,
            unfocusedLabelColor = Flight80Colors.TextMuted,
            focusedTextColor = Flight80Colors.TextPrimary,
            unfocusedTextColor = Flight80Colors.TextPrimary,
            cursorColor = Flight80Colors.Primary,
        ),
        modifier = modifier,
    )
}

@Composable
private fun FeedbackBanner(text: String, isError: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = if (isError) Flight80Colors.ErrorContainer else Color(0xFF064E3B).copy(alpha = 0.35f),
        border = BorderStroke(1.dp, if (isError) Flight80Colors.Error else Flight80Colors.Connected),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (isError) Icons.Outlined.WarningAmber else Icons.Outlined.CheckCircle,
                contentDescription = null,
                tint = if (isError) Flight80Colors.Error else Flight80Colors.Connected,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) Color(0xFFFECACA) else Color(0xFFA7F3D0),
            )
        }
    }
}

private fun String.filterDigits(): String = filter { it.isDigit() }.take(4)
