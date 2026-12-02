package com.flight80.monitor.alerts

import com.flight80.monitor.vision.ocr.MetricReadingState
import com.flight80.monitor.vision.ocr.OcrValidationStatus

enum class AlertPriority(val label: String, val rank: Int) {
    LOW("Low", 1),
    WARNING("Warning", 2),
    HIGH("High", 3),
    CRITICAL("Critical", 4),
}

enum class AlertCategory(
    val defaultTitle: String,
    val defaultPriority: AlertPriority,
) {
    SPO2_WARNING(
        defaultTitle = "SpO2 Below Warning Threshold",
        defaultPriority = AlertPriority.WARNING,
    ),
    SPO2_HIGH_PRIORITY(
        defaultTitle = "SpO2 Below High-Priority Threshold",
        defaultPriority = AlertPriority.HIGH,
    ),
    SPO2_VERY_HIGH_PRIORITY(
        defaultTitle = "SpO2 Below Very-High-Priority Threshold",
        defaultPriority = AlertPriority.CRITICAL,
    ),
    PULSE_LOW(
        defaultTitle = "Pulse Rate Below Configured Threshold",
        defaultPriority = AlertPriority.HIGH,
    ),
    PULSE_HIGH(
        defaultTitle = "Pulse Rate Above Configured Threshold",
        defaultPriority = AlertPriority.HIGH,
    ),
    POSSIBLE_VISUAL_FLUID_CHANGE(
        defaultTitle = "Possible visual fluid-change event – please check the baby.",
        defaultPriority = AlertPriority.HIGH,
    ),
    CAMERA_DISCONNECTED(
        defaultTitle = "Camera Stream Disconnected",
        defaultPriority = AlertPriority.WARNING,
    ),
    OXIMETER_DATA_UNAVAILABLE(
        defaultTitle = "Oximeter Data Unavailable",
        defaultPriority = AlertPriority.WARNING,
    ),
    MONITORING_DEVICE_OFFLINE(
        defaultTitle = "Monitoring Tablet Potentially Offline",
        defaultPriority = AlertPriority.HIGH,
    ),
    MONITORING_PROCESSING_FAILURE(
        defaultTitle = "Monitoring Pipeline Failure",
        defaultPriority = AlertPriority.WARNING,
    ),
}

/**
 * Parent-configured thresholds based on clinician instructions.
 * Numeric vital thresholds default to null (disabled) so no arbitrary medical values are invented.
 */
data class AlertThresholds(
    val spo2WarningBelow: Int? = null,
    val spo2HighPriorityBelow: Int? = null,
    val spo2VeryHighPriorityBelow: Int? = null,
    val pulseLowBelow: Int? = null,
    val pulseHighAbove: Int? = null,
    val repeatAlertIntervalSec: Int = DEFAULT_REPEAT_INTERVAL_SEC,
    val ocrStaleTimeoutMs: Long = DEFAULT_OCR_STALE_TIMEOUT_MS,
    val soundEnabled: Boolean = true,
    val vibrationEnabled: Boolean = true,
) {
    fun hasAnyVitalThresholdConfigured(): Boolean =
        spo2WarningBelow != null ||
            spo2HighPriorityBelow != null ||
            spo2VeryHighPriorityBelow != null ||
            pulseLowBelow != null ||
            pulseHighAbove != null

    fun validate(): String? {
        val spo2Values = listOfNotNull(spo2WarningBelow, spo2HighPriorityBelow, spo2VeryHighPriorityBelow)
        if (spo2Values.any { it !in 1..100 }) {
            return "SpO2 thresholds must be between 1% and 100%."
        }
        if (spo2WarningBelow != null && spo2HighPriorityBelow != null && spo2HighPriorityBelow >= spo2WarningBelow) {
            return "High-priority SpO2 threshold must be lower than Warning SpO2 threshold."
        }
        if (spo2HighPriorityBelow != null && spo2VeryHighPriorityBelow != null && spo2VeryHighPriorityBelow >= spo2HighPriorityBelow) {
            return "Very-high-priority SpO2 threshold must be lower than High-priority SpO2 threshold."
        }
        if (spo2WarningBelow != null && spo2VeryHighPriorityBelow != null && spo2VeryHighPriorityBelow >= spo2WarningBelow) {
            return "Very-high-priority SpO2 threshold must be lower than Warning SpO2 threshold."
        }
        if (pulseLowBelow != null && pulseLowBelow !in 1..299) {
            return "Low pulse threshold must be between 1 and 299 bpm."
        }
        if (pulseHighAbove != null && pulseHighAbove !in 20..350) {
            return "High pulse threshold must be between 20 and 350 bpm."
        }
        if (pulseLowBelow != null && pulseHighAbove != null && pulseLowBelow >= pulseHighAbove) {
            return "Low pulse threshold must be strictly lower than High pulse threshold."
        }
        if (repeatAlertIntervalSec !in 15..3600) {
            return "Repeat alert interval must be between 15 and 3600 seconds."
        }
        return null
    }

    companion object {
        const val DEFAULT_REPEAT_INTERVAL_SEC = 60
        const val DEFAULT_OCR_STALE_TIMEOUT_MS = 12_000L
    }
}

