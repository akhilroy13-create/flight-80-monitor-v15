package com.flight80.monitor.ui.family

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.alerts.NotificationDeliveryState
import com.flight80.monitor.alerts.RecipientDeliveryStatus
import com.flight80.monitor.alerts.SharedAlertRecord
import com.flight80.monitor.auth.DeviceRole
import com.flight80.monitor.auth.MonitoringDeviceHealth
import com.flight80.monitor.auth.UserRole
import com.flight80.monitor.notifications.NotificationHelper
import com.flight80.monitor.ui.theme.Flight80Colors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun FamilyHubScreen(
    uiState: FamilyUiState,
    viewModel: FamilyViewModel,
) {
    val session = uiState.session
    if (session == null) {
        AuthScreen(
            uiState = uiState,
            onEmailChange = viewModel::onEmailChange,
            onPasswordChange = viewModel::onPasswordChange,
            onDisplayNameChange = viewModel::onDisplayNameChange,
            onToggleMode = viewModel::toggleAuthMode,
            onSubmit = viewModel::submitAuth,
        )
        return
    }

    val selectedAlert = uiState.selectedAlert
    if (selectedAlert != null) {
        val isParentMember = uiState.currentUserRole == UserRole.PARENT ||
            (uiState.members.isEmpty() && uiState.prefs.deviceRole == DeviceRole.PARENT_PHONE)
        AlertDetailScreen(
            alert = selectedAlert,
            canAcknowledge = isParentMember,
            busy = uiState.alertActionBusy,
            actionMessage = uiState.alertActionMessage,
            onBack = viewModel::closeAlertDetails,
            onAcknowledge = viewModel::acknowledgeSelectedAlert,
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Signed-in Header + Sub-tabs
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
                        Text(
                            text = uiState.familySummary?.familyName
                                ?: uiState.prefs.activeFamilyName.ifBlank { "Unpaired Account" },
                            style = MaterialTheme.typography.titleMedium,
                            color = Flight80Colors.TextPrimary,
                        )
                        Text(
                            text = "${session.displayName} (${session.email}) • ${uiState.prefs.deviceRole.label}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Flight80Colors.TextMuted,
                        )
                    }
                    OutlinedButton(onClick = viewModel::signOut) {
                        Text("Sign Out")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FamilySubTab.entries.forEach { tab ->
                        val selected = uiState.activeSubTab == tab
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { viewModel.selectSubTab(tab) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) {
                                Flight80Colors.Primary.copy(alpha = 0.16f)
                            } else {
                                Flight80Colors.SurfaceElevated
                            },
                            border = BorderStroke(
                                1.dp,
                                if (selected) Flight80Colors.Primary else Flight80Colors.Border,
                            ),
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (selected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }

        when (uiState.activeSubTab) {
            FamilySubTab.ALERTS -> FamilyAlertsContent(uiState = uiState, viewModel = viewModel)
            FamilySubTab.PAIRING -> FamilyPairingContent(uiState = uiState, viewModel = viewModel)
            FamilySubTab.SETTINGS -> FamilySettingsContent(uiState = uiState, viewModel = viewModel)
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun AuthScreen(
    uiState: FamilyUiState,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onToggleMode: () -> Unit,
    onSubmit: () -> Unit,
) {
    var passwordVisible by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (!uiState.isFirebaseConfigured) {
            StatusBanner(
                text = "Firebase google-services.json is not bundled yet. Add your genuine google-services.json under android/app/ to enable account sign-in, shared alerts, and FCM notifications. Local RTSP, OCR, and tablet alarms continue working offline.",
                isError = true,
            )
        }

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
                Text(
                    text = if (uiState.isCreateAccountMode) "Create Parent / Monitor Account" else "Sign In to Family Monitoring",
                    style = MaterialTheme.typography.titleMedium,
                    color = Flight80Colors.TextPrimary,
                )
                Text(
                    text = "Each parent and monitoring device uses its own Firebase Authentication account inside your private family group.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )

                uiState.authError?.let { err ->
                    StatusBanner(text = err, isError = true)
                }

                if (uiState.isCreateAccountMode) {
                    OutlinedTextField(
                        value = uiState.displayNameInput,
                        onValueChange = onDisplayNameChange,
                        singleLine = true,
                        label = { Text("Display Name (e.g. Mom / Dad / Nursery Tablet)") },
                        colors = darkFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                OutlinedTextField(
                    value = uiState.emailInput,
                    onValueChange = onEmailChange,
                    singleLine = true,
                    label = { Text("Email") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    colors = darkFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = uiState.passwordInput,
                    onValueChange = onPasswordChange,
                    singleLine = true,
                    label = { Text("Password") },
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = "Toggle password",
                                tint = Flight80Colors.TextMuted,
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    colors = darkFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = onSubmit,
                    enabled = !uiState.authBusy && uiState.isFirebaseConfigured,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Flight80Colors.Primary,
                        contentColor = Flight80Colors.OnPrimary,
                    ),
                ) {
                    if (uiState.authBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(if (uiState.isCreateAccountMode) "Create Account" else "Sign In")
                }

                TextButton(
                    onClick = onToggleMode,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text(
                        text = if (uiState.isCreateAccountMode) {
                            "Already have an account? Sign In"
                        } else {
                            "New parent or device? Create Account"
                        },
                        color = Flight80Colors.Primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun FamilyAlertsContent(
    uiState: FamilyUiState,
    viewModel: FamilyViewModel,
) {
    val timeFmt = remember { SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()) }

    if (uiState.prefs.activeFamilyId.isBlank()) {
        StatusBanner(
            text = "You are signed in, but not paired with a family yet. Open the Pairing tab to create a family or redeem an invite code.",
            isError = false,
        )
    }

    // Guided Live Family Status Board (Parent 1, Parent 2, Primary Monitoring Tablet, Heartbeat, Camera, OCR)
    LiveFamilyStatusBoard(
        uiState = uiState,
        onOpenPairing = { viewModel.selectSubTab(FamilySubTab.PAIRING) },
        onOpenFamilySettings = { viewModel.selectSubTab(FamilySubTab.SETTINGS) },
        onTriggerSync = viewModel::triggerSyncNow,
    )

    if (uiState.authBlockedCount > 0) {
        StatusBanner(
            text = "${uiState.authBlockedCount} queued alert(s) paused due to expired authentication or family permission error. Re-sign in or verify tablet pairing, then tap Sync.",
            isError = true,
        )
    }

    uiState.alertActionMessage?.let { msg ->
        StatusBanner(text = msg, isError = false)
    }

    // Shared Alert History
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
            Text(
                text = "Shared Family Alert History (${uiState.sharedAlerts.size})",
                style = MaterialTheme.typography.titleMedium,
                color = Flight80Colors.TextPrimary,
            )

            if (uiState.sharedAlerts.isEmpty()) {
                Text(
                    text = "No shared monitoring alerts recorded yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )
            } else {
                uiState.sharedAlerts.take(40).forEachIndexed { idx, alert ->
                    if (idx > 0) HorizontalDivider(color = Flight80Colors.Border.copy(alpha = 0.7f))
                    AlertRowItem(
                        alert = alert,
                        timestampLabel = timeFmt.format(Date(alert.createdAtEpochMs)),
                        onClick = { viewModel.openAlertDetails(alert.eventId) },
                    )
                }
            }
        }
    }

    StatusBanner(
        text = "Safety reminder: Parent acknowledgement in Firebase never silences the local monitoring tablet alarm or the Flight-80 oximeter alarm, and does not replace checking the baby in person.",
        isError = false,
    )
}

@Composable
private fun AlertRowItem(
    alert: SharedAlertRecord,
    timestampLabel: String,
    onClick: () -> Unit,
) {
    val prioColor = priorityColor(alert.priority)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${alert.classification.label} • ${alert.priority.label.uppercase()} • ${alert.title}",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = prioColor,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = timestampLabel,
                style = MaterialTheme.typography.labelMedium,
                color = Flight80Colors.TextMuted,
            )
        }
        val metricLine = listOfNotNull(
            alert.metricName?.let { "Metric: $it" },
            alert.observedValueText?.let { "Observed: $it" },
            alert.thresholdText?.let { "Limit: $it" },
            if (alert.durationSeconds > 0) "Duration: ${alert.durationSeconds}s" else null,
        ).joinToString(" • ")
        if (metricLine.isNotEmpty()) {
            Text(
                text = metricLine,
                style = MaterialTheme.typography.labelMedium,
                color = Flight80Colors.TextMuted,
            )
        }
        Text(
            text = alert.description,
            style = MaterialTheme.typography.bodySmall,
            color = Flight80Colors.TextPrimary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (alert.acknowledged) {
                    "Ack by ${alert.acknowledgedByName ?: "Parent"}"
                } else {
                    "Unacknowledged • Tap for details"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (alert.acknowledged) Flight80Colors.Connected else Flight80Colors.Connecting,
            )
            val deliveryColor = when (alert.notificationDeliveryState) {
                NotificationDeliveryState.PARTIAL -> Flight80Colors.Connecting
                NotificationDeliveryState.FAILED -> Flight80Colors.Error
                else -> Flight80Colors.TextMuted
            }
            Text(
                text = "${alert.syncStatus.label} • ${alert.notificationDeliveryState.label}",
                style = MaterialTheme.typography.bodySmall,
                color = deliveryColor,
            )
        }
    }
}

@Composable
private fun AlertDetailScreen(
    alert: SharedAlertRecord,
    canAcknowledge: Boolean,
    busy: Boolean,
    actionMessage: String?,
    onBack: () -> Unit,
    onAcknowledge: () -> Unit,
) {
    val timeFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = Flight80Colors.TextPrimary)
            }
            Text(
                text = "Alert Details",
                style = MaterialTheme.typography.titleLarge,
                color = Flight80Colors.TextPrimary,
            )
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Flight80Colors.Surface),
            border = BorderStroke(1.5.dp, priorityColor(alert.priority)),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "${alert.priority.label.uppercase()} • ${alert.category.name}",
                    style = MaterialTheme.typography.labelMedium,
                    color = priorityColor(alert.priority),
                )
                Text(
                    text = alert.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Flight80Colors.TextPrimary,
                )
                Text(
                    text = alert.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Flight80Colors.TextPrimary,
                )
                HorizontalDivider(color = Flight80Colors.Border)
                Text(
                    text = "Created: ${timeFmt.format(Date(alert.createdAtEpochMs))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.TextMuted,
                )
                Text(
                    text = "Event ID: ${alert.eventId}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Flight80Colors.TextMuted,
                )
                val pushStatusColor = when (alert.notificationDeliveryState) {
                    NotificationDeliveryState.SENT -> Flight80Colors.Connected
                    NotificationDeliveryState.PARTIAL -> Flight80Colors.Connecting
                    NotificationDeliveryState.FAILED -> Flight80Colors.Error
                    else -> Flight80Colors.TextMuted
                }
                Text(
                    text = "Sync: ${alert.syncStatus.label} | Push: ${alert.notificationDeliveryState.label}" +
                        if (alert.notificationDetail.isNotBlank()) " (${alert.notificationDetail})" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = pushStatusColor,
                )
                if (alert.recipientDeliveries.isNotEmpty()) {
                    Text(
                        text = "Parent Device Push Status:",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Flight80Colors.TextPrimary,
                    )
                    alert.recipientDeliveries.forEach { rec ->
                        val recColor = when (rec.status) {
                            RecipientDeliveryStatus.SENT -> Flight80Colors.Connected
                            RecipientDeliveryStatus.RETRYABLE_FAILURE,
                            RecipientDeliveryStatus.PENDING -> Flight80Colors.Connecting
                            RecipientDeliveryStatus.PERMANENT_FAILURE -> Flight80Colors.Error
                        }
                        val detailSuffix = buildString {
                            if (rec.attemptCount > 0) append(" • attempts: ${rec.attemptCount}")
                            if (rec.lastError.isNotBlank()) append(" (${rec.lastError})")
                        }
                        Text(
                            text = "• ${rec.memberLabel}: ${rec.status.label}$detailSuffix",
                            style = MaterialTheme.typography.bodySmall,
                            color = recColor,
                        )
                    }
                }
                if (!alert.lastSyncError.isNullOrBlank()) {
                    Text(
                        text = "Last sync error: ${alert.lastSyncError}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.Error,
                    )
                }

                HorizontalDivider(color = Flight80Colors.Border)
                if (alert.acknowledged) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = Flight80Colors.Connected)
                        Text(
                            text = "Acknowledged by ${alert.acknowledgedByName ?: "Parent"}" +
                                (alert.acknowledgedAtEpochMs?.let { " at ${timeFmt.format(Date(it))}" } ?: ""),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Flight80Colors.Connected,
                        )
                    }
                } else {
                    Text(
                        text = "Status: Unacknowledged",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Flight80Colors.Connecting,
                    )
                }

                if (alert.ackHistory.isNotEmpty()) {
                    Text(
                        text = "Acknowledgement Log:",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Flight80Colors.TextPrimary,
                    )
                    alert.ackHistory.forEach { entry ->
                        Text(
                            text = "• ${entry.displayName} at ${timeFmt.format(Date(entry.acknowledgedAtEpochMs))}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Flight80Colors.TextMuted,
                        )
                    }
                }

                if (canAcknowledge) {
                    Button(
                        onClick = onAcknowledge,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Flight80Colors.Primary,
                            contentColor = Flight80Colors.OnPrimary,
                        ),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(if (alert.acknowledged) "Record Another Acknowledgement" else "Acknowledge Alert")
                    }
                } else {
                    Text(
                        text = "Only authorized family parents can acknowledge shared alerts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.TextMuted,
                    )
                }
            }
        }

        actionMessage?.let { StatusBanner(text = it, isError = false) }

        StatusBanner(
            text = "Acknowledging this alert records parent awareness in Firebase only. It does NOT turn off the local tablet alarm, does NOT silence the Flight-80 oximeter, and does NOT confirm the baby is safe.",
            isError = false,
        )
    }
}

