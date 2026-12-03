package com.flight80.monitor.alerts

import com.flight80.monitor.vision.ocr.MetricReadingState
import com.flight80.monitor.vision.ocr.OcrValidationStatus

enum class AlertPriority(val label: String, val rank: Int) {
    LOW("Low", 1),
    WARNING("Warning", 2),
    HIGH("High", 3),
    CRITICAL("Critical", 4),
}

enum class AlertClassification(val label: String) {
    PHYSIOLOGICAL("Physiological Alert"),
    VISUAL_OBSERVATION("Visual Observation"),
    TECHNICAL("Technical Notification"),
}

enum class AlertLifecycleState(val label: String) {
    ACTIVE("Active (Unresolved)"),
    ACKNOWLEDGED_UNRESOLVED("Acknowledged Locally (Still Active)"),
    DISMISSED_BANNER("Banner Dismissed (Still Active)"),
    RESOLVED("Resolved"),
}

enum class AlertNotificationGroup(
    val label: String,
    val description: String,
    val channelPrefix: String,
) {
    IMMEDIATE_PHYSIOLOGICAL(
        label = "Immediate Physiological Alerts",
        description = "Urgent validated SpO2 or Pulse immediate threshold breaches.",
        channelPrefix = "flight80_phys_imm",
    ),
    SUSTAINED_SPO2(
        label = "Sustained SpO2 Alerts",
        description = "Duration-based validated SpO2 alerts.",
        channelPrefix = "flight80_sust_spo2",
    ),
    SUSTAINED_PULSE(
        label = "Sustained Pulse Alerts",
        description = "Duration-based validated Pulse alerts.",
        channelPrefix = "flight80_sust_pulse",
    ),
    TECHNICAL(
        label = "Technical / System Notifications",
        description = "Camera disconnects, oximeter unreadable, calibration, and sync notices.",
        channelPrefix = "flight80_tech",
    ),
    VISUAL_MOVEMENT(
        label = "Visual Movement & Fluid Observations",
        description = "Experimental visual baby movement and bedding change observations.",
        channelPrefix = "flight80_visual",
    ),
}

enum class AlertSoundPreset(
    val wireKey: String,
    val label: String,
    val summary: String,
) {
    ALARM_SIREN(
        wireKey = "alarm_siren",
        label = "Continuous Alarm",
        summary = "Device default alarm sound (looping for urgent tablet alerts)",
    ),
    URGENT_RINGTONE(
        wireKey = "urgent_ringtone",
        label = "Urgent Ringtone",
        summary = "Device default ringtone tone",
    ),
    DISTINCT_CHIME(
        wireKey = "distinct_chime",
        label = "Notification Chime",
        summary = "Device default notification tone",
    ),
    TRIPLE_BEEP(
        wireKey = "triple_beep",
        label = "Triple Pulse Tone",
        summary = "Distinct repeated notification beep cadence",
    ),
    SOFT_NOTIFY(
        wireKey = "soft_notify",
        label = "Soft Notice Tone",
        summary = "Single gentle chime for technical or visual notices",
    ),
    SILENT(
        wireKey = "silent",
        label = "Silent (Visual Only)",
        summary = "No audio; visual card/notification only",
    ),
    ;

    companion object {
        fun fromWire(value: String?, fallback: AlertSoundPreset): AlertSoundPreset =
            entries.firstOrNull { it.wireKey == value || it.name == value } ?: fallback
    }
}

data class NotificationSoundConfig(
    val soundPreset: AlertSoundPreset,
    val vibrationEnabled: Boolean = true,
)