enum class SyncStatus(val label: String) {
    PENDING("Pending sync"),
    SYNCED_ALERT_ONLY("Saved in DB (push pending)"),
    PARTIAL_DELIVERY("Saved in DB (partial push; retrying)"),
    AUTH_BLOCKED("Paused (sign-in / permission required)"),
    COMPLETED("Synced"),
    FAILED("Sync failed (retrying)"),
}

enum class NotificationDeliveryState(val label: String) {
    PENDING("Pending push"),
    SENT("Delivered"),
    PARTIAL("Partially delivered"),
    FAILED("Push failed"),
    NO_RECIPIENTS("No parent devices registered"),
    NOT_CONFIGURED("Relay URL not configured"),
}

enum class RecipientDeliveryStatus(val label: String) {
    PENDING("Pending"),
    SENT("Delivered"),
    RETRYABLE_FAILURE("Retryable failure"),
    PERMANENT_FAILURE("Permanent failure (token pruned)"),
}

data class RecipientDeliverySummary(
    val recipientKey: String,
    val uid: String,
    val deviceId: String,
    val memberLabel: String,
    val status: RecipientDeliveryStatus,
    val attemptCount: Int = 0,
    val lastHttpCode: Int = 0,
    val lastError: String = "",
)

data class AlertAckEntry(
    val ackId: String,
    val uid: String,
    val displayName: String,
    val acknowledgedAtEpochMs: Long,
)

data class SharedAlertRecord(
    val eventId: String,
    val familyId: String,
    val deviceId: String,
    val deviceOwnerUid: String,
    val category: AlertCategory,
    val priority: AlertPriority,
    val title: String,
    val description: String,
    val createdAtEpochMs: Long,
    val sourceTimestampEpochMs: Long,
    val syncStatus: SyncStatus = SyncStatus.PENDING,
    val notificationDeliveryState: NotificationDeliveryState = NotificationDeliveryState.PENDING,
    val notificationDetail: String = "",
    val retryCount: Int = 0,
    val lastSyncError: String? = null,
    val acknowledged: Boolean = false,
    val acknowledgedByUid: String? = null,
    val acknowledgedByName: String? = null,
    val acknowledgedAtEpochMs: Long? = null,
    val ackHistory: List<AlertAckEntry> = emptyList(),
    val dbSynced: Boolean = false,
    val recipientDeliveries: List<RecipientDeliverySummary> = emptyList(),
)

/**
 * Prevents stale, partial, or unconfirmed OCR readings from triggering vital-sign alerts.
 * For example, partial digits like "2%" that haven't passed multi-frame validation or readings
 * whose timestamp is stale never produce SpO2/Pulse threshold alerts.
 */
object OcrReadingSafetyCheck {
    fun extractFreshValidatedValue(
        metric: MetricReadingState,
        nowEpochMs: Long,
        staleTimeoutMs: Long,
        expectedRange: IntRange,
    ): Int? {
        if (metric.validationStatus != OcrValidationStatus.VALIDATED) {
            return null
        }
        val value = metric.validatedValue ?: return null
        if (value !in expectedRange) {
            return null
        }
        if (metric.updatedAtEpochMs <= 0L) {
            return null
        }
        val ageMs = nowEpochMs - metric.updatedAtEpochMs
        if (ageMs < 0L || ageMs > staleTimeoutMs) {
            return null
        }
        return value
    }
}