@Composable
private fun FamilyPairingContent(
    uiState: FamilyUiState,
    viewModel: FamilyViewModel,
) {
    val clipboard = LocalClipboardManager.current

    uiState.pairingMessage?.let { msg ->
        StatusBanner(text = msg, isError = uiState.pairingIsError)
    }

    FamilySetupWizardCard(
        uiState = uiState,
        onOpenRelaySettings = { viewModel.selectSubTab(FamilySubTab.SETTINGS) },
    )

    // Device role & name selector shared across pairing actions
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
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Outlined.Devices, contentDescription = null, tint = Flight80Colors.Primary)
                Text("This Device Configuration", style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
            }
            OutlinedTextField(
                value = uiState.deviceNameInput,
                onValueChange = viewModel::onDeviceNameChange,
                singleLine = true,
                label = { Text("Device Label (e.g. Nursery Tablet / Mom Pixel)") },
                colors = darkFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DeviceRole.entries.forEach { role ->
                    val selected = uiState.selectedDeviceRole == role
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { viewModel.onSelectDeviceRole(role) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) Flight80Colors.Primary.copy(alpha = 0.14f) else Flight80Colors.SurfaceElevated,
                        border = BorderStroke(1.dp, if (selected) Flight80Colors.Primary else Flight80Colors.Border),
                    ) {
                        Text(
                            text = role.label,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = if (selected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            }

            if (uiState.selectedDeviceRole == DeviceRole.MONITOR_TABLET) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Replace existing monitoring tablet (parents only)",
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.TextMuted,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = uiState.replaceExistingMonitor,
                        onCheckedChange = viewModel::onToggleReplaceExistingMonitor,
                    )
                }
                if (uiState.currentUserRole == UserRole.MONITOR_DEVICE) {
                    Text(
                        text = "Note: This account has the monitor_device role. Only an authorized parent account can register or replace the primary monitoring tablet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.Error,
                    )
                }
            }

            if (uiState.prefs.activeFamilyId.isNotBlank()) {
                OutlinedButton(
                    onClick = viewModel::registerThisDevice,
                    enabled = !uiState.pairingBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Register / Update This Device in Family")
                }
            }
        }
    }

    // Create Family (Parent 1)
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
            Text("Create a New Family (Parent 1)", style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
            OutlinedTextField(
                value = uiState.familyNameInput,
                onValueChange = viewModel::onFamilyNameChange,
                singleLine = true,
                label = { Text("Family Name") },
                colors = darkFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = viewModel::createFamily,
                enabled = !uiState.pairingBusy,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Flight80Colors.Primary,
                    contentColor = Flight80Colors.OnPrimary,
                ),
            ) {
                Text("Create Family & Pair Device")
            }
        }
    }

    // Generate Invite Code (when paired)
    if (uiState.prefs.activeFamilyId.isNotBlank()) {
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
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Outlined.GroupAdd, contentDescription = null, tint = Flight80Colors.Primary)
                    Text("Invite Second Parent (Single-Use Code)", style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
                }
                OutlinedButton(
                    onClick = viewModel::generateInvitation,
                    enabled = !uiState.pairingBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Generate Single-Use Invite Code (15 min)")
                }
                uiState.generatedInvite?.let { invite ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = Flight80Colors.SurfaceElevated,
                        border = BorderStroke(1.dp, Flight80Colors.Primary),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = invite.code,
                                style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                                color = Flight80Colors.Primary,
                            )
                            IconButton(onClick = { clipboard.setText(AnnotatedString(invite.code)) }) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy invite code", tint = Flight80Colors.Primary)
                            }
                        }
                    }
                }
            }
        }
    }

    // Join Family via Invite Code (Parent 2)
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
            Text("Join Family with Invite Code (Parent 2)", style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
            OutlinedTextField(
                value = uiState.inviteCodeInput,
                onValueChange = viewModel::onInviteCodeChange,
                singleLine = true,
                label = { Text("Invitation Code (e.g. FLT80-XXXX-XXXX)") },
                colors = darkFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = viewModel::redeemInvitation,
                enabled = !uiState.pairingBusy,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Flight80Colors.Primary,
                    contentColor = Flight80Colors.OnPrimary,
                ),
            ) {
                Text("Verify & Join Family")
            }
        }
    }
}

