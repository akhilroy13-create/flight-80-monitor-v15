package com.flight80.monitor.data.remote

import com.flight80.monitor.alerts.NotificationDeliveryState
import com.flight80.monitor.auth.InvitationSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

sealed interface RelayResponse<out T> {
    data class Success<T>(val data: T) : RelayResponse<T>
    data class Error(val message: String, val httpOrRelayStatus: Int = 500) : RelayResponse<Nothing>
}

data class RelaySendAlertOutcome(
    val deliveryState: NotificationDeliveryState,
    val deliveredCount: Int,
    val failedCount: Int,
    val detail: String,
    val retryableFailureCount: Int = 0,
    val permanentFailureCount: Int = 0,
)

/**
 * Pure-Kotlin JSON encoding/decoding utilities for Google Apps Script relay payloads so all JSON
 * parsing and validation logic can be unit-tested on the JVM without Android framework mocks.
 */
object RelayJsonCodec {
    fun escape(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    fun encodeObject(fields: Map<String, Any?>): String = buildString {
        append('{')
        var first = true
        for ((k, v) in fields) {
            if (!first) append(',')
            first = false
            append('"').append(escape(k)).append("\":")
            when (v) {
                null -> append("null")
                is Boolean -> append(v.toString())
                is Number -> append(v.toString())
                else -> append('"').append(escape(v.toString())).append('"')
            }
        }
        append('}')
    }

    fun parseFlatJsonObject(raw: String): Map<String, String?> {
        val text = raw.trim()
        if (!text.startsWith("{") || !text.endsWith("}")) return emptyMap()
        val result = linkedMapOf<String, String?>()
        var index = 1
        val n = text.length - 1

        fun skipWhitespace() {
            while (index < n && text[index].isWhitespace()) index++
        }

        fun readQuotedString(): String? {
            if (index >= n || text[index] != '"') return null
            index++
            val sb = StringBuilder()
            while (index < n) {
                val ch = text[index++]
                if (ch == '"') return sb.toString()
                if (ch == '\\' && index < n) {
                    val esc = text[index++]
                    when (esc) {
                        '"', '\\', '/' -> sb.append(esc)
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> if (index + 4 <= n) {
                            val hex = text.substring(index, index + 4)
                            hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                            index += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(ch)
                }
            }
            return null
        }

        while (index < n) {
            skipWhitespace()
            if (index >= n) break
            if (text[index] == ',') {
                index++
                continue
            }
            val key = readQuotedString() ?: break
            skipWhitespace()
            if (index >= n || text[index] != ':') break
            index++
            skipWhitespace()
            if (index >= n) break

            val value: String? = when (text[index]) {
                '"' -> readQuotedString()
                '{', '[' -> {
                    val start = index
                    var depth = 0
                    var inQuotes = false
                    while (index < n) {
                        val c = text[index++]
                        if (c == '"' && text.getOrNull(index - 2) != '\\') inQuotes = !inQuotes
                        if (!inQuotes) {
                            if (c == '{' || c == '[') depth++
                            else if (c == '}' || c == ']') {
                                depth--
                                if (depth == 0) break
                            }
                        }
                    }
                    text.substring(start, index)
                }
                else -> {
                    val start = index
                    while (index < n && text[index] != ',') index++
                    val token = text.substring(start, index).trim()
                    if (token == "null") null else token
                }
            }
            result[key] = value
        }
        return result
    }
}

/**
 * HTTPS client for the trusted Google Apps Script relay.
 * Validates HTTPS endpoints, avoids leaking credentials on redirects, and handles Apps Script's
 * 302 ContentService redirect safely.
 */
class RelayClient {

    fun validateRelayUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return "Trusted Relay URL is not configured."
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return "Relay URL is malformed."
        if (!uri.scheme.equals("https", ignoreCase = true)) {
            return "Relay URL must use HTTPS."
        }
        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) return "Relay URL must include a host."
        return null
    }

    suspend fun healthCheck(relayUrl: String): RelayResponse<String> {
        val payload = RelayJsonCodec.encodeObject(mapOf("action" to "healthCheck"))
        return postAndParse(relayUrl, payload) { map ->
            val projectId = map["projectId"] ?: "flight80monitor"
            "Relay reachable (project: $projectId)"
        }
    }

    suspend fun sendAlertNotification(
        relayUrl: String,
        idToken: String,
        familyId: String,
        eventId: String,
        deviceId: String,
    ): RelayResponse<RelaySendAlertOutcome> {
        val payload = RelayJsonCodec.encodeObject(
            mapOf(
                "action" to "sendAlertNotification",
                "idToken" to idToken,
                "familyId" to familyId,
                "eventId" to eventId,
                "deviceId" to deviceId,
            ),
        )
        return postAndParse(relayUrl, payload) { map ->
            val delivered = map["deliveredCount"]?.toIntOrNull() ?: 0
            val failed = map["failedCount"]?.toIntOrNull() ?: 0
            val retryable = map["retryableFailureCount"]?.toIntOrNull()
            val permanent = map["permanentFailureCount"]?.toIntOrNull() ?: 0
            val detail = map["detail"] ?: map["state"] ?: "Processed"
            val state = when (map["state"] ?: detail) {
                "SENT" -> NotificationDeliveryState.SENT
                "PARTIAL" -> NotificationDeliveryState.PARTIAL
                "NO_RECIPIENTS" -> NotificationDeliveryState.NO_RECIPIENTS
                "FAILED" -> NotificationDeliveryState.FAILED
                else -> if (delivered > 0) NotificationDeliveryState.SENT else NotificationDeliveryState.NO_RECIPIENTS
            }
            val effectiveRetryable = retryable ?: when (state) {
                NotificationDeliveryState.PARTIAL, NotificationDeliveryState.FAILED ->
                    (failed - permanent).coerceAtLeast(0)
                else -> 0
            }
            RelaySendAlertOutcome(
                deliveryState = state,
                deliveredCount = delivered,
                failedCount = failed,
                detail = detail,
                retryableFailureCount = effectiveRetryable,
                permanentFailureCount = permanent,
            )
        }
    }

    suspend fun generateInvitation(
        relayUrl: String,
        idToken: String,
        familyId: String,
        ttlMs: Long = 15 * 60 * 1000L,
    ): RelayResponse<InvitationSummary> {
        val payload = RelayJsonCodec.encodeObject(
            mapOf(
                "action" to "generateInvitation",
                "idToken" to idToken,
                "familyId" to familyId,
                "ttlMs" to ttlMs,
            ),
        )
        return postAndParse(relayUrl, payload) { map ->
            InvitationSummary(
                code = map["inviteCode"].orEmpty(),
                familyId = map["familyId"] ?: familyId,
                familyName = map["familyName"] ?: "Flight-80 Family",
                expiresAtEpochMs = map["expiresAtEpochMs"]?.toLongOrNull() ?: 0L,
            )
        }
    }

    suspend fun redeemInvitation(
        relayUrl: String,
        idToken: String,
        inviteCode: String,
        displayName: String,
    ): RelayResponse<Pair<String, String>> {
        val payload = RelayJsonCodec.encodeObject(
            mapOf(
                "action" to "redeemInvitation",
                "idToken" to idToken,
                "inviteCode" to inviteCode,
                "displayName" to displayName,
            ),
        )
        return postAndParse(relayUrl, payload) { map ->
            val familyId = map["familyId"].orEmpty()
            val familyName = map["familyName"] ?: "Flight-80 Family"
            familyId to familyName
        }
    }

    suspend fun registerMonitorDevice(
        relayUrl: String,
        idToken: String,
        familyId: String,
        deviceId: String,
        deviceName: String,
        replaceExisting: Boolean,
    ): RelayResponse<Unit> {
        val payload = RelayJsonCodec.encodeObject(
            mapOf(
                "action" to "registerMonitorDevice",
                "idToken" to idToken,
                "familyId" to familyId,
                "deviceId" to deviceId,
                "deviceName" to deviceName,
                "replaceExisting" to replaceExisting,
            ),
        )
        return postAndParse(relayUrl, payload) { Unit }
    }

    private suspend fun <T> postAndParse(
        relayUrl: String,
        jsonBody: String,
        mapper: (Map<String, String?>) -> T,
    ): RelayResponse<T> = withContext(Dispatchers.IO) {
        val urlError = validateRelayUrl(relayUrl)
        if (urlError != null) {
            return@withContext RelayResponse.Error(urlError, 400)
        }

        try {
            val rawResponse = executeAppsScriptPost(relayUrl.trim(), jsonBody)
            val map = RelayJsonCodec.parseFlatJsonObject(rawResponse)
            if (map.isEmpty()) {
                return@withContext RelayResponse.Error(
                    "Relay returned an unexpected non-JSON response. Verify Web App permissions ('Anyone') and deployment URL.",
                    502,
                )
            }
            val ok = map["ok"] == "true"
            val status = map["status"]?.toIntOrNull() ?: if (ok) 200 else 500
            if (!ok) {
                return@withContext RelayResponse.Error(
                    map["error"] ?: "Relay request failed ($status).",
                    status,
                )
            }
            RelayResponse.Success(mapper(map))
        } catch (err: Exception) {
            RelayResponse.Error(
                err.message ?: "Unable to reach Apps Script relay.",
                503,
            )
        }
    }

    private fun executeAppsScriptPost(urlString: String, jsonBody: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            instanceFollowRedirects = false
            connectTimeout = 12_000
            readTimeout = 20_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
        }

        val responseCode: Int
        val location: String?
        val directBody: String
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(jsonBody)
            }
            responseCode = conn.responseCode
            location = conn.getHeaderField("Location")
            val stream = if (responseCode in 200..299) conn.inputStream else conn.errorStream
            directBody = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
        } finally {
            conn.disconnect()
        }

        if (responseCode in setOf(301, 302, 303, 307, 308) && !location.isNullOrBlank()) {
            val redirectUri = URI(location)
            val host = redirectUri.host?.lowercase().orEmpty()
            require(redirectUri.scheme.equals("https", ignoreCase = true)) {
                "Blocked non-HTTPS relay redirect."
            }
            require(host.endsWith("google.com") || host.endsWith("googleusercontent.com")) {
                "Blocked unexpected relay redirect host: $host"
            }
            val getConn = (URL(location).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 12_000
                readTimeout = 20_000
                setRequestProperty("Accept", "application/json")
            }
            return try {
                val getCode = getConn.responseCode
                val getStream = if (getCode in 200..299) getConn.inputStream else getConn.errorStream
                getStream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
            } finally {
                getConn.disconnect()
            }
        }

        return directBody
    }
}
