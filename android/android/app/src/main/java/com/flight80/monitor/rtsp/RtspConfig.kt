package com.flight80.monitor.rtsp

enum class CameraStream(
    val label: String,
    val subtype: Int,
    val path: String,
) {
    MAIN_STREAM(
        label = "Main Stream",
        subtype = 0,
        path = "/cam/realmonitor?channel=1&subtype=0",
    ),
    SUBSTREAM(
        label = "Substream",
        subtype = 1,
        path = "/cam/realmonitor?channel=1&subtype=1",
    ),
}

object RtspConfig {
    const val DEFAULT_RTSP_PORT = 554
    const val IMOU_MAIN_STREAM_PATH = "/cam/realmonitor?channel=1&subtype=0"
    const val IMOU_SUBSTREAM_PATH = "/cam/realmonitor?channel=1&subtype=1"
    const val RTSP_TIMEOUT_MS = 12_000L
    val DEFAULT_STREAM = CameraStream.SUBSTREAM
}

sealed interface RtspValidationResult {
    data class Valid(
        val rtspUri: String,
        val sanitizedEndpoint: String,
        val port: Int,
        val stream: CameraStream,
    ) : RtspValidationResult

    data class Invalid(
        val message: String,
    ) : RtspValidationResult
}

object RtspUrlBuilder {

    private val ipv4Regex = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
    private val hostnameRegex = Regex("""^[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(\.[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*$""")

    fun build(
        rawIpOrHost: String,
        rawPort: String,
        username: String,
        password: String,
        stream: CameraStream = RtspConfig.DEFAULT_STREAM,
    ): RtspValidationResult {
        val host = rawIpOrHost.trim()
        if (host.isEmpty()) {
            return RtspValidationResult.Invalid("Enter the camera IP address on your local Wi-Fi network.")
        }

        if (host.contains("://") || host.contains("/") || host.contains("@") || host.contains("?") || host.contains("#") || host.any { it.isWhitespace() }) {
            return RtspValidationResult.Invalid("Enter only the camera IP address or hostname (for example, 192.168.1.100).")
        }

        if (!isValidHost(host)) {
            return RtspValidationResult.Invalid("Invalid camera IP address or hostname.")
        }

        val portText = rawPort.trim().ifEmpty { RtspConfig.DEFAULT_RTSP_PORT.toString() }
        val port = portText.toIntOrNull()
        if (port == null || port !in 1..65535) {
            return RtspValidationResult.Invalid("RTSP port must be a number between 1 and 65535 (default 554).")
        }

        val trimmedUser = username.trim()
        if (trimmedUser.isEmpty() && password.isNotEmpty()) {
            return RtspValidationResult.Invalid("Enter a username along with the password.")
        }

        val formattedHost = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
        val streamPath = stream.path
        val sanitizedEndpoint = "rtsp://$formattedHost:$port$streamPath"

        val authority = if (trimmedUser.isNotEmpty()) {
            val encodedUser = encodeUserInfoSegment(trimmedUser)
            val userInfo = if (password.isNotEmpty()) {
                "$encodedUser:${encodeUserInfoSegment(password)}"
            } else {
                encodedUser
            }
            "$userInfo@$formattedHost:$port"
        } else {
            "$formattedHost:$port"
        }

        return RtspValidationResult.Valid(
            rtspUri = "rtsp://$authority$streamPath",
            sanitizedEndpoint = sanitizedEndpoint,
            port = port,
            stream = stream,
        )
    }

    fun buildSanitizedDisplayUrl(
        rawIpOrHost: String,
        rawPort: String,
        stream: CameraStream = RtspConfig.DEFAULT_STREAM,
    ): String {
        val host = rawIpOrHost.trim().ifEmpty { "<camera-ip>" }
        val port = rawPort.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: RtspConfig.DEFAULT_RTSP_PORT
        return "rtsp://$host:$port${stream.path}"
    }

    private fun isValidHost(host: String): Boolean {
        val ipv4Match = ipv4Regex.matchEntire(host)
        if (ipv4Match != null) {
            return ipv4Match.groupValues.drop(1).all { octet ->
                val value = octet.toIntOrNull()
                value != null && value in 0..255
            }
        }
        return hostnameRegex.matches(host)
    }

    /**
     * Percent-encodes RFC 3986 userinfo characters so passwords containing '@', ':', '/', '#', or '%'
     * do not break RTSP URI authority parsing.
     */
    internal fun encodeUserInfoSegment(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val isUnreserved =
                (c in 'a'.code..'z'.code) ||
                    (c in 'A'.code..'Z'.code) ||
                    (c in '0'.code..'9'.code) ||
                    c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            if (isUnreserved) {
                out.append(c.toChar())
            } else {
                out.append('%')
                out.append("0123456789ABCDEF"[c ushr 4])
                out.append("0123456789ABCDEF"[c and 0x0F])
            }
        }
        return out.toString()
    }
}

object CredentialRedactor {
    private val rtspCredentialRegex = Regex("""(rtsp://)([^/\s@]+)@""", RegexOption.IGNORE_CASE)

    fun redact(text: String?): String {
        if (text.isNullOrBlank()) return ""
        return rtspCredentialRegex.replace(text, "$1***@")
    }
}