@Composable
private fun FamilySettingsContent(
    uiState: FamilyUiState,
    viewModel: FamilyViewModel,
) {
    val context = LocalContext.current
    var notifGranted by remember {
        mutableStateOf(NotificationHelper.hasNotificationPermission(context))
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notifGranted = granted
    }

    uiState.settingsMessage?.let { msg ->
        StatusBanner(text = msg, isError = uiState.settingsIsError)
    }

    // Notification Permission & Sound/Vibration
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
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Outlined.NotificationsActive, contentDescription = null, tint = Flight80Colors.Primary)
                Text("Push Notifications & Local Alarm", style = MaterialTheme.typography.titleMedium, color = Flight80Colors.TextPrimary)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifGranted) {
                OutlinedButton(
                    onClick = { permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Grant Android Notification Permission")
                }
            } else {
                Text(
                    text = "Android notification permission: Granted",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.Connected,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Alert Sound", style = MaterialTheme.typography.bodyMedium, color = Flight80Colors.TextPrimary)
                Switch(checked = uiState.soundEnabled, onCheckedChange = viewModel::onSoundEnabledChange)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Alert Vibration", style = MaterialTheme.typography.bodyMedium, color = Flight80Colors.TextPrimary)
                Switch(checked = uiState.vibrationEnabled, onCheckedChange = viewModel::onVibrationEnabledChange)
            }
        }
    }

    // Parent-Configurable Clinician Thresholds (never invented by app)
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
            Text(
                text = "Clinician-Instructed Alert Thresholds",
                style = MaterialTheme.typography.titleMedium,
                color = Flight80Colors.TextPrimary,
            )
            Text(
                text = "Enter thresholds specified by your baby's clinician. Blank fields remain disabled and will not generate numeric SpO2 or Pulse alerts.",
                style = MaterialTheme.typography.bodySmall,
                color = Flight80Colors.TextMuted,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = uiState.spo2WarningInput,
                    onValueChange = viewModel::onSpo2WarningChange,
                    singleLine = true,
                    label = { Text("SpO2 Warn < %") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = darkFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = uiState.spo2HighInput,
                    onValueChange = viewModel::onSpo2HighChange,
                    singleLine = true,
                    label = { Text("SpO2 High < %") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = darkFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = uiState.spo2VeryHighInput,
                    onValueChange = viewModel::onSpo2VeryHighChange,
                    singleLine = true,
                    label = { Text("SpO2 Crit < %") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = darkFieldColors(),
                    modifier = Modifier.weight(1f),
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = uiState.pulseLowInput,
                    onValueChange = viewModel::onPulseLowChange,
                    singleLine = true,
                    label = { Text("Pulse Low < bpm") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = darkFieldColors(),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = uiState.pulseHighInput,
                    onValueChange = viewModel::onPulseHighChange,
                    singleLine = true,
                    label = { Text("Pulse High > bpm") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = darkFieldColors(),
                    modifier = Modifier.weight(1f),
                )
            }
            OutlinedTextField(
                value = uiState.repeatIntervalInput,
                onValueChange = viewModel::onRepeatIntervalChange,
                singleLine = true,
                label = { Text("Repeat Alert Cooldown (seconds, 15–3600)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = darkFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    // Apps Script Relay URL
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
            Text(
                text = "Trusted Notification Relay (Google Apps Script)",
                style = MaterialTheme.typography.titleMedium,
                color = Flight80Colors.TextPrimary,
            )
            OutlinedTextField(
                value = uiState.relayUrlInput,
                onValueChange = viewModel::onRelayUrlChange,
                singleLine = true,
                label = { Text("HTTPS Web App URL (https://script.google.com/macros/s/.../exec)") },
                colors = darkFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = viewModel::testRelayConnection,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Test Relay")
                }
                Button(
                    onClick = viewModel::saveSettings,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Flight80Colors.Primary,
                        contentColor = Flight80Colors.OnPrimary,
                    ),
                ) {
                    Text("Save Settings")
                }
            }
            uiState.relayTestMessage?.let {
                Text(text = it, style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextMuted)
            }
        }
    }
}

@Composable
private fun LiveFamilyStatusBoard(
    uiState: FamilyUiState,
    onOpenPairing: () -> Unit,
    onOpenFamilySettings: () -> Unit,
    onTriggerSync: () -> Unit,
) {
    val timeFmt = remember { SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()) }
    val parentMembers = uiState.members.filter { it.role == UserRole.PARENT }
    val monitorTablet = uiState.devices.firstOrNull { it.deviceRole == DeviceRole.MONITOR_TABLET && it.active }
    val hb = uiState.monitorHeartbeat

    val nextAction = when {
        uiState.prefs.activeFamilyId.isBlank() ->
            "Step 1/4: Create a family as Parent 1 or redeem an invite code in the Pairing tab."
        uiState.prefs.relayUrl.isBlank() ->
            "Step 2: Set your Apps Script Relay HTTPS URL in Family Settings before pairing the monitoring tablet."
        monitorTablet == null ->
            "Step 2: On the nursery tablet (signed in as an authorized parent), choose 'Primary Monitoring Tablet' and pair it."
        parentMembers.size < 2 ->
            "Steps 3–4: Generate a single-use invite code in Pairing and redeem it on Parent 2's phone."
        else ->
            "Setup complete: Both parents & primary monitoring tablet are paired and synced."
    }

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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val dotColor = when (uiState.monitorHealth.health) {
                        MonitoringDeviceHealth.ACTIVE -> Flight80Colors.Connected
                        MonitoringDeviceHealth.POTENTIALLY_STALE -> Flight80Colors.Connecting
                        MonitoringDeviceHealth.OFFLINE -> Flight80Colors.Error
                        MonitoringDeviceHealth.UNPAIRED -> Flight80Colors.TextMuted
                    }
                    Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(dotColor))
                    Text(
                        text = "Live Family Status • ${uiState.monitorHealth.health.label}",
                        style = MaterialTheme.typography.titleMedium,
                        color = Flight80Colors.TextPrimary,
                    )
                }
                OutlinedButton(onClick = onTriggerSync) {
                    Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Sync (${uiState.pendingSyncCount})")
                }
            }

            Text(text = uiState.monitorHealth.detail, style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextMuted)

            HorizontalDivider(color = Flight80Colors.Border)

            val p1Label = parentMembers.getOrNull(0)?.let { "${it.displayName} (Joined)" } ?: "Not joined yet"
            val p2Label = parentMembers.getOrNull(1)?.let { "${it.displayName} (Joined)" } ?: "Waiting for invite"
            Text("Parent 1: $p1Label • Parent 2: $p2Label", style = MaterialTheme.typography.bodySmall, color = Flight80Colors.TextPrimary)
            Text(
                text = "Primary Monitoring Tablet: " + (monitorTablet?.deviceName ?: "Not paired yet"),
                style = MaterialTheme.typography.bodySmall,
                color = if (monitorTablet != null) Flight80Colors.Connected else Flight80Colors.Connecting,
            )

            val hbText = hb?.lastSeenEpochMs?.takeIf { it > 0L }?.let { timeFmt.format(Date(it)) } ?: "Never"
            val camText = hb?.cameraConnectionState?.ifBlank { "Unknown" } ?: "Unknown"
            val ocrText = hb?.lastValidOcrTimestampMs?.takeIf { it > 0L }?.let { timeFmt.format(Date(it)) } ?: "No valid OCR yet"
            Text(
                text = "Last Heartbeat: $hbText • Camera: $camText",
                style = MaterialTheme.typography.labelMedium,
                color = Flight80Colors.TextMuted,
            )
            Text(
                text = "Last Valid OCR Timestamp: $ocrText",
                style = MaterialTheme.typography.labelMedium,
                color = Flight80Colors.TextMuted,
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = Flight80Colors.SurfaceElevated,
                border = BorderStroke(1.dp, Flight80Colors.Border),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = nextAction,
                        style = MaterialTheme.typography.bodySmall,
                        color = Flight80Colors.TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (uiState.prefs.relayUrl.isBlank()) {
                        TextButton(onClick = onOpenFamilySettings) { Text("Relay") }
                    } else if (monitorTablet == null || parentMembers.size < 2) {
                        TextButton(onClick = onOpenPairing) { Text("Setup") }
                    }
                }
            }
        }
    }
}