data class AlertSoundPreferences(
    val immediatePhysiological: NotificationSoundConfig = NotificationSoundConfig(
        soundPreset = AlertSoundPreset.ALARM_SIREN,
        vibrationEnabled = true,
    ),
    val sustainedSpo2: NotificationSoundConfig = NotificationSoundConfig(
        soundPreset = AlertSoundPreset.TRIPLE_BEEP,
        vibrationEnabled = true,
    ),
    val sustainedPulse: NotificationSoundConfig = NotificationSoundConfig(
        soundPreset = AlertSoundPreset.URGENT_RINGTONE,
        vibrationEnabled = true,
    ),
    val technical: NotificationSoundConfig = NotificationSoundConfig(
        soundPreset = AlertSoundPreset.SOFT_NOTIFY,
        vibrationEnabled = false,
    ),
    val visualMovement: NotificationSoundConfig = NotificationSoundConfig(
        soundPreset = AlertSoundPreset.DISTINCT_CHIME,
        vibrationEnabled = true,
    ),
) {
    fun forGroup(group: AlertNotificationGroup): NotificationSoundConfig = when (group) {
        AlertNotificationGroup.IMMEDIATE_PHYSIOLOGICAL -> immediatePhysiological
        AlertNotificationGroup.SUSTAINED_SPO2 -> sustainedSpo2
        AlertNotificationGroup.SUSTAINED_PULSE -> sustainedPulse
        AlertNotificationGroup.TECHNICAL -> technical
        AlertNotificationGroup.VISUAL_MOVEMENT -> visualMovement
    }

    fun updated(group: AlertNotificationGroup, config: NotificationSoundConfig): AlertSoundPreferences =
        when (group) {
            AlertNotificationGroup.IMMEDIATE_PHYSIOLOGICAL -> copy(immediatePhysiological = config)
            AlertNotificationGroup.SUSTAINED_SPO2 -> copy(sustainedSpo2 = config)
            AlertNotificationGroup.SUSTAINED_PULSE -> copy(sustainedPulse = config)
            AlertNotificationGroup.TECHNICAL -> copy(technical = config)
            AlertNotificationGroup.VISUAL_MOVEMENT -> copy(visualMovement = config)
        }
}

enum class AlertCategory(
    val defaultTitle: String,
    val defaultPriority: AlertPriority,
    val classification: AlertClassification,
    val notificationGroup: AlertNotificationGroup,
) {
    SPO2_WARNING(
        defaultTitle = "SpO2 Below Warning Threshold",
        defaultPriority = AlertPriority.WARNING,
        classification = AlertClassification.PHYSIOLOGICAL,
        notificationGroup = AlertNotificationGroup.IMMEDIATE_PHYSIOLOGICAL,
    ),
    SPO2_HIGH_PRIORITY(
        defaultTitle = "SpO2 Below High-Priority Threshold",
        defaultPriority = AlertPriority.HIGH,
        classification = AlertClassification.PHYSIOLOGICAL,
        notificationGroup = AlertNotificationGroup.IMMEDIATE_PHYSIOLOGICAL,
    ),
    SPO2_VERY_HIGH_PRIORITY(
        defaultTitle = "SpO2 Below Very-High-Priority Threshold",
        defaultPriority = AlertPriority.CRITICAL,
        classification = AlertClassification.PHYSIOLOGICAL,
        notificationGroup = AlertNotificationGroup.IMMEDIATE_PHYSIOLOGICAL,
    ),
    SPO2_SUSTAINED(
        defaultTitle = "Sustained SpO2 Threshold Alert",
        defaultPriority = AlertPriority.HIGH,
        classification = AlertClassification.PHYSIOLOGICAL,
        notificationGroup = AlertNotificationGroup.SUSTAINED_SPO2,
    ),
    PULSE_LOW(
        defaultTitle = "Pulse Rate Below Configured Threshold",
        defaultPriority = AlertPriority.HIGH,
        classification = AlertClassification.PHYSIOLOGICAL,
        notificationGroup = AlertNotificationGroup.IMMEDIATE_PHYSIOLOGICAL,
    ),
    PULSE_HIGH(
        defaultTitle = "Pulse Rate Above Configured Threshold",
        defaultPriority = AlertPriority.HIGH,
        classification = AlertClassification.PHYSIOLOGICAL,
        notificationGroup = AlertNotificationGroup.IMMEDIATE_PHYSIOLOGICAL,
    ),
    PULSE_SUSTAINED(
        defaultTitle = "Sustained Pulse Rate Threshold Alert",
        defaultPriority = AlertPriority.HIGH,
        classification = AlertClassification.PHYSIOLOGICAL,
        notificationGroup = AlertNotificationGroup.SUSTAINED_PULSE,
    ),
    POSSIBLE_VISUAL_FLUID_CHANGE(
        defaultTitle = "Possible visual fluid-change event – please check the baby.",
        defaultPriority = AlertPriority.HIGH,
        classification = AlertClassification.VISUAL_OBSERVATION,
        notificationGroup = AlertNotificationGroup.VISUAL_MOVEMENT,
    ),
    BABY_MOVEMENT_OBSERVED(
        defaultTitle = "Visual Baby Movement Notice (Experimental)",
        defaultPriority = AlertPriority.WARNING,
        classification = AlertClassification.VISUAL_OBSERVATION,
        notificationGroup = AlertNotificationGroup.VISUAL_MOVEMENT,
    ),
    CAMERA_DISCONNECTED(
        defaultTitle = "Camera Stream Disconnected",
        defaultPriority = AlertPriority.WARNING,
        classification = AlertClassification.TECHNICAL,
        notificationGroup = AlertNotificationGroup.TECHNICAL,
    ),
    OXIMETER_DATA_UNAVAILABLE(
        defaultTitle = "Oximeter Display Reading Unavailable",
        defaultPriority = AlertPriority.WARNING,
        classification = AlertClassification.TECHNICAL,
        notificationGroup = AlertNotificationGroup.TECHNICAL,
    ),
    CALIBRATION_INVALID(
        defaultTitle = "Calibration Regions Need Adjustment",
        defaultPriority = AlertPriority.WARNING,
        classification = AlertClassification.TECHNICAL,
        notificationGroup = AlertNotificationGroup.TECHNICAL,
    ),
    MONITORING_DEVICE_OFFLINE(
        defaultTitle = "Monitoring Tablet Potentially Offline",
        defaultPriority = AlertPriority.HIGH,
        classification = AlertClassification.TECHNICAL,
        notificationGroup = AlertNotificationGroup.TECHNICAL,
    ),
    MONITORING_PROCESSING_FAILURE(
        defaultTitle = "Monitoring Pipeline Notice",
        defaultPriority = AlertPriority.WARNING,
        classification = AlertClassification.TECHNICAL,
        notificationGroup = AlertNotificationGroup.TECHNICAL,
    ),
}

