package com.flight80.monitor.ui.camera

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.flight80.monitor.alerts.ActiveConditionRecord
import com.flight80.monitor.alerts.AlertNotificationGroup
import com.flight80.monitor.alerts.AlertSoundPreset
import com.flight80.monitor.alerts.AlertThresholds
import com.flight80.monitor.alerts.MonitoringFeatureSettings
import com.flight80.monitor.alerts.NotificationSoundConfig
import com.flight80.monitor.alerts.SustainedRuleSet
import com.flight80.monitor.calibration.CalibrationTarget
import com.flight80.monitor.calibration.DisplayLayoutMode
import com.flight80.monitor.calibration.NormalizedRegion
import com.flight80.monitor.data.local.HistoryTimeRangePreset
import com.flight80.monitor.rtsp.CameraStream
import com.flight80.monitor.rtsp.RtspConfig
import com.flight80.monitor.ui.calibration.CalibrationScreen
import com.flight80.monitor.ui.dashboard.MonitoringDashboardScreen
import com.flight80.monitor.ui.family.FamilyHubScreen
import com.flight80.monitor.ui.family.FamilyUiState
import com.flight80.monitor.ui.family.FamilyViewModel
import com.flight80.monitor.ui.settings.MonitoringSettingsScreen
import com.flight80.monitor.ui.theme.Flight80Colors
import com.flight80.monitor.ui.trends.TrendsScreen
import androidx.compose.ui.unit.sp