@Composable
private fun FamilySetupWizardCard(
    uiState: FamilyUiState,
    onOpenRelaySettings: () -> Unit,
) {
    val hasFamily = uiState.prefs.activeFamilyId.isNotBlank()
    val hasRelay = uiState.prefs.relayUrl.isNotBlank()
    val hasTablet = uiState.devices.any { it.deviceRole == DeviceRole.MONITOR_TABLET && it.active }
    val parentCount = uiState.members.count { it.role == UserRole.PARENT }
    val hasSecondParent = parentCount >= 2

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
                text = "5-Step Family Setup Guide (1 Tablet + 2 Parents)",
                style = MaterialTheme.typography.titleMedium,
                color = Flight80Colors.TextPrimary,
            )
            WizardStepRow(
                step = 1,
                title = "Create Family Group (Parent 1)",
                done = hasFamily,
                detail = if (hasFamily) "Family '${uiState.prefs.activeFamilyName}' active" else "Sign in as Parent 1 and create a family below.",
            )
            WizardStepRow(
                step = 2,
                title = "Pair Primary Monitoring Tablet",
                done = hasTablet,
                detail = if (!hasRelay) {
                    "Configure Apps Script Relay URL first (required for secure single-tablet registration)."
                } else if (hasTablet) {
                    "Primary tablet paired"
                } else {
                    "Run on a real nursery tablet signed in as a parent, choose Primary Monitoring Tablet, and pair."
                },
            )
            if (!hasRelay) {
                OutlinedButton(onClick = onOpenRelaySettings, modifier = Modifier.fillMaxWidth()) {
                    Text("Configure Apps Script Relay URL First")
                }
            }
            WizardStepRow(
                step = 3,
                title = "Generate Single-Use Invite (Parent 2)",
                done = uiState.generatedInvite != null || hasSecondParent,
                detail = if (hasSecondParent) "Completed" else "Parent 1 generates a 15-minute single-use code below.",
            )
            WizardStepRow(
                step = 4,
                title = "Parent 2 Joins via Invite Code",
                done = hasSecondParent,
                detail = "$parentCount / 2 authorized parents joined.",
            )
            WizardStepRow(
                step = 5,
                title = "Live Sync & Shared Family Acknowledgements",
                done = hasFamily && hasTablet && hasSecondParent,
                detail = "Alerts queue offline in SQLite, sync to RTDB, push to Parent phones, and keep tablet alarms independent.",
            )
        }
    }
}

