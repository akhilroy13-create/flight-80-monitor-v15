package com.flight80.monitor.ui.camera

import com.flight80.monitor.alerts.ActiveConditionRecord
import com.flight80.monitor.alerts.AlertClassification
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.alerts.AlertSoundPreferences
import com.flight80.monitor.alerts.AlertThresholds
import com.flight80.monitor.alerts.MonitoringFeatureSettings
import com.flight80.monitor.alerts.SustainedRuleEvaluation
import com.flight80.monitor.alerts.SustainedRuleSet
import com.flight80.monitor.auth.FamilyPreferencesSnapshot
import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.CalibrationTarget
import com.flight80.monitor.data.local.HistoryTimeRangePreset
import com.flight80.monitor.data.local.VitalsHistoryStatistics
import com.flight80.monitor.events.MonitoringEvent
import com.flight80.monitor.rtsp.CameraStream
import com.flight80.monitor.rtsp.RtspConfig
import com.flight80.monitor.rtsp.RtspUrlBuilder
import com.flight80.monitor.vision.ocr.OcrSnapshot
import com.flight80.monitor.vision.tracking.BabyMovementObservation
import com.flight80.monitor.vision.tracking.TrackingSnapshot

enum class MonitorTab(val label: String, val showInBottomBar: Boolean = true) {
    CONNECT("Connect", showInBottomBar = true),
    CALIBRATE("Calibrate", showInBottomBar = true),
    DASHBOARD("Dashboard", showInBottomBar = true),
    TRENDS("Trends", showInBottomBar = true),
    FAMILY("Family", showInBottomBar = true),
    SETTINGS("Settings", showInBottomBar = false),
}

enum class ConnectionStatus(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting"),
    CONNECTED("Connected"),
    RECONNECTING("Buffering"),
    ERROR("Error"),
}

data class CameraUiState(
    val activeTab: MonitorTab = MonitorTab.CONNECT,
    val ipAddress: String = "",
    val port: String = RtspConfig.DEFAULT_RTSP_PORT.toString(),
    val username: String = "",
    val password: String = "",
    val selectedStream: CameraStream = RtspConfig.DEFAULT_STREAM,
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val errorMessage: String? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val activeSanitizedEndpoint: String? = null,
    val savedCalibration: CalibrationConfig = CalibrationConfig(),
    val draftCalibration: CalibrationConfig = CalibrationConfig(),
    val activeCalibrationTarget: CalibrationTarget = CalibrationTarget.BABY,
    val visibleCalibrationRegions: Set<CalibrationTarget> = CalibrationTarget.entries.toSet(),
    val calibrationSavedBanner: Boolean = false,
    val calibrationValidationError: String? = null,
    val showOverlayOnDashboard: Boolean = true,
    val tracking: TrackingSnapshot = TrackingSnapshot(),
    val ocr: OcrSnapshot = OcrSnapshot(),
    val babyMovement: BabyMovementObservation = BabyMovementObservation(),
    val activeFluidAlertMessage: String? = null,
    val fluidMonitoringBaselineReady: Boolean = false,
    val eventHistory: List<MonitoringEvent> = emptyList(),
    val localAlarmActive: Boolean = false,
    val localAlarmPriority: AlertPriority? = null,
    val localAlarmClassification: AlertClassification? = null,
    val pendingSyncCount: Int = 0,
    val featureSettings: MonitoringFeatureSettings = MonitoringFeatureSettings(),
    val immediateThresholds: AlertThresholds = AlertThresholds(),
    val sustainedRules: SustainedRuleSet = SustainedRuleSet(),
    val soundPreferences: AlertSoundPreferences = AlertSoundPreferences(),
    val sustainedSpo2Evaluation: SustainedRuleEvaluation? = null,
    val sustainedPulseEvaluation: SustainedRuleEvaluation? = null,
    val activeConditions: List<ActiveConditionRecord> = emptyList(),
    val recentResolvedConditions: List<ActiveConditionRecord> = emptyList(),
    val selectedConditionDetails: ActiveConditionRecord? = null,
    val selectedHistoryPreset: HistoryTimeRangePreset = HistoryTimeRangePreset.SIX_HOURS,
    val customRangeStartMs: Long? = null,
    val customRangeEndMs: Long? = null,
    val historyStats: VitalsHistoryStatistics? = null,
    val totalStoredSamplesCount: Int = 0,
    val historyRetentionDays: Int = FamilyPreferencesSnapshot.DEFAULT_HISTORY_RETENTION_DAYS,
    val lastValidOcrTimestampMs: Long = 0L,
    val settingsSavedBanner: String? = null,
    val settingsErrorBanner: String? = null,
) {
    val isConnectingOrConnected: Boolean
        get() = status == ConnectionStatus.CONNECTING ||
            status == ConnectionStatus.CONNECTED ||
            status == ConnectionStatus.RECONNECTING

    val previewTargetUrl: String
        get() = activeSanitizedEndpoint ?: RtspUrlBuilder.buildSanitizedDisplayUrl(
            rawIpOrHost = ipAddress,
            rawPort = port,
            stream = selectedStream,
        )

    val hasVideoDimensions: Boolean
        get() = videoWidth > 0 && videoHeight > 0

    val videoAspectRatio: Float
        get() = if (videoWidth > 0 && videoHeight > 0) {
            (videoWidth.toFloat() / videoHeight.toFloat()).coerceIn(0.5f, 2.5f)
        } else {
            16f / 9f
        }
}