@Composable
fun ConnectCameraRoute(
    deepLinkEventId: String? = null,
    onConsumeDeepLink: () -> Unit = {},
    viewModel: ConnectCameraViewModel = viewModel(),
    familyViewModel: FamilyViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val familyUiState by familyViewModel.uiState.collectAsStateWithLifecycle()
    val player by viewModel.player.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(deepLinkEventId) {
        if (!deepLinkEventId.isNullOrBlank()) {
            viewModel.selectTab(MonitorTab.FAMILY)
            familyViewModel.openAlertDetails(deepLinkEventId)
            onConsumeDeepLink()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        viewModel.onStart()
        familyViewModel.onStart()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        val isRotating = context.findActivity()?.isChangingConfigurations == true
        viewModel.onStop(isChangingConfigurations = isRotating)
    }

    Flight80ShellScreen(
        uiState = uiState,
        familyUiState = familyUiState,
        familyViewModel = familyViewModel,
        player = player,
        onSelectTab = viewModel::selectTab,
        onAttachPlayerView = viewModel::attachPlayerView,
        onDetachPlayerView = viewModel::detachPlayerView,
        onIpAddressChange = viewModel::onIpAddressChange,
        onPortChange = viewModel::onPortChange,
        onUsernameChange = viewModel::onUsernameChange,
        onPasswordChange = viewModel::onPasswordChange,
        onStreamSelected = viewModel::onStreamSelected,
        onConnectClick = viewModel::connect,
        onDisconnectClick = viewModel::disconnect,
        onDismissError = viewModel::dismissError,
        onSelectCalibrationTarget = viewModel::selectCalibrationTarget,
        onToggleCalibrationVisibility = viewModel::toggleCalibrationRegionVisibility,
        onUpdateCalibrationRegion = viewModel::updateDraftRegion,
        onAdjustRegionRotation = viewModel::adjustDraftRegionRotation,
        onSetRegionRotation = viewModel::setDraftRegionRotation,
        onSelectDisplayLayoutMode = viewModel::selectDisplayLayoutMode,
        onResetCalibrationRegion = viewModel::resetDraftRegion,
        onSaveCalibration = viewModel::saveCalibration,
        onCancelCalibrationChanges = viewModel::cancelCalibrationChanges,
        onResetCalibrationDraft = viewModel::resetCalibrationDraft,
        onToggleDashboardOverlay = viewModel::toggleDashboardOverlay,
        onAcknowledgeFluidAlert = viewModel::acknowledgeFluidAlert,
        onSilenceLocalAlarm = viewModel::silenceLocalAlarm,
        onOpenConditionDetails = viewModel::openConditionDetails,
        onCloseConditionDetails = viewModel::closeConditionDetails,
        onAcknowledgeConditionLocally = viewModel::acknowledgeConditionLocally,
        onDismissConditionBanner = viewModel::dismissConditionBanner,
        onUpdateFeatureSettings = viewModel::updateFeatureSettings,
        onSaveImmediateThresholds = viewModel::saveImmediateThresholds,
        onSaveSustainedRules = viewModel::saveSustainedRules,
        onUpdateSoundConfig = viewModel::updateSoundConfig,
        onPreviewSound = viewModel::previewSound,
        onOpenChannelSettings = viewModel::openSystemChannelSettings,
        onSelectHistoryPreset = viewModel::selectHistoryPreset,
        onSetCustomHistoryRange = viewModel::setCustomHistoryRange,
        onRefreshHistory = viewModel::refreshHistory,
        onUpdateRetentionDays = viewModel::updateHistoryRetentionDays,
        onPruneOldHistoryNow = viewModel::pruneOldHistoryNow,
        onClearHistoryNow = viewModel::clearHistoryNow,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Flight80ShellScreen(
    uiState: CameraUiState,
    familyUiState: FamilyUiState,
    familyViewModel: FamilyViewModel,
    player: ExoPlayer?,
    onSelectTab: (MonitorTab) -> Unit,
    onAttachPlayerView: (PlayerView?) -> Unit,
    onDetachPlayerView: (PlayerView) -> Unit,
    onIpAddressChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onStreamSelected: (CameraStream) -> Unit,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onDismissError: () -> Unit,
    onSelectCalibrationTarget: (CalibrationTarget) -> Unit,
    onToggleCalibrationVisibility: (CalibrationTarget) -> Unit,
    onUpdateCalibrationRegion: (CalibrationTarget, NormalizedRegion) -> Unit,
    onAdjustRegionRotation: (CalibrationTarget, Float) -> Unit,
    onSetRegionRotation: (CalibrationTarget, Float) -> Unit,
    onSelectDisplayLayoutMode: (DisplayLayoutMode) -> Unit,
    onResetCalibrationRegion: (CalibrationTarget) -> Unit,
    onSaveCalibration: () -> Unit,
    onCancelCalibrationChanges: () -> Unit,
    onResetCalibrationDraft: () -> Unit,
    onToggleDashboardOverlay: () -> Unit,
    onAcknowledgeFluidAlert: () -> Unit,
    onSilenceLocalAlarm: () -> Unit,
    onOpenConditionDetails: (ActiveConditionRecord) -> Unit,
    onCloseConditionDetails: () -> Unit,
    onAcknowledgeConditionLocally: (String) -> Unit,
    onDismissConditionBanner: (String) -> Unit,
    onUpdateFeatureSettings: ((MonitoringFeatureSettings) -> MonitoringFeatureSettings) -> Unit,
    onSaveImmediateThresholds: (AlertThresholds) -> Unit,
    onSaveSustainedRules: (SustainedRuleSet) -> Unit,
    onUpdateSoundConfig: (AlertNotificationGroup, NotificationSoundConfig) -> Unit,
    onPreviewSound: (AlertSoundPreset, Boolean) -> Unit,
    onOpenChannelSettings: (AlertNotificationGroup) -> Unit,
    onSelectHistoryPreset: (HistoryTimeRangePreset) -> Unit,
    onSetCustomHistoryRange: (Long, Long) -> Unit,
    onRefreshHistory: () -> Unit,
    onUpdateRetentionDays: (Int) -> Unit,
    onPruneOldHistoryNow: () -> Unit,
    onClearHistoryNow: () -> Unit,
) {
    Scaffold(
        containerColor = Flight80Colors.Background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Flight80Colors.Background,
                    titleContentColor = Flight80Colors.TextPrimary,
                ),
                title = {
                    Column {
                        Text(
                            text = "Flight-80 Monitor",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            text = when (uiState.activeTab) {
                                MonitorTab.CONNECT -> "Connect Camera • Local Wi-Fi RTSP"
                                MonitorTab.CALIBRATE -> "Camera Calibration • Independent Regions & Rotation"
                                MonitorTab.DASHBOARD -> "Live Monitor • On-Device Visual Assistance"
                                MonitorTab.TRENDS -> "Vitals Trends • Recorded History & Coverage"
                                MonitorTab.FAMILY -> "Family Alerts • Setup Wizard & Parent Sync"
                                MonitorTab.SETTINGS -> "Settings • Sensors, Sustained Rules & Sounds"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Flight80Colors.TextMuted,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { onSelectTab(MonitorTab.SETTINGS) }) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "Open Monitoring Settings",
                            tint = if (uiState.activeTab == MonitorTab.SETTINGS) {
                                Flight80Colors.Primary
                            } else {
                                Flight80Colors.TextMuted
                            },
                        )
                    }
                    ConnectionStatusBadge(
                        status = uiState.status,
                        modifier = Modifier.padding(end = 12.dp),
                    )
                },
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = Flight80Colors.Surface,
                contentColor = Flight80Colors.TextPrimary,
            ) {
                MonitorTab.entries.filter { it.showInBottomBar }.forEach { tab ->
                    val icon = when (tab) {
                        MonitorTab.CONNECT -> Icons.Outlined.SettingsInputAntenna
                        MonitorTab.CALIBRATE -> Icons.Outlined.CropFree
                        MonitorTab.DASHBOARD -> Icons.Outlined.Dashboard
                        MonitorTab.TRENDS -> Icons.Outlined.ShowChart
                        MonitorTab.FAMILY -> Icons.Outlined.Notifications
                        MonitorTab.SETTINGS -> Icons.Outlined.Settings
                    }
                    NavigationBarItem(
                        selected = uiState.activeTab == tab,
                        onClick = { onSelectTab(tab) },
                        icon = { Icon(imageVector = icon, contentDescription = tab.label) },
                        label = {
                            Text(
                                text = tab.label,
                                fontSize = 11.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Flight80Colors.Primary,
                            selectedTextColor = Flight80Colors.Primary,
                            indicatorColor = Flight80Colors.Primary.copy(alpha = 0.14f),
                            unselectedIconColor = Flight80Colors.TextMuted,
                            unselectedTextColor = Flight80Colors.TextMuted,
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
        ) {
            when (uiState.activeTab) {
                MonitorTab.CONNECT -> ConnectCameraContent(
                    uiState = uiState,
                    player = player,
                    onAttachPlayerView = onAttachPlayerView,
                    onDetachPlayerView = onDetachPlayerView,
                    onIpAddressChange = onIpAddressChange,
                    onPortChange = onPortChange,
                    onUsernameChange = onUsernameChange,
                    onPasswordChange = onPasswordChange,
                    onStreamSelected = onStreamSelected,
                    onConnectClick = onConnectClick,
                    onDisconnectClick = onDisconnectClick,
                    onDismissError = onDismissError,
                )

                MonitorTab.CALIBRATE -> CalibrationScreen(
                    uiState = uiState,
                    player = player,
                    onAttachPlayerView = onAttachPlayerView,
                    onDetachPlayerView = onDetachPlayerView,
                    onSelectTarget = onSelectCalibrationTarget,
                    onToggleVisibility = onToggleCalibrationVisibility,
                    onUpdateRegion = onUpdateCalibrationRegion,
                    onAdjustRotation = onAdjustRegionRotation,
                    onSetRotation = onSetRegionRotation,
                    onSelectLayoutMode = onSelectDisplayLayoutMode,
                    onResetRegion = onResetCalibrationRegion,
                    onSaveCalibration = onSaveCalibration,
                    onCancelChanges = onCancelCalibrationChanges,
                    onResetAll = onResetCalibrationDraft,
                    onOpenDashboard = { onSelectTab(MonitorTab.DASHBOARD) },
                )

                MonitorTab.DASHBOARD -> MonitoringDashboardScreen(
                    uiState = uiState,
                    player = player,
                    onAttachPlayerView = onAttachPlayerView,
                    onDetachPlayerView = onDetachPlayerView,
                    onToggleOverlay = onToggleDashboardOverlay,
                    onOpenCalibration = { onSelectTab(MonitorTab.CALIBRATE) },
                    onOpenConnect = { onSelectTab(MonitorTab.CONNECT) },
                    onOpenTrends = { onSelectTab(MonitorTab.TRENDS) },
                    onOpenSettings = { onSelectTab(MonitorTab.SETTINGS) },
                    onAcknowledgeFluidAlert = onAcknowledgeFluidAlert,
                    onSilenceLocalAlarm = onSilenceLocalAlarm,
                    onOpenConditionDetails = onOpenConditionDetails,
                    onCloseConditionDetails = onCloseConditionDetails,
                    onAcknowledgeConditionLocally = onAcknowledgeConditionLocally,
                    onDismissConditionBanner = onDismissConditionBanner,
                )

                MonitorTab.TRENDS -> TrendsScreen(
                    uiState = uiState,
                    onSelectPreset = onSelectHistoryPreset,
                    onSetCustomRange = onSetCustomHistoryRange,
                    onRefreshHistory = onRefreshHistory,
                    onUpdateRetentionDays = onUpdateRetentionDays,
                    onPruneOldHistoryNow = onPruneOldHistoryNow,
                    onClearHistoryNow = onClearHistoryNow,
                )

                MonitorTab.FAMILY -> FamilyHubScreen(
                    uiState = familyUiState,
                    viewModel = familyViewModel,
                )

                MonitorTab.SETTINGS -> MonitoringSettingsScreen(
                    uiState = uiState,
                    onUpdateFeatureSettings = onUpdateFeatureSettings,
                    onSaveImmediateThresholds = onSaveImmediateThresholds,
                    onSaveSustainedRules = onSaveSustainedRules,
                    onUpdateSoundConfig = onUpdateSoundConfig,
                    onPreviewSound = onPreviewSound,
                    onOpenChannelSettings = onOpenChannelSettings,
                )
            }
        }
    }
}

@Composable
private fun ConnectCameraContent(
    uiState: CameraUiState,
    player: ExoPlayer?,
    onAttachPlayerView: (PlayerView?) -> Unit,
    onDetachPlayerView: (PlayerView) -> Unit,
    onIpAddressChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onStreamSelected: (CameraStream) -> Unit,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onDismissError: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var passwordVisible by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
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
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Flight80Colors.Surface)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Videocam,
                        contentDescription = null,
                        tint = if (uiState.status == ConnectionStatus.CONNECTED) {
                            Flight80Colors.Primary
                        } else {
                            Flight80Colors.TextMuted
                        },
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = uiState.previewTargetUrl,
                        style = MaterialTheme.typography.labelMedium,
                        color = Flight80Colors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        AnimatedVisibility(visible = uiState.errorMessage != null) {
            uiState.errorMessage?.let { message ->
                ErrorMessageCard(
                    message = message,
                    onDismiss = onDismissError,
                )
            }
        }

        CameraConnectionFormCard(
            uiState = uiState,
            passwordVisible = passwordVisible,
            onTogglePasswordVisibility = { passwordVisible = !passwordVisible },
            onIpAddressChange = onIpAddressChange,
            onPortChange = onPortChange,
            onUsernameChange = onUsernameChange,
            onPasswordChange = onPasswordChange,
            onStreamSelected = onStreamSelected,
            onConnectAction = {
                focusManager.clearFocus()
                onConnectClick()
            },
        )

        ConnectionControlsRow(
            isConnectEnabled = !uiState.isConnectingOrConnected && uiState.ipAddress.isNotBlank(),
            isDisconnectEnabled = uiState.isConnectingOrConnected,
            isConnecting = uiState.status == ConnectionStatus.CONNECTING,
            onConnectClick = {
                focusManager.clearFocus()
                onConnectClick()
            },
            onDisconnectClick = {
                focusManager.clearFocus()
                onDisconnectClick()
            },
        )

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun ConnectionStatusBadge(
    status: ConnectionStatus,
    modifier: Modifier = Modifier,
) {
    val dotColor = when (status) {
        ConnectionStatus.CONNECTED -> Flight80Colors.Connected
        ConnectionStatus.CONNECTING, ConnectionStatus.RECONNECTING -> Flight80Colors.Connecting
        ConnectionStatus.ERROR -> Flight80Colors.Error
        ConnectionStatus.DISCONNECTED -> Flight80Colors.TextMuted
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = Flight80Colors.SurfaceElevated,
        border = BorderStroke(1.dp, Flight80Colors.Border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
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
                text = status.label,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = Flight80Colors.TextPrimary,
            )
        }
    }
}

@Composable
private fun ErrorMessageCard(
    message: String,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = Flight80Colors.ErrorContainer,
        border = BorderStroke(1.dp, Flight80Colors.ErrorBorder),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = "Connection error",
                tint = Flight80Colors.Error,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(20.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFFECACA),
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Dismiss error",
                    tint = Color(0xFFFCA5A5),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun CameraConnectionFormCard(
    uiState: CameraUiState,
    passwordVisible: Boolean,
    onTogglePasswordVisibility: () -> Unit,
    onIpAddressChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onStreamSelected: (CameraStream) -> Unit,
    onConnectAction: () -> Unit,
) {
    val fieldsEnabled = !uiState.isConnectingOrConnected
    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Flight80Colors.Primary,
        unfocusedBorderColor = Flight80Colors.Border,
        disabledBorderColor = Flight80Colors.Border.copy(alpha = 0.5f),
        focusedLabelColor = Flight80Colors.Primary,
        unfocusedLabelColor = Flight80Colors.TextMuted,
        focusedTextColor = Flight80Colors.TextPrimary,
        unfocusedTextColor = Flight80Colors.TextPrimary,
        disabledTextColor = Flight80Colors.TextMuted,
        cursorColor = Flight80Colors.Primary,
    )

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
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Wifi,
                    contentDescription = null,
                    tint = Flight80Colors.Primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Imou Camera Connection",
                    style = MaterialTheme.typography.titleMedium,
                    color = Flight80Colors.TextPrimary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = uiState.ipAddress,
                    onValueChange = onIpAddressChange,
                    enabled = fieldsEnabled,
                    singleLine = true,
                    label = { Text("Camera IP Address") },
                    placeholder = { Text("192.168.1.100") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    ),
                    colors = textFieldColors,
                    modifier = Modifier.weight(2.2f),
                )

                OutlinedTextField(
                    value = uiState.port,
                    onValueChange = onPortChange,
                    enabled = fieldsEnabled,
                    singleLine = true,
                    label = { Text("RTSP Port") },
                    placeholder = { Text(RtspConfig.DEFAULT_RTSP_PORT.toString()) },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Next,
                    ),
                    colors = textFieldColors,
                    modifier = Modifier.weight(1f),
                )
            }

            OutlinedTextField(
                value = uiState.username,
                onValueChange = onUsernameChange,
                enabled = fieldsEnabled,
                singleLine = true,
                label = { Text("Username") },
                placeholder = { Text("admin") },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next,
                ),
                colors = textFieldColors,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = uiState.password,
                onValueChange = onPasswordChange,
                enabled = fieldsEnabled,
                singleLine = true,
                label = { Text("Password / Safety Code") },
                visualTransformation = if (passwordVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(onClick = onTogglePasswordVisibility) {
                        Icon(
                            imageVector = if (passwordVisible) {
                                Icons.Outlined.VisibilityOff
                            } else {
                                Icons.Outlined.Visibility
                            },
                            contentDescription = if (passwordVisible) {
                                "Hide password"
                            } else {
                                "Show password"
                            },
                            tint = Flight80Colors.TextMuted,
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (fieldsEnabled) {
                            onConnectAction()
                        }
                    },
                ),
                colors = textFieldColors,
                modifier = Modifier.fillMaxWidth(),
            )

            StreamSelectorSection(
                selectedStream = uiState.selectedStream,
                isActiveSession = uiState.isConnectingOrConnected,
                onStreamSelected = onStreamSelected,
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = Flight80Colors.SurfaceElevated,
                border = BorderStroke(1.dp, Flight80Colors.Border),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Stream path: ${uiState.selectedStream.path}",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = Flight80Colors.TextPrimary,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = Flight80Colors.TextMuted,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "Credentials remain in memory for this session only and are never logged or uploaded.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Flight80Colors.TextMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamSelectorSection(
    selectedStream: CameraStream,
    isActiveSession: Boolean,
    onStreamSelected: (CameraStream) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Camera Stream",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = Flight80Colors.TextMuted,
            )
            if (isActiveSession) {
                Text(
                    text = "Tap to switch & reconnect",
                    style = MaterialTheme.typography.bodySmall,
                    color = Flight80Colors.Primary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            listOf(CameraStream.SUBSTREAM, CameraStream.MAIN_STREAM).forEach { stream ->
                val isSelected = selectedStream == stream
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .semantics {
                            role = Role.RadioButton
                            selected = isSelected
                        }
                        .clickable { onStreamSelected(stream) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) {
                        Flight80Colors.Primary.copy(alpha = 0.14f)
                    } else {
                        Flight80Colors.SurfaceElevated
                    },
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) Flight80Colors.Primary else Flight80Colors.Border,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stream.label,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isSelected) Flight80Colors.Primary else Flight80Colors.TextPrimary,
                        )
                        Text(
                            text = "subtype=${stream.subtype}" + if (stream == CameraStream.SUBSTREAM) " (Default)" else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = Flight80Colors.TextMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionControlsRow(
    isConnectEnabled: Boolean,
    isDisconnectEnabled: Boolean,
    isConnecting: Boolean,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(
            onClick = onConnectClick,
            enabled = isConnectEnabled,
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Flight80Colors.Primary,
                contentColor = Flight80Colors.OnPrimary,
                disabledContainerColor = Flight80Colors.SurfaceElevated,
                disabledContentColor = Flight80Colors.TextMuted,
            ),
            modifier = Modifier
                .weight(1f)
                .height(48.dp),
        ) {
            if (isConnecting) {
                CircularProgressIndicator(
                    color = Flight80Colors.TextPrimary,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Connecting…")
            } else {
                Text(
                    text = "Connect",
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        OutlinedButton(
            onClick = onDisconnectClick,
            enabled = isDisconnectEnabled,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(
                width = 1.dp,
                color = if (isDisconnectEnabled) Flight80Colors.Error else Flight80Colors.Border,
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = Flight80Colors.Error,
                disabledContentColor = Flight80Colors.TextMuted,
            ),
            modifier = Modifier
                .weight(1f)
                .height(48.dp),
        ) {
            Text(
                text = "Disconnect",
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