@Composable
private fun WizardStepRow(
    step: Int,
    title: String,
    done: Boolean,
    detail: String,
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = if (done) Flight80Colors.Connected.copy(alpha = 0.2f) else Flight80Colors.SurfaceElevated,
            border = BorderStroke(1.dp, if (done) Flight80Colors.Connected else Flight80Colors.Border),
            modifier = Modifier.size(24.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = if (done) "✓" else step.toString(),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (done) Flight80Colors.Connected else Flight80Colors.TextMuted,
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (done) Flight80Colors.Connected else Flight80Colors.TextPrimary,
            )
            Text(text = detail, style = MaterialTheme.typography.labelMedium, color = Flight80Colors.TextMuted)
        }
    }
}

@Composable
private fun StatusBanner(
    text: String,
    isError: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (isError) Flight80Colors.ErrorContainer else Flight80Colors.SurfaceElevated,
        border = BorderStroke(1.dp, if (isError) Flight80Colors.ErrorBorder else Flight80Colors.Border),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (isError) {
                Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = Flight80Colors.Error, modifier = Modifier.size(18.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) Color(0xFFFECACA) else Flight80Colors.TextPrimary,
            )
        }
    }
}

@Composable
private fun darkFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Flight80Colors.Primary,
    unfocusedBorderColor = Flight80Colors.Border,
    focusedLabelColor = Flight80Colors.Primary,
    unfocusedLabelColor = Flight80Colors.TextMuted,
    focusedTextColor = Flight80Colors.TextPrimary,
    unfocusedTextColor = Flight80Colors.TextPrimary,
    cursorColor = Flight80Colors.Primary,
)

private fun priorityColor(priority: AlertPriority): Color = when (priority) {
    AlertPriority.CRITICAL, AlertPriority.HIGH -> Flight80Colors.Error
    AlertPriority.WARNING -> Flight80Colors.Connecting
    AlertPriority.LOW -> Flight80Colors.Primary
}