enum class MovementSensitivity(val label: String, val multiplier: Float) {
    LOW("Low (only clearer movement)", 1.35f),
    MEDIUM("Balanced", 1.0f),
    HIGH("Sensitive", 0.72f),
    ;

    companion object {
        fun fromWire(value: String?): MovementSensitivity =
            entries.firstOrNull { it.name == value } ?: MEDIUM
    }
}

/**
 * Independent feature switches allowing parents to enable or pause specific subsystems
 * without deleting historical data, losing calibration, or breaking remaining sensors.
 */
data class MonitoringFeatureSettings(
    val babyVisualMovementEnabled: Boolean = true,
    val babyMovementNotificationsEnabled: Boolean = false,
    val movementSensitivity: MovementSensitivity = MovementSensitivity.MEDIUM,
    val spo2MeasurementEnabled: Boolean = true,
    val spo2AlertsEnabled: Boolean = true,
    val pulseMeasurementEnabled: Boolean = true,
    val pulseAlertsEnabled: Boolean = true,
    val experimentalFluidDetectionEnabled: Boolean = true,
    val technicalNotificationsEnabled: Boolean = true,
    val technicalNotificationsAudible: Boolean = false,
    val consecutiveNormalRecoveryFrames: Int = 2,
)

enum class VitalMetric(val label: String, val unit: String) {
    SPO2("SpO2", "%"),
    PULSE("Pulse Rate", "bpm"),
}

enum class ThresholdComparison(val symbol: String, val label: String) {
    BELOW("<", "Below"),
    ABOVE(">", "Above"),
    ;

    fun matches(value: Int, threshold: Int): Boolean = when (this) {
        BELOW -> value < threshold
        ABOVE -> value > threshold
    }

    companion object {
        fun fromWire(value: String?, fallback: ThresholdComparison): ThresholdComparison =
            entries.firstOrNull { it.name == value } ?: fallback
    }
}

enum class DataGapPolicy(val label: String, val summary: String) {
    RESET_TIMER(
        label = "Reset timer on missing/stale data",
        summary = "Strict: timer restarts from zero if OCR is missing, stale, or invalid.",
    ),
    SUSPEND_TIMER(
        label = "Suspend timer briefly across OCR gaps",
        summary = "Pauses elapsed timer during brief OCR gaps (up to max gap) and resets if gap drags on.",
    ),
    ;

    companion object {
        fun fromWire(value: String?): DataGapPolicy =
            entries.firstOrNull { it.name == value } ?: RESET_TIMER
    }
}

enum class RecoveryPolicy(val label: String) {
    IMMEDIATE_CLEAR("Resolve on 1st valid normal reading"),
    CONSECUTIVE_NORMAL("Require consecutive valid normal readings"),
    RECOVERY_DELAY("Require sustained normal duration"),
    ;

    companion object {
        fun fromWire(value: String?): RecoveryPolicy =
            entries.firstOrNull { it.name == value } ?: CONSECUTIVE_NORMAL
    }
}

/**
 * Duration-based threshold rule (separate rules for SpO2 and Pulse).
 * Threshold defaults to null (disabled) so no medical limits are ever invented.
 */
