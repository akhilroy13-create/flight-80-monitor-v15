package com.flight80.monitor.ui.camera

import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.CalibrationTarget
import com.flight80.monitor.events.MonitoringEvent
import com.flight80.monitor.rtsp.CameraStream
import com.flight80.monitor.rtsp.RtspConfig
import com.flight80.monitor.rtsp.RtspUrlBuilder
import com.flight80.monitor.vision.ocr.OcrSnapshot
import com.flight80.monitor.vision.tracking.TrackingSnapshot

enum class MonitorTab(val label: String) {
    CONNECT("Connect"),
    CALIBRATE("Calibrate"),
    DASHBOARD("Dashboard"),
    FAMILY("Family"),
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
    val activeFluidAlertMessage: String? = null,
    val fluidMonitoringBaselineReady: Boolean = false,
    val eventHistory: List<MonitoringEvent> = emptyList(),
    val localAlarmActive: Boolean = false,
    val localAlarmPriority: AlertPriority? = null,
    val pendingSyncCount: Int = 0,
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
