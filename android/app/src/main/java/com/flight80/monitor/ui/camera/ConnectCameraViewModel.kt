package com.flight80.monitor.ui.camera

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.calibration.CalibrationStore
import com.flight80.monitor.calibration.CalibrationTarget
import com.flight80.monitor.calibration.DataStoreCalibrationRepository
import com.flight80.monitor.calibration.NormalizedRect
import com.flight80.monitor.events.MonitoringEventLogger
import com.flight80.monitor.events.MonitoringEventType
import com.flight80.monitor.rtsp.CameraStream
import com.flight80.monitor.rtsp.RtspConfig
import com.flight80.monitor.rtsp.RtspErrorMapper
import com.flight80.monitor.rtsp.RtspUrlBuilder
import com.flight80.monitor.rtsp.RtspValidationResult
import com.flight80.monitor.vision.FrameCaptureHelper
import com.flight80.monitor.vision.MonitoringPipelineCoordinator
import com.flight80.monitor.vision.tracking.TrackingStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ConnectCameraViewModel(application: Application) : AndroidViewModel(application) {

    private val calibrationStore: CalibrationStore = DataStoreCalibrationRepository(application)
    private val frameCaptureHelper = FrameCaptureHelper()
    private val pipelineCoordinator = MonitoringPipelineCoordinator()
    private val eventLogger = MonitoringEventLogger()

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val _player = MutableStateFlow<ExoPlayer?>(null)
    val player: StateFlow<ExoPlayer?> = _player.asStateFlow()

    private var shouldResumeOnForeground = false
    private var hasRenderedFrameInSession = false
    private var monitoringJob: Job? = null
    private var hasEditedDraftCalibration = false
    private var lastTrackingWarningRecorded: String? = null

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _uiState.update { state ->
                        if (state.status == ConnectionStatus.ERROR || state.status == ConnectionStatus.DISCONNECTED) {
                            state
                        } else {
                            state.copy(
                                status = if (hasRenderedFrameInSession) {
                                    ConnectionStatus.RECONNECTING
                                } else {
                                    ConnectionStatus.CONNECTING
                                },
                            )
                        }
                    }
                }

                Player.STATE_READY -> {
                    _uiState.update { state ->
                        state.copy(
                            status = ConnectionStatus.CONNECTED,
                            errorMessage = null,
                        )
                    }
                    evaluateMonitoringLoop()
                }

                Player.STATE_ENDED -> {
                    shouldResumeOnForeground = false
                    stopMonitoringLoop("Camera closed the RTSP stream")
                    releasePlayerInternal()
                    val events = eventLogger.record(
                        type = MonitoringEventType.CAMERA_STATUS,
                        message = "Camera closed the RTSP stream.",
                        timestampMs = System.currentTimeMillis(),
                    )
                    _uiState.update { state ->
                        state.copy(
                            status = ConnectionStatus.ERROR,
                            errorMessage = "Camera closed the RTSP stream. Tap Connect to retry.",
                            videoWidth = 0,
                            videoHeight = 0,
                            eventHistory = events,
                        )
                    }
                }

                Player.STATE_IDLE -> Unit
            }
        }

        override fun onRenderedFirstFrame() {
            hasRenderedFrameInSession = true
            val events = eventLogger.record(
                type = MonitoringEventType.CAMERA_STATUS,
                message = "Connected to ${_uiState.value.selectedStream.label} (subtype=${_uiState.value.selectedStream.subtype}).",
                timestampMs = System.currentTimeMillis(),
            )
            _uiState.update { state ->
                state.copy(
                    status = ConnectionStatus.CONNECTED,
                    errorMessage = null,
                    eventHistory = events,
                )
            }
            evaluateMonitoringLoop()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                _uiState.update { state ->
                    state.copy(
                        videoWidth = videoSize.width,
                        videoHeight = videoSize.height,
                    )
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            shouldResumeOnForeground = false
            val friendlyMessage = RtspErrorMapper.map(error)
            stopMonitoringLoop("Connection error")
            releasePlayerInternal()
            val events = eventLogger.record(
                type = MonitoringEventType.CAMERA_STATUS,
                message = friendlyMessage,
                timestampMs = System.currentTimeMillis(),
            )
            _uiState.update { state ->
                state.copy(
                    status = ConnectionStatus.ERROR,
                    errorMessage = friendlyMessage,
                    videoWidth = 0,
                    videoHeight = 0,
                    eventHistory = events,
                )
            }
        }
    }

    init {
        viewModelScope.launch {
            calibrationStore.calibrationFlow.collect { saved ->
                val trackingSnapshot = pipelineCoordinator.configureCalibration(saved)
                _uiState.update { state ->
                    state.copy(
                        savedCalibration = saved,
                        draftCalibration = if (hasEditedDraftCalibration) state.draftCalibration else saved,
                        tracking = trackingSnapshot,
                    )
                }
                evaluateMonitoringLoop()
            }
        }
    }

    fun selectTab(tab: MonitorTab) {
        _uiState.update { state ->
            state.copy(
                activeTab = tab,
                calibrationSavedBanner = false,
            )
        }
        evaluateMonitoringLoop()
    }

    fun attachPlayerView(playerView: PlayerView?) {
        frameCaptureHelper.attachPlayerView(playerView)
    }

    fun detachPlayerView(playerView: PlayerView) {
        frameCaptureHelper.detachPlayerView(playerView)
    }

    fun onIpAddressChange(value: String) {
        _uiState.update { it.copy(ipAddress = value) }
    }

    fun onPortChange(value: String) {
        val digitsOnly = value.filter { it.isDigit() }.take(5)
        _uiState.update { it.copy(port = digitsOnly) }
    }

    fun onUsernameChange(value: String) {
        _uiState.update { it.copy(username = value) }
    }

    fun onPasswordChange(value: String) {
        _uiState.update { it.copy(password = value) }
    }

    fun onStreamSelected(stream: CameraStream) {
        val current = _uiState.value
        if (current.selectedStream == stream) {
            return
        }

        val shouldReconnect = current.isConnectingOrConnected || _player.value != null
        _uiState.update { state ->
            state.copy(
                selectedStream = stream,
                activeSanitizedEndpoint = if (shouldReconnect) state.activeSanitizedEndpoint else null,
            )
        }

        if (shouldReconnect) {
            connect()
        }
    }

    fun selectCalibrationTarget(target: CalibrationTarget) {
        _uiState.update { it.copy(activeCalibrationTarget = target) }
    }

    fun updateDraftRegion(target: CalibrationTarget, rect: NormalizedRect) {
        hasEditedDraftCalibration = true
        val clamped = rect.clamped()
        _uiState.update { state ->
            val updatedDraft = when (target) {
                CalibrationTarget.BABY -> state.draftCalibration.copy(babyRegion = clamped)
                CalibrationTarget.OXIMETER -> state.draftCalibration.copy(oximeterRegion = clamped)
            }
            state.copy(
                draftCalibration = updatedDraft,
                calibrationSavedBanner = false,
            )
        }
    }

    fun saveCalibration() {
        val draft = _uiState.value.draftCalibration
            .copy(
                isCalibrated = true,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            .normalized()

        hasEditedDraftCalibration = false
        lastTrackingWarningRecorded = null

        viewModelScope.launch {
            calibrationStore.save(draft)
            val events = eventLogger.record(
                type = MonitoringEventType.CAMERA_STATUS,
                message = "Camera calibration saved locally.",
                timestampMs = System.currentTimeMillis(),
            )
            _uiState.update { state ->
                state.copy(
                    savedCalibration = draft,
                    draftCalibration = draft,
                    calibrationSavedBanner = true,
                    activeFluidAlertMessage = null,
                    eventHistory = events,
                )
            }
        }
    }

    fun resetCalibrationDraft() {
        hasEditedDraftCalibration = true
        _uiState.update { state ->
            state.copy(
                draftCalibration = CalibrationConfig(
                    isCalibrated = state.savedCalibration.isCalibrated,
                    updatedAtEpochMs = state.savedCalibration.updatedAtEpochMs,
                ),
                calibrationSavedBanner = false,
            )
        }
    }

    fun toggleDashboardOverlay() {
        _uiState.update { it.copy(showOverlayOnDashboard = !it.showOverlayOnDashboard) }
    }

    fun acknowledgeFluidAlert() {
        val updatedEvents = eventLogger.acknowledgeFluidAlerts()
        _uiState.update { state ->
            state.copy(
                activeFluidAlertMessage = null,
                eventHistory = updatedEvents,
            )
        }
    }

    fun dismissError() {
        _uiState.update { state ->
            state.copy(
                errorMessage = null,
                status = if (state.status == ConnectionStatus.ERROR) {
                    ConnectionStatus.DISCONNECTED
                } else {
                    state.status
                },
            )
        }
    }

    @OptIn(UnstableApi::class)
    fun connect() {
        val snapshot = _uiState.value

        if (!hasLocalOrInternetNetwork()) {
            _uiState.update {
                it.copy(
                    status = ConnectionStatus.ERROR,
                    errorMessage = "No active Wi-Fi or network connection detected. Connect your phone to the same local Wi-Fi as the camera.",
                )
            }
            return
        }

        val validation = RtspUrlBuilder.build(
            rawIpOrHost = snapshot.ipAddress,
            rawPort = snapshot.port,
            username = snapshot.username,
            password = snapshot.password,
            stream = snapshot.selectedStream,
        )

        when (validation) {
            is RtspValidationResult.Invalid -> {
                _uiState.update {
                    it.copy(
                        status = ConnectionStatus.ERROR,
                        errorMessage = validation.message,
                    )
                }
            }

            is RtspValidationResult.Valid -> {
                stopMonitoringLoop("Reconnecting stream")
                releasePlayerInternal()
                hasRenderedFrameInSession = false
                shouldResumeOnForeground = false

                _uiState.update {
                    it.copy(
                        port = validation.port.toString(),
                        status = ConnectionStatus.CONNECTING,
                        errorMessage = null,
                        videoWidth = 0,
                        videoHeight = 0,
                        activeSanitizedEndpoint = validation.sanitizedEndpoint,
                    )
                }

                val appContext = getApplication<Application>()
                val loadControl = DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        /* minBufferMs = */ 2_000,
                        /* maxBufferMs = */ 5_000,
                        /* bufferForPlaybackMs = */ 500,
                        /* bufferForPlaybackAfterRebufferMs = */ 1_000,
                    )
                    .build()

                val rtspSource = RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    .setTimeoutMs(RtspConfig.RTSP_TIMEOUT_MS)
                    .createMediaSource(MediaItem.fromUri(validation.rtspUri))

                val exoPlayer = ExoPlayer.Builder(appContext)
                    .setLoadControl(loadControl)
                    .build()
                    .apply {
                        addListener(playerListener)
                        setMediaSource(rtspSource)
                        playWhenReady = true
                        prepare()
                    }

                _player.value = exoPlayer
            }
        }
    }

    fun disconnect() {
        shouldResumeOnForeground = false
        hasRenderedFrameInSession = false
        stopMonitoringLoop("Disconnected")
        releasePlayerInternal()
        val events = eventLogger.record(
            type = MonitoringEventType.CAMERA_STATUS,
            message = "Disconnected by user.",
            timestampMs = System.currentTimeMillis(),
        )
        _uiState.update { state ->
            state.copy(
                status = ConnectionStatus.DISCONNECTED,
                errorMessage = null,
                videoWidth = 0,
                videoHeight = 0,
                activeSanitizedEndpoint = null,
                fluidMonitoringBaselineReady = false,
                eventHistory = events,
            )
        }
    }

    fun onStart() {
        if (shouldResumeOnForeground && _player.value == null) {
            shouldResumeOnForeground = false
            connect()
        }
    }

    fun onStop(isChangingConfigurations: Boolean) {
        if (isChangingConfigurations) {
            return
        }
        val wasActive = _uiState.value.isConnectingOrConnected
        if (wasActive || _player.value != null) {
            shouldResumeOnForeground = wasActive
            hasRenderedFrameInSession = false
            stopMonitoringLoop("App moved to background")
            releasePlayerInternal()
            _uiState.update { state ->
                state.copy(
                    status = ConnectionStatus.DISCONNECTED,
                    videoWidth = 0,
                    videoHeight = 0,
                    fluidMonitoringBaselineReady = false,
                )
            }
        }
    }

    private fun evaluateMonitoringLoop() {
        val state = _uiState.value
        val shouldRun = state.status == ConnectionStatus.CONNECTED &&
            state.savedCalibration.isCalibrated &&
            state.activeTab != MonitorTab.CALIBRATE

        if (!shouldRun) {
            if (monitoringJob != null) {
                monitoringJob?.cancel()
                monitoringJob = null
            }
            return
        }

        if (monitoringJob?.isActive == true) return

        monitoringJob = viewModelScope.launch {
            while (isActive) {
                val frame = frameCaptureHelper.captureFrame(maxWidth = 960)
                if (frame != null) {
                    val now = System.currentTimeMillis()
                    val update = pipelineCoordinator.processFrame(frame, now)

                    var updatedEvents = eventLogger.snapshot()
                    if (update.fluidResult.possibleFluidDetected && update.fluidResult.noticeText != null) {
                        updatedEvents = eventLogger.record(
                            type = MonitoringEventType.POSSIBLE_FLUID,
                            message = update.fluidResult.noticeText,
                            timestampMs = now,
                        )
                    }

                    val warningMessage = update.tracking.recalibrationWarningMessage
                    if (warningMessage != null) {
                        if (warningMessage != lastTrackingWarningRecorded) {
                            lastTrackingWarningRecorded = warningMessage
                            updatedEvents = eventLogger.record(
                                type = MonitoringEventType.TRACKING_WARNING,
                                message = warningMessage,
                                timestampMs = now,
                            )
                        }
                    } else if (
                        update.tracking.baby.status == TrackingStatus.LOCKED &&
                        update.tracking.oximeter.status == TrackingStatus.LOCKED
                    ) {
                        lastTrackingWarningRecorded = null
                    }

                    _uiState.update { current ->
                        current.copy(
                            tracking = update.tracking,
                            ocr = update.ocr,
                            fluidMonitoringBaselineReady = update.fluidResult.isBaselineReady,
                            activeFluidAlertMessage = update.fluidResult.noticeText ?: current.activeFluidAlertMessage,
                            eventHistory = updatedEvents,
                        )
                    }
                }
                delay(MONITOR_POLL_INTERVAL_MS)
            }
        }
    }

    private fun stopMonitoringLoop(reason: String) {
        monitoringJob?.cancel()
        monitoringJob = null
        lastTrackingWarningRecorded = null
        val (pausedTracking, resetOcr) = pipelineCoordinator.onStreamDisconnected(reason)
        _uiState.update { state ->
            state.copy(
                tracking = pausedTracking,
                ocr = resetOcr,
                fluidMonitoringBaselineReady = false,
            )
        }
    }

    private fun releasePlayerInternal() {
        _player.value?.let { existing ->
            existing.removeListener(playerListener)
            existing.stop()
            existing.release()
        }
        _player.value = null
    }

    private fun hasLocalOrInternetNetwork(): Boolean {
        val cm = getApplication<Application>()
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun onCleared() {
        shouldResumeOnForeground = false
        monitoringJob?.cancel()
        monitoringJob = null
        releasePlayerInternal()
        frameCaptureHelper.release()
        pipelineCoordinator.close()
        _uiState.update { it.copy(password = "") }
        super.onCleared()
    }

    companion object {
        private const val MONITOR_POLL_INTERVAL_MS = 850L
    }
}