data class SustainedRuleConfig(
    val ruleId: String,
    val metric: VitalMetric,
    val enabled: Boolean = false,
    val comparison: ThresholdComparison = ThresholdComparison.BELOW,
    val thresholdValue: Int? = null,
    val requiredDurationSec: Int = 15,
    val priority: AlertPriority = AlertPriority.HIGH,
    val dataGapPolicy: DataGapPolicy = DataGapPolicy.RESET_TIMER,
    val maxGapSuspendSec: Int = 10,
    val recoveryPolicy: RecoveryPolicy = RecoveryPolicy.CONSECUTIVE_NORMAL,
    val recoveryRequiredNormalCount: Int = 2,
    val recoveryDelaySec: Int = 5,
    val repeatReminderSec: Int = 120,
    val allowRepeatReminderWhileActive: Boolean = false,
) {
    fun validate(): String? {
        if (!enabled && thresholdValue == null) return null
        val t = thresholdValue
        if (enabled && t == null) {
            return "Set a ${metric.label} threshold value before enabling the sustained rule."
        }
        if (t != null) {
            val range = if (metric == VitalMetric.SPO2) 1..100 else 1..350
            if (t !in range) {
                return "Sustained ${metric.label} threshold must be within ${range.first}..${range.last} ${metric.unit}."
            }
        }
        if (requiredDurationSec !in 2..1800) {
            return "Sustained ${metric.label} duration must be between 2 and 1800 seconds."
        }
        if (maxGapSuspendSec !in 2..120) {
            return "Max OCR gap suspend window must be between 2 and 120 seconds."
        }
        if (recoveryRequiredNormalCount !in 1..20) {
            return "Recovery normal sample count must be between 1 and 20."
        }
        if (recoveryDelaySec !in 1..300) {
            return "Recovery delay must be between 1 and 300 seconds."
        }
        return null
    }

    fun summaryText(): String {
        val thresholdPart = thresholdValue?.let { "${comparison.symbol} $it ${metric.unit}" } ?: "Not set"
        return "$thresholdPart for ${requiredDurationSec}s (${priority.label})"
    }

    companion object {
        fun defaultSpo2(): SustainedRuleConfig = SustainedRuleConfig(
            ruleId = "sustained_spo2",
            metric = VitalMetric.SPO2,
            enabled = false,
            comparison = ThresholdComparison.BELOW,
            thresholdValue = null,
            requiredDurationSec = 15,
            priority = AlertPriority.HIGH,
        )

        fun defaultPulse(): SustainedRuleConfig = SustainedRuleConfig(
            ruleId = "sustained_pulse",
            metric = VitalMetric.PULSE,
            enabled = false,
            comparison = ThresholdComparison.ABOVE,
            thresholdValue = null,
            requiredDurationSec = 20,
            priority = AlertPriority.HIGH,
        )
    }
}

data class SustainedRuleSet(
    val spo2Rule: SustainedRuleConfig = SustainedRuleConfig.defaultSpo2(),
    val pulseRule: SustainedRuleConfig = SustainedRuleConfig.defaultPulse(),
) {
    fun validate(): String? = spo2Rule.validate() ?: pulseRule.validate()
}

/**
 * Parent-configured clinician thresholds for immediate alerts.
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

/**
 * Represents one active, ongoing condition being tracked on the monitoring tablet.
 * Prevents duplicate alarms per frame and preserves unresolved status even after local silence/ack.
 */
data class ActiveConditionRecord(
    val conditionKey: String,
    val eventId: String,
    val category: AlertCategory,
    val classification: AlertClassification = category.classification,
    val priority: AlertPriority,
    val title: String,
    val description: String,
    val metricName: String? = null,
    val observedValueText: String? = null,
    val thresholdText: String? = null,
    val firstStartedAtMs: Long,
    val lastObservedAtMs: Long,
    val sustainedSeconds: Int = 0,
    val lifecycleState: AlertLifecycleState = AlertLifecycleState.ACTIVE,
    val resolvedAtMs: Long? = null,
    val soundGroup: AlertNotificationGroup = category.notificationGroup,
) {
    val durationSec: Long
        get() = ((lastObservedAtMs - firstStartedAtMs).coerceAtLeast(0L)) / 1000L
}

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
    val classification: AlertClassification = category.classification,
    val metricName: String? = null,
    val observedValueText: String? = null,
    val thresholdText: String? = null,
    val durationSeconds: Int = 0,
    val conditionKey: String = category.name,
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
