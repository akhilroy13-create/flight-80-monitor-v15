package com.flight80.monitor.ui.camera

import com.flight80.monitor.rtsp.CameraStream
import com.flight80.monitor.rtsp.RtspConfig
import com.flight80.monitor.rtsp.RtspUrlBuilder

enum class ConnectionStatus(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting"),
    CONNECTED("Connected"),
    RECONNECTING("Buffering"),
    ERROR("Error"),
}

data class CameraUiState(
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
}
