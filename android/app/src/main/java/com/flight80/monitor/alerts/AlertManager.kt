package com.flight80.monitor.alerts

import com.flight80.monitor.vision.fluid.FluidDetectionResult
import com.flight80.monitor.vision.ocr.OcrSnapshot
import com.flight80.monitor.vision.tracking.TrackingSnapshot
import com.flight80.monitor.vision.tracking.TrackingStatus
import java.util.UUID

/**
 * Evaluates live monitoring inputs against parent-configured clinician thresholds and system health,
 * creating deduplicated, locally-stored alerts and triggering local tablet alarms independently
 * of internet connectivity or remote parent acknowledgements.
 */
class AlertManager(
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    private val lastTriggeredByCategory = mutableMapOf<AlertCategory, Long>()

    data class EvaluationResult(
        val generatedAlerts: List<SharedAlertRecord>,
        val shouldSoundLocalAlarm: Boolean,
        val highestPriority: AlertPriority?,
    )

    fun evaluateOcrAndFluid(
        familyId: String,
        deviceId: String,
        deviceOwnerUid: String,
        ocrSnapshot: OcrSnapshot,
        trackingSnapshot: TrackingSnapshot,
        fluidResult: FluidDetectionResult,
        thresholds: AlertThresholds,
        nowEpochMs: Long,
        lastValidOcrTimestampMs: Long,
    ): EvaluationResult {
        val created = mutableListOf<SharedAlertRecord>()
        val repeatCooldownMs = thresholds.repeatAlertIntervalSec * 1000L

        // 1. Evaluate validated, fresh SpO2 (only 0..100, never stale/confirming)
        val validSpo2 = OcrReadingSafetyCheck.extractFreshValidatedValue(
            metric = ocrSnapshot.spo2,
            nowEpochMs = nowEpochMs,
            staleTimeoutMs = thresholds.ocrStaleTimeoutMs,
            expectedRange = 0..100,
        )
        if (validSpo2 != null) {
            val spo2Category = when {
                thresholds.spo2VeryHighPriorityBelow != null &&
                    validSpo2 < thresholds.spo2VeryHighPriorityBelow -> AlertCategory.SPO2_VERY_HIGH_PRIORITY

                thresholds.spo2HighPriorityBelow != null &&
                    validSpo2 < thresholds.spo2HighPriorityBelow -> AlertCategory.SPO2_HIGH_PRIORITY

                thresholds.spo2WarningBelow != null &&
                    validSpo2 < thresholds.spo2WarningBelow -> AlertCategory.SPO2_WARNING

                else -> null
            }

            if (spo2Category != null) {
                val thresholdValue = when (spo2Category) {
                    AlertCategory.SPO2_VERY_HIGH_PRIORITY -> thresholds.spo2VeryHighPriorityBelow
                    AlertCategory.SPO2_HIGH_PRIORITY -> thresholds.spo2HighPriorityBelow
                    AlertCategory.SPO2_WARNING -> thresholds.spo2WarningBelow
                    else -> null
                }
                maybeCreateAlert(
                    category = spo2Category,
                    priority = spo2Category.defaultPriority,
                    title = spo2Category.defaultTitle,
                    description = "Validated Flight-80 OCR SpO2 read $validSpo2% (configured clinician limit < $thresholdValue%). Check the Flight-80 display and baby.",
                    familyId = familyId,
                    deviceId = deviceId,
                    deviceOwnerUid = deviceOwnerUid,
                    sourceTimestampEpochMs = ocrSnapshot.spo2.updatedAtEpochMs,
                    nowEpochMs = nowEpochMs,
                    cooldownMs = repeatCooldownMs,
                )?.let(created::add)
            }
        }

        // 2. Evaluate validated, fresh Pulse (1-3 digits, never truncated)
        val validPulse = OcrReadingSafetyCheck.extractFreshValidatedValue(
            metric = ocrSnapshot.pulse,
            nowEpochMs = nowEpochMs,
            staleTimeoutMs = thresholds.ocrStaleTimeoutMs,
            expectedRange = 1..999,
        )
        if (validPulse != null) {
            val lowLimit = thresholds.pulseLowBelow
            val highLimit = thresholds.pulseHighAbove
            when {
                lowLimit != null && validPulse < lowLimit -> {
                    maybeCreateAlert(
                        category = AlertCategory.PULSE_LOW,
                        priority = AlertPriority.HIGH,
                        title = AlertCategory.PULSE_LOW.defaultTitle,
                        description = "Validated Flight-80 OCR Pulse read $validPulse bpm (configured limit < $lowLimit bpm). Check the Flight-80 display and baby.",
                        familyId = familyId,
                        deviceId = deviceId,
                        deviceOwnerUid = deviceOwnerUid,
                        sourceTimestampEpochMs = ocrSnapshot.pulse.updatedAtEpochMs,
                        nowEpochMs = nowEpochMs,
                        cooldownMs = repeatCooldownMs,
                    )?.let(created::add)
                }

                highLimit != null && validPulse > highLimit -> {
                    maybeCreateAlert(
                        category = AlertCategory.PULSE_HIGH,
                        priority = AlertPriority.HIGH,
                        title = AlertCategory.PULSE_HIGH.defaultTitle,
                        description = "Validated Flight-80 OCR Pulse read $validPulse bpm (configured limit > $highLimit bpm). Check the Flight-80 display and baby.",
                        familyId = familyId,
                        deviceId = deviceId,
                        deviceOwnerUid = deviceOwnerUid,
                        sourceTimestampEpochMs = ocrSnapshot.pulse.updatedAtEpochMs,
                        nowEpochMs = nowEpochMs,
                        cooldownMs = repeatCooldownMs,
                    )?.let(created::add)
                }
            }
        }

        // 3. Experimental visual fluid change event (never claims vomiting/aspiration/choking)
        if (fluidResult.possibleFluidDetected && fluidResult.noticeText != null) {
            maybeCreateAlert(
                category = AlertCategory.POSSIBLE_VISUAL_FLUID_CHANGE,
                priority = AlertPriority.HIGH,
                title = AlertCategory.POSSIBLE_VISUAL_FLUID_CHANGE.defaultTitle,
                description = "Visual assistance noticed a localized persistent change near the baby's face/bedding. Check the baby directly; this is not a medical diagnosis.",
                familyId = familyId,
                deviceId = deviceId,
                deviceOwnerUid = deviceOwnerUid,
                sourceTimestampEpochMs = nowEpochMs,
                nowEpochMs = nowEpochMs,
                cooldownMs = maxOf(repeatCooldownMs, 30_000L),
            )?.let(created::add)
        }

        // 4. Oximeter data unavailable (if tracking lost or no validated OCR for > staleTimeout)
        val oximeterUnavailable = trackingSnapshot.oximeter.status == TrackingStatus.RECALIBRATION_NEEDED ||
            (lastValidOcrTimestampMs > 0L && (nowEpochMs - lastValidOcrTimestampMs) > thresholds.ocrStaleTimeoutMs * 2L)
        if (oximeterUnavailable) {
            val detail = if (trackingSnapshot.oximeter.status == TrackingStatus.RECALIBRATION_NEEDED) {
                "Oximeter tracking confidence is insufficient. Recalibrate the Flight-80 region."
            } else {
                "No validated Flight-80 OCR readings received recently. Verify camera framing and display visibility."
            }
            maybeCreateAlert(
                category = AlertCategory.OXIMETER_DATA_UNAVAILABLE,
                priority = AlertPriority.WARNING,
                title = AlertCategory.OXIMETER_DATA_UNAVAILABLE.defaultTitle,
                description = detail,
                familyId = familyId,
                deviceId = deviceId,
                deviceOwnerUid = deviceOwnerUid,
                sourceTimestampEpochMs = nowEpochMs,
                nowEpochMs = nowEpochMs,
                cooldownMs = maxOf(repeatCooldownMs, 60_000L),
            )?.let(created::add)
        }

        val highest = created.maxByOrNull { it.priority.rank }?.priority
        return EvaluationResult(
            generatedAlerts = created,
            shouldSoundLocalAlarm = created.any { it.priority.rank >= AlertPriority.WARNING.rank },
            highestPriority = highest,
        )
    }

    fun recordSystemAlert(
        category: AlertCategory,
        description: String,
        familyId: String,
        deviceId: String,
        deviceOwnerUid: String,
        nowEpochMs: Long,
        cooldownMs: Long = 45_000L,
    ): SharedAlertRecord? = maybeCreateAlert(
        category = category,
        priority = category.defaultPriority,
        title = category.defaultTitle,
        description = description,
        familyId = familyId,
        deviceId = deviceId,
        deviceOwnerUid = deviceOwnerUid,
        sourceTimestampEpochMs = nowEpochMs,
        nowEpochMs = nowEpochMs,
        cooldownMs = cooldownMs,
    )

    fun resetCooldowns() {
        lastTriggeredByCategory.clear()
    }

    private fun maybeCreateAlert(
        category: AlertCategory,
        priority: AlertPriority,
        title: String,
        description: String,
        familyId: String,
        deviceId: String,
        deviceOwnerUid: String,
        sourceTimestampEpochMs: Long,
        nowEpochMs: Long,
        cooldownMs: Long,
    ): SharedAlertRecord? {
        val lastAt = lastTriggeredByCategory[category]
        if (lastAt != null && (nowEpochMs - lastAt) in 0L until cooldownMs) {
            return null
        }
        lastTriggeredByCategory[category] = nowEpochMs
        return SharedAlertRecord(
            eventId = idGenerator(),
            familyId = familyId,
            deviceId = deviceId,
            deviceOwnerUid = deviceOwnerUid,
            category = category,
            priority = priority,
            title = title,
            description = description,
            createdAtEpochMs = nowEpochMs,
            sourceTimestampEpochMs = sourceTimestampEpochMs,
            syncStatus = SyncStatus.PENDING,
            notificationDeliveryState = NotificationDeliveryState.PENDING,
        )
    }
}
