package com.flight80.monitor.notifications

import com.flight80.monitor.alerts.AlertCategory
import com.flight80.monitor.alerts.AlertNotificationGroup
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.alerts.AlertSoundPreferences
import com.flight80.monitor.alerts.NotificationSoundConfig

data class ParsedPushAlert(
    val eventId: String,
    val familyId: String,
    val category: AlertCategory,
    val priority: AlertPriority,
    val title: String,
    val body: String,
    val createdAtEpochMs: Long,
) {
    val notificationGroup: AlertNotificationGroup
        get() = category.notificationGroup
}

/**
 * Pure-Kotlin FCM data payload parser, sensitive-data guard, and Android O+ sound-versioned
 * notification channel selector.
 * Keeps RTSP credentials/passwords strictly excluded from notification rendering.
 */
object NotificationPayloadParser {
    private val credentialLeakPattern = Regex("""rtsp://[^@\s]+@""", RegexOption.IGNORE_CASE)

    fun parse(data: Map<String, String>): ParsedPushAlert? {
        val eventId = data["eventId"]?.trim().orEmpty()
        val familyId = data["familyId"]?.trim().orEmpty()
        if (eventId.isEmpty() || familyId.isEmpty()) return null

        val category = runCatching {
            AlertCategory.valueOf(data["category"].orEmpty())
        }.getOrDefault(AlertCategory.MONITORING_PROCESSING_FAILURE)

        val priority = runCatching {
            AlertPriority.valueOf(data["priority"].orEmpty())
        }.getOrDefault(category.defaultPriority)

        val rawTitle = data["title"]?.trim().orEmpty().ifBlank { category.defaultTitle }
        val rawBody = data["body"]?.trim().orEmpty()
            .ifBlank { "Open Flight-80 Monitor to review alert details and check the baby." }

        val safeTitle = redactSensitive(rawTitle).take(120)
        val safeBody = redactSensitive(rawBody).take(240)
        val createdAt = data["createdAtEpochMs"]?.toLongOrNull() ?: System.currentTimeMillis()

        return ParsedPushAlert(
            eventId = eventId,
            familyId = familyId,
            category = category,
            priority = priority,
            title = safeTitle,
            body = safeBody,
            createdAtEpochMs = createdAt,
        )
    }

    /**
     * Builds a deterministic versioned Android NotificationChannel ID reflecting the selected
     * sound preset and vibration preference so user sound changes take real effect on Android 8+
     * despite OS channel immutability.
     */
    fun channelIdFor(
        group: AlertNotificationGroup,
        soundConfig: NotificationSoundConfig,
    ): String {
        val vibFlag = if (soundConfig.vibrationEnabled) "v1" else "v0"
        return "${group.channelPrefix}_${soundConfig.soundPreset.wireKey}_$vibFlag"
    }

    fun channelIdForAlert(
        alert: ParsedPushAlert,
        soundPreferences: AlertSoundPreferences = AlertSoundPreferences(),
    ): String {
        val group = alert.notificationGroup
        return channelIdFor(group, soundPreferences.forGroup(group))
    }

    fun channelIdForPriority(priority: AlertPriority): String = when (priority) {
        AlertPriority.CRITICAL -> CHANNEL_CRITICAL
        AlertPriority.HIGH -> CHANNEL_HIGH_PRIORITY
        AlertPriority.WARNING, AlertPriority.LOW -> CHANNEL_STANDARD
    }

    fun redactSensitive(text: String): String =
        credentialLeakPattern.replace(text, "rtsp://[redacted]@")

    const val CHANNEL_CRITICAL = "flight80_critical_alerts"
    const val CHANNEL_HIGH_PRIORITY = "flight80_high_priority_alerts"
    const val CHANNEL_STANDARD = "flight80_standard_alerts"
}
