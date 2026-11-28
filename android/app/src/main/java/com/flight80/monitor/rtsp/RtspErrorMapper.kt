package com.flight80.monitor.rtsp

import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

object RtspErrorMapper {

    @OptIn(UnstableApi::class)
    fun map(error: PlaybackException): String {
        val causes = generateSequence<Throwable>(error) { it.cause }.toList()
        val combinedMessage = causes
            .mapNotNull { it.message }
            .joinToString(" | ") { CredentialRedactor.redact(it) }

        return when {
            causes.any { it is UnknownHostException } ->
                "Unable to resolve camera address. Verify the IP address and local Wi-Fi connection."

            causes.any { it is NoRouteToHostException } ->
                "Camera is unreachable on the local network. Confirm your phone and Imou camera are on the same Wi-Fi subnet."

            causes.any { it is ConnectException } ->
                "Connection refused by camera. Verify the IP address, RTSP port (default 554), and that RTSP is enabled on the Imou camera."

            causes.any { it is SocketTimeoutException } ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "Connection timed out waiting for the camera RTSP stream. Check Wi-Fi signal strength and port 554."

            combinedMessage.contains("401") || combinedMessage.contains("Unauthorized", ignoreCase = true) ->
                "RTSP authentication failed (401). Check your camera username and password or device safety code."

            combinedMessage.contains("403") || combinedMessage.contains("Forbidden", ignoreCase = true) ->
                "Camera rejected the RTSP request (403 Forbidden). Verify camera user permissions."

            combinedMessage.contains("404") || combinedMessage.contains("454") ->
                "RTSP stream path not found on camera (/cam/realmonitor?channel=1&subtype=0 or subtype=1)."

            causes.any { it is MediaCodecRenderer.DecoderInitializationException } ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ->
                "Video decoder could not initialize for this camera stream. Ensure the selected stream uses H.264 or H.265."

            causes.any { it is ParserException } ->
                "Camera sent an unsupported RTSP/SDP track format. Media3 RTSP supports H.264/H.265 video and AAC/AC3/G.711 audio."

            causes.any { it is RtspMediaSource.RtspPlaybackException } -> {
                val rtspMsg = causes
                    .filterIsInstance<RtspMediaSource.RtspPlaybackException>()
                    .firstOrNull()
                    ?.message
                    ?.let { CredentialRedactor.redact(it) }
                    ?.takeIf { it.isNotBlank() }
                if (rtspMsg != null) {
                    "RTSP stream error: $rtspMsg"
                } else {
                    "RTSP handshake failed. Check camera address, port 554, and credentials."
                }
            }

            else -> {
                val safeDetail = CredentialRedactor.redact(error.cause?.message ?: error.message)
                if (safeDetail.isNotBlank()) {
                    "Unable to play RTSP stream: $safeDetail"
                } else {
                    "Unable to play RTSP stream (code ${error.errorCode})."
                }
            }
        }
    }
}
