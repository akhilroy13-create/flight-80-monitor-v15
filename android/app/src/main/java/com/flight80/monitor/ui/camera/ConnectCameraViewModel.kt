package com.flight80.monitor.ui.camera

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.lifecycle.AndroidViewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import com.flight80.monitor.rtsp.CameraStream
import com.flight80.monitor.rtsp.RtspConfig
import com.flight80.monitor.rtsp.RtspErrorMapper
import com.flight80.monitor.rtsp.RtspUrlBuilder
import com.flight80.monitor.rtsp.RtspValidationResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class ConnectCameraViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val _player = MutableStateFlow<ExoPlayer?>(null)
    val player: StateFlow<ExoPlayer?> = _player.asStateFlow()

    private var shouldResumeOnForeground = false
    private var hasRenderedFrameInSession = false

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
                }

                Player.STATE_ENDED -> {
                    shouldResumeOnForeground = false
                    releasePlayerInternal()
                    _uiState.update { state ->
                        state.copy(
                            status = ConnectionStatus.ERROR,
                            errorMessage = "Camera closed the RTSP stream. Tap Connect to retry.",
                            videoWidth = 0,
                            videoHeight = 0,
                        )
                    }
                }

                Player.STATE_IDLE -> Unit
            }
        }

        override fun onRenderedFirstFrame() {
            hasRenderedFrameInSession = true
            _uiState.update { state ->
                state.copy(
                    status = ConnectionStatus.CONNECTED,
                    errorMessage = null,
                )
            }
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
            releasePlayerInternal()
            _uiState.update { state ->
                state.copy(
                    status = ConnectionStatus.ERROR,
                    errorMessage = friendlyMessage,
                    videoWidth = 0,
                    videoHeight = 0,
                )
            }
        }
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
        releasePlayerInternal()
        _uiState.update { state ->
            state.copy(
                status = ConnectionStatus.DISCONNECTED,
                errorMessage = null,
                videoWidth = 0,
                videoHeight = 0,
                activeSanitizedEndpoint = null,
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
            releasePlayerInternal()
            _uiState.update { state ->
                state.copy(
                    status = ConnectionStatus.DISCONNECTED,
                    videoWidth = 0,
                    videoHeight = 0,
                )
            }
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
        releasePlayerInternal()
        _uiState.update { it.copy(password = "") }
        super.onCleared()
    }
}
