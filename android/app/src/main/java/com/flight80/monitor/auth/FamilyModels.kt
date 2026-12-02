package com.flight80.monitor.auth

import java.security.MessageDigest

enum class UserRole(val wireValue: String, val label: String) {
    PARENT("parent", "Parent"),
    MONITOR_DEVICE("monitor_device", "Monitoring Device"),
    ;

    companion object {
        fun fromWire(value: String?): UserRole =
            entries.firstOrNull { it.wireValue == value } ?: PARENT
    }
}

enum class DeviceRole(val wireValue: String, val label: String) {
    MONITOR_TABLET("monitor_tablet", "Primary Monitoring Tablet"),
    PARENT_PHONE("parent_phone", "Parent Phone"),
    ;

    companion object {
        fun fromWire(value: String?): DeviceRole =
            entries.firstOrNull { it.wireValue == value } ?: PARENT_PHONE
    }
}

data class AuthSession(
    val uid: String,
    val email: String,
    val displayName: String,
)

data class FamilySummary(
    val familyId: String,
    val familyName: String,
    val createdByUid: String,
    val createdAtEpochMs: Long,
    val maxParents: Int = 2,
    val maxMonitorDevices: Int = 1,
)

data class FamilyMember(
    val uid: String,
    val email: String,
    val displayName: String,
    val role: UserRole,
    val joinedAtEpochMs: Long,
)

data class DeviceRegistration(
    val deviceId: String,
    val ownerUid: String,
    val deviceName: String,
    val deviceRole: DeviceRole,
    val registeredAtEpochMs: Long,
    val active: Boolean,
)

data class DeviceHeartbeat(
    val deviceId: String,
    val ownerUid: String,
    val lastSeenEpochMs: Long,
    val appVersion: String,
    val monitoringStatus: String,
    val cameraConnectionState: String,
    val lastValidOcrTimestampMs: Long,
    val pendingSyncCount: Int,
    val connectivityStatus: String,
)

enum class MonitoringDeviceHealth(val label: String) {
    UNPAIRED("No monitoring tablet registered"),
    ACTIVE("Online & active"),
    POTENTIALLY_STALE("Potentially stale (missed recent heartbeat)"),
    OFFLINE("Offline / heartbeat expired"),
}

data class HealthEvaluation(
    val health: MonitoringDeviceHealth,
    val ageMs: Long?,
    val detail: String,
)

/**
 * Evaluates tablet heartbeat freshness without falsely reporting offline on a single missed beat.
 */
object MonitoringHealthEvaluator {
    const val DEFAULT_ACTIVE_WINDOW_MS = 120_000L
    const val DEFAULT_STALE_WINDOW_MS = 300_000L

    fun evaluate(
        heartbeat: DeviceHeartbeat?,
        nowEpochMs: Long,
        activeWindowMs: Long = DEFAULT_ACTIVE_WINDOW_MS,
        staleWindowMs: Long = DEFAULT_STALE_WINDOW_MS,
    ): HealthEvaluation {
        if (heartbeat == null || heartbeat.lastSeenEpochMs <= 0L) {
            return HealthEvaluation(
                health = MonitoringDeviceHealth.UNPAIRED,
                ageMs = null,
                detail = "No tablet heartbeat has been received yet.",
            )
        }
        val ageMs = (nowEpochMs - heartbeat.lastSeenEpochMs).coerceAtLeast(0L)
        return when {
            ageMs <= activeWindowMs -> HealthEvaluation(
                health = MonitoringDeviceHealth.ACTIVE,
                ageMs = ageMs,
                detail = "Last heartbeat ${ageMs / 1000}s ago (${heartbeat.monitoringStatus}).",
            )
            ageMs <= staleWindowMs -> HealthEvaluation(
                health = MonitoringDeviceHealth.POTENTIALLY_STALE,
                ageMs = ageMs,
                detail = "Last heartbeat ${ageMs / 1000}s ago — potentially stale or delayed on network.",
            )
            else -> HealthEvaluation(
                health = MonitoringDeviceHealth.OFFLINE,
                ageMs = ageMs,
                detail = "No heartbeat for ${ageMs / 60_000} min. Check tablet power and Wi-Fi.",
            )
        }
    }
}

data class InvitationSummary(
    val code: String,
    val familyId: String,
    val familyName: String,
    val expiresAtEpochMs: Long,
)

object AuthAndInviteValidator {
    private val emailRegex = Regex("""^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$""")

    fun validateEmail(email: String): String? {
        val trimmed = email.trim()
        if (trimmed.isEmpty()) return "Email address is required."
        if (!emailRegex.matches(trimmed)) return "Enter a valid email address."
        return null
    }

    fun validatePassword(password: String): String? {
        if (password.length < 8) return "Password must be at least 8 characters."
        return null
    }

    fun validateFamilyName(name: String): String? {
        val trimmed = name.trim()
        if (trimmed.length < 2 || trimmed.length > 64) {
            return "Family name must be 2 to 64 characters."
        }
        return null
    }

    fun normalizeInviteCode(raw: String): String =
        raw.trim().uppercase().replace(Regex("""[^A-Z0-9]"""), "")

    fun validateDeviceRegistrationRelayRequirement(deviceRole: DeviceRole, relayUrl: String): String? {
        if (deviceRole == DeviceRole.MONITOR_TABLET && relayUrl.isBlank()) {
            return "Configure the Apps Script Relay URL in Settings before registering or replacing the primary monitoring tablet. Secure single-tablet registration requires the trusted relay."
        }
        return null
    }

    fun sha256Hex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

/**
 * Pure-Kotlin client-side and test helper for invitation expiry & brute-force attempt limiting.
 */
class InviteAttemptLimiter(
    private val maxAttempts: Int = 5,
    private val windowMs: Long = 15 * 60 * 1000L,
    private val lockoutMs: Long = 15 * 60 * 1000L,
) {
    private var failedCount = 0
    private var windowStartedAtMs = 0L
    private var lockedUntilMs = 0L

    fun isLocked(nowEpochMs: Long): Boolean = nowEpochMs < lockedUntilMs

    fun remainingLockoutSeconds(nowEpochMs: Long): Long =
        ((lockedUntilMs - nowEpochMs).coerceAtLeast(0L) + 999L) / 1000L

    fun recordFailure(nowEpochMs: Long) {
        if (nowEpochMs - windowStartedAtMs > windowMs) {
            failedCount = 1
            windowStartedAtMs = nowEpochMs
        } else {
            failedCount++
        }
        if (failedCount >= maxAttempts) {
            lockedUntilMs = nowEpochMs + lockoutMs
        }
    }

    fun reset() {
        failedCount = 0
        windowStartedAtMs = 0L
        lockedUntilMs = 0L
    }
}
