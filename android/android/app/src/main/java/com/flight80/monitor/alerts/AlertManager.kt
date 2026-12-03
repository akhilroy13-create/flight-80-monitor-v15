package com.flight80.monitor.alerts

import com.flight80.monitor.vision.fluid.FluidDetectionResult
import com.flight80.monitor.vision.ocr.OcrSnapshot
import com.flight80.monitor.vision.ocr.OcrValidationStatus
import com.flight80.monitor.vision.tracking.BabyMovementObservation
import com.flight80.monitor.vision.tracking.BabyMovementState
import com.flight80.monitor.vision.tracking.TrackingSnapshot
import com.flight80.monitor.vision.tracking.TrackingStatus
import java.util.UUID

/**
 * Evaluates live monitoring inputs against parent-configured immediate and sustained rules,
 * technical health, and optional visual observations using full episode lifecycle management:
 * - Strictly distinguishes Physiological alerts, Visual observations, and Technical notifications.
 * - Missing/stale/invalid OCR, tracking loss, or disconnect NEVER trigger SpO2/Pulse/Critical alarms.
 * - Keeps ONE active episode per ongoing condition (no duplicate per-frame/per-cooldown spam).
 * - Resolves cleanly per recovery policy so recurrence triggers a fresh event.
 * - Keeps Acknowledgement, Banner Dismissal, and Condition Resolution separate.
 */
class AlertManager(
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val sustainedTracker: SustainedConditionTracker = SustainedConditionTracker(),
) {
    private val activeConditionsMap = linkedMapOf<String, ActiveConditionRecord>()
    private val resolvedHistory = ArrayDeque<ActiveConditionRecord>()
    private val normalRecoveryCounters = mutableMapOf<String, Int>()
    private var oximeterUnavailableConsecutiveMisses = 0

    data class EvaluationResult(
        val generatedAlerts: List<SharedAlertRecord>,
        val alarmTriggers: List<ActiveConditionRecord>,
        val shouldSoundLocalAlarm: Boolean,
        val highestPriority: AlertPriority?,
        val activeConditions: List<ActiveConditionRecord>,
        val recentResolvedConditions: List<ActiveConditionRecord>,
        val sustainedSpo2Evaluation: SustainedRuleEvaluation?,
        val sustainedPulseEvaluation: SustainedRuleEvaluation?,
    )

    fun restoreSustainedSnapshots(snapshots: List<SustainedTimerSnapshot>, nowEpochMs: Long) {
        sustainedTracker.restoreSnapshots(snapshots, nowEpochMs)
    }

    fun exportSustainedSnapshots(): List<SustainedTimerSnapshot> = sustainedTracker.snapshotAll()

    fun activeConditionsSnapshot(): List<ActiveConditionRecord> =
        activeConditionsMap.values.sortedByDescending { it.priority.rank }

    fun acknowledgeConditionLocally(conditionKey: String) {
        val existing = activeConditionsMap[conditionKey] ?: return
        activeConditionsMap[conditionKey] = existing.copy(
            lifecycleState = AlertLifecycleState.ACKNOWLEDGED_UNRESOLVED,
        )
    }

    fun dismissBannerLocally(conditionKey: String) {
        val existing = activeConditionsMap[conditionKey] ?: return
        if (existing.lifecycleState == AlertLifecycleState.ACTIVE) {
            activeConditionsMap[conditionKey] = existing.copy(
                lifecycleState = AlertLifecycleState.DISMISSED_BANNER,
            )
        }
    }

    fun resolveCondition(conditionKey: String, nowEpochMs: Long) {
        val removed = activeConditionsMap.remove(conditionKey) ?: return
        normalRecoveryCounters.remove(conditionKey)
        val resolved = removed.copy(
            lifecycleState = AlertLifecycleState.RESOLVED,
            resolvedAtMs = nowEpochMs,
            lastObservedAtMs = nowEpochMs,
        )
        if (resolvedHistory.size >= 40) resolvedHistory.removeFirst()
        resolvedHistory.addLast(resolved)
    }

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
        featureSettings: MonitoringFeatureSettings = MonitoringFeatureSettings(),
        sustainedRules: SustainedRuleSet = SustainedRuleSet(),
        movementObservation: BabyMovementObservation? = null,
    ): EvaluationResult {
        val created = mutableListOf<SharedAlertRecord>()
        val alarmTriggers = mutableListOf<ActiveConditionRecord>()
        val recoveryThreshold = featureSettings.consecutiveNormalRecoveryFrames.coerceAtLeast(1)

        // Check calibration invalid first (never convert to SpO2/Pulse alarm)
        val calError = ocrSnapshot.calibrationError ?: trackingSnapshot.calibrationErrorMessage
        if (calError != null) {
            activateOrUpdateCondition(
                conditionKey = KEY_CALIBRATION_INVALID,
                category = AlertCategory.CALIBRATION_INVALID,
                priority = AlertPriority.WARNING,
                title = AlertCategory.CALIBRATION_INVALID.defaultTitle,
                description = calError,
                metricName = "Calibration",
                observedValueText = "Invalid bounds",
                thresholdText = "Within frame bounds",
                sustainedSeconds = 0,
                familyId = familyId,
                deviceId = deviceId,
                deviceOwnerUid = deviceOwnerUid,
                sourceTimestampEpochMs = nowEpochMs,
                nowEpochMs = nowEpochMs,
                allowSound = featureSettings.technicalNotificationsEnabled &&
                    featureSettings.technicalNotificationsAudible,
                outCreated = created,
                outAlarmTriggers = alarmTriggers,
            )
        } else {
            resolveCondition(KEY_CALIBRATION_INVALID, nowEpochMs)
        }

        // 1. Evaluate validated, fresh SpO2 (only when SpO2 measurement & alerts are independently enabled)
        val validSpo2 = if (featureSettings.spo2MeasurementEnabled) {
            OcrReadingSafetyCheck.extractFreshValidatedValue(
                metric = ocrSnapshot.spo2,
                nowEpochMs = nowEpochMs,
                staleTimeoutMs = thresholds.ocrStaleTimeoutMs,
                expectedRange = 1..100, // Never treat 0 / blank as real reading
            )
        } else {
            null
        }

        if (!featureSettings.spo2MeasurementEnabled || !featureSettings.spo2AlertsEnabled) {
            resolveCondition(KEY_SPO2_IMMEDIATE, nowEpochMs)
            resolveCondition(KEY_SPO2_SUSTAINED, nowEpochMs)
            sustainedTracker.clearRule(sustainedRules.spo2Rule.ruleId)
        } else {
            // Immediate SpO2 threshold check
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
                    normalRecoveryCounters.remove(KEY_SPO2_IMMEDIATE)
                    val thresholdValue = when (spo2Category) {
                        AlertCategory.SPO2_VERY_HIGH_PRIORITY -> thresholds.spo2VeryHighPriorityBelow
                        AlertCategory.SPO2_HIGH_PRIORITY -> thresholds.spo2HighPriorityBelow
                        AlertCategory.SPO2_WARNING -> thresholds.spo2WarningBelow
                        else -> null
                    }
                    activateOrUpdateCondition(
                        conditionKey = KEY_SPO2_IMMEDIATE,
                        category = spo2Category,
                        priority = spo2Category.defaultPriority,
                        title = spo2Category.defaultTitle,
                        description = "Validated Flight-80 OCR SpO2 read $validSpo2% (configured immediate limit < $thresholdValue%). Check the Flight-80 display and baby.",
                        metricName = "SpO2",
                        observedValueText = "$validSpo2%",
                        thresholdText = "< $thresholdValue%",
                        sustainedSeconds = 0,
                        familyId = familyId,
                        deviceId = deviceId,
                        deviceOwnerUid = deviceOwnerUid,
                        sourceTimestampEpochMs = ocrSnapshot.spo2.updatedAtEpochMs,
                        nowEpochMs = nowEpochMs,
                        allowSound = true,
                        escalateIfHigherPriority = true,
                        outCreated = created,
                        outAlarmTriggers = alarmTriggers,
                    )
                } else {
                    handleNormalRecoveryTick(KEY_SPO2_IMMEDIATE, recoveryThreshold, nowEpochMs)
                }
            } else {
                // Missing / confirming / stale / rejected OCR: never resolves an already-active alert,
                // and NEVER starts a new physiological alert!
                normalRecoveryCounters.remove(KEY_SPO2_IMMEDIATE)
            }
        }

        val sustainedSpo2Eval = if (featureSettings.spo2MeasurementEnabled && featureSettings.spo2AlertsEnabled) {
            sustainedTracker.evaluate(
                rule = sustainedRules.spo2Rule,
                freshValidatedValue = validSpo2,
                sampleTimestampEpochMs = ocrSnapshot.spo2.updatedAtEpochMs,
                nowEpochMs = nowEpochMs,
                eventIdGenerator = idGenerator,
            ).also { eval ->
                if (eval.shouldTriggerNewAlert && eval.activeEventId != null && eval.triggeredValue != null) {
                    val threshold = sustainedRules.spo2Rule.thresholdValue
                    val thresholdStr = "${sustainedRules.spo2Rule.comparison.symbol} $threshold% for ${sustainedRules.spo2Rule.requiredDurationSec}s"
                    activateWithExplicitEventId(
                        eventId = eval.activeEventId,
                        conditionKey = KEY_SPO2_SUSTAINED,
                        category = AlertCategory.SPO2_SUSTAINED,
                        priority = sustainedRules.spo2Rule.priority,
                        title = "Sustained SpO2 Alert (${sustainedRules.spo2Rule.comparison.symbol} $threshold%)",
                        description = "Validated SpO2 remained ${sustainedRules.spo2Rule.comparison.symbol} $threshold% for ${eval.triggeredDurationSec}s (latest ${eval.triggeredValue}%).",
                        metricName = "SpO2 (Sustained)",
                        observedValueText = "${eval.triggeredValue}%",
                        thresholdText = thresholdStr,
                        sustainedSeconds = eval.triggeredDurationSec,
                        conditionStartedAtMs = eval.conditionStartedAtMs ?: nowEpochMs,
                        familyId = familyId,
                        deviceId = deviceId,
                        deviceOwnerUid = deviceOwnerUid,
                        sourceTimestampEpochMs = ocrSnapshot.spo2.updatedAtEpochMs.takeIf { it > 0L } ?: nowEpochMs,
                        nowEpochMs = nowEpochMs,
                        allowSound = true,
                        outCreated = created,
                        outAlarmTriggers = alarmTriggers,
                    )
                } else if (eval.didResolveActiveAlert) {
                    resolveCondition(KEY_SPO2_SUSTAINED, nowEpochMs)
                } else if (eval.activeEventId != null) {
                    refreshActiveCondition(
                        conditionKey = KEY_SPO2_SUSTAINED,
                        observedValueText = eval.observedValue?.let { "$it%" },
                        sustainedSeconds = eval.elapsedViolationSec,
                        nowEpochMs = nowEpochMs,
                    )
                }
            }
        } else {
            null
        }

        // 2. Evaluate validated, fresh Pulse (only when Pulse measurement & alerts are independently enabled)
        val validPulse = if (featureSettings.pulseMeasurementEnabled) {
            OcrReadingSafetyCheck.extractFreshValidatedValue(
                metric = ocrSnapshot.pulse,
                nowEpochMs = nowEpochMs,
                staleTimeoutMs = thresholds.ocrStaleTimeoutMs,
                expectedRange = 20..350, // Reject truncated single-digit or 0 noise
            )
        } else {
            null
        }

        if (!featureSettings.pulseMeasurementEnabled || !featureSettings.pulseAlertsEnabled) {
            resolveCondition(KEY_PULSE_IMMEDIATE, nowEpochMs)
            resolveCondition(KEY_PULSE_SUSTAINED, nowEpochMs)
            sustainedTracker.clearRule(sustainedRules.pulseRule.ruleId)
        } else {
            if (validPulse != null) {
                val lowLimit = thresholds.pulseLowBelow
                val highLimit = thresholds.pulseHighAbove
                val pulseBreach = when {
                    lowLimit != null && validPulse < lowLimit -> AlertCategory.PULSE_LOW to "< $lowLimit bpm"
                    highLimit != null && validPulse > highLimit -> AlertCategory.PULSE_HIGH to "> $highLimit bpm"
                    else -> null
                }
                if (pulseBreach != null) {
                    normalRecoveryCounters.remove(KEY_PULSE_IMMEDIATE)
                    val (cat, limitStr) = pulseBreach
                    activateOrUpdateCondition(
                        conditionKey = KEY_PULSE_IMMEDIATE,
                        category = cat,
                        priority = cat.defaultPriority,
                        title = cat.defaultTitle,
                        description = "Validated Flight-80 OCR Pulse read $validPulse bpm (configured immediate limit $limitStr). Check the Flight-80 display and baby.",
                        metricName = "Pulse",
                        observedValueText = "$validPulse bpm",
                        thresholdText = limitStr,
                        sustainedSeconds = 0,
                        familyId = familyId,
                        deviceId = deviceId,
                        deviceOwnerUid = deviceOwnerUid,
                        sourceTimestampEpochMs = ocrSnapshot.pulse.updatedAtEpochMs,
                        nowEpochMs = nowEpochMs,
                        allowSound = true,
                        outCreated = created,
                        outAlarmTriggers = alarmTriggers,
                    )
                } else {
                    handleNormalRecoveryTick(KEY_PULSE_IMMEDIATE, recoveryThreshold, nowEpochMs)
                }
            } else {
                normalRecoveryCounters.remove(KEY_PULSE_IMMEDIATE)
            }
        }

        val sustainedPulseEval = if (featureSettings.pulseMeasurementEnabled && featureSettings.pulseAlertsEnabled) {
            sustainedTracker.evaluate(
                rule = sustainedRules.pulseRule,
                freshValidatedValue = validPulse,
                sampleTimestampEpochMs = ocrSnapshot.pulse.updatedAtEpochMs,
                nowEpochMs = nowEpochMs,
                eventIdGenerator = idGenerator,
            ).also { eval ->
                if (eval.shouldTriggerNewAlert && eval.activeEventId != null && eval.triggeredValue != null) {
                    val threshold = sustainedRules.pulseRule.thresholdValue
                    val thresholdStr = "${sustainedRules.pulseRule.comparison.symbol} $threshold bpm for ${sustainedRules.pulseRule.requiredDurationSec}s"
                    activateWithExplicitEventId(
                        eventId = eval.activeEventId,
                        conditionKey = KEY_PULSE_SUSTAINED,
                        category = AlertCategory.PULSE_SUSTAINED,
                        priority = sustainedRules.pulseRule.priority,
                        title = "Sustained Pulse Alert (${sustainedRules.pulseRule.comparison.symbol} $threshold bpm)",
                        description = "Validated Pulse remained ${sustainedRules.pulseRule.comparison.symbol} $threshold bpm for ${eval.triggeredDurationSec}s (latest ${eval.triggeredValue} bpm).",
                        metricName = "Pulse (Sustained)",
                        observedValueText = "${eval.triggeredValue} bpm",
                        thresholdText = thresholdStr,
                        sustainedSeconds = eval.triggeredDurationSec,
                        conditionStartedAtMs = eval.conditionStartedAtMs ?: nowEpochMs,
                        familyId = familyId,
                        deviceId = deviceId,
                        deviceOwnerUid = deviceOwnerUid,
                        sourceTimestampEpochMs = ocrSnapshot.pulse.updatedAtEpochMs.takeIf { it > 0L } ?: nowEpochMs,
                        nowEpochMs = nowEpochMs,
                        allowSound = true,
                        outCreated = created,
                        outAlarmTriggers = alarmTriggers,
                    )
                } else if (eval.didResolveActiveAlert) {
                    resolveCondition(KEY_PULSE_SUSTAINED, nowEpochMs)
                } else if (eval.activeEventId != null) {
                    refreshActiveCondition(
                        conditionKey = KEY_PULSE_SUSTAINED,
                        observedValueText = eval.observedValue?.let { "$it bpm" },
                        sustainedSeconds = eval.elapsedViolationSec,
                        nowEpochMs = nowEpochMs,
                    )
                }
            }
        } else {
            null
        }

        // 3. Experimental visual fluid-change check (independent toggle)
        if (!featureSettings.experimentalFluidDetectionEnabled) {
            resolveCondition(KEY_VISUAL_FLUID, nowEpochMs)
        } else if (fluidResult.possibleFluidDetected && fluidResult.noticeText != null) {
            normalRecoveryCounters.remove(KEY_VISUAL_FLUID)
            activateOrUpdateCondition(
                conditionKey = KEY_VISUAL_FLUID,
                category = AlertCategory.POSSIBLE_VISUAL_FLUID_CHANGE,
                priority = AlertCategory.POSSIBLE_VISUAL_FLUID_CHANGE.defaultPriority,
                title = AlertCategory.POSSIBLE_VISUAL_FLUID_CHANGE.defaultTitle,
                description = "Visual assistance noticed a localized persistent change near the baby's face/bedding. Check the baby directly; this is not a medical diagnosis.",
                metricName = "Visual Fluid Check",
                observedValueText = "${(fluidResult.contiguousClusterFraction * 100).toInt()}% zone change",
                thresholdText = "Persistent localized cluster",
                sustainedSeconds = 0,
                familyId = familyId,
                deviceId = deviceId,
                deviceOwnerUid = deviceOwnerUid,
                sourceTimestampEpochMs = nowEpochMs,
                nowEpochMs = nowEpochMs,
                allowSound = true,
                outCreated = created,
                outAlarmTriggers = alarmTriggers,
            )
        } else if (fluidResult.isBaselineReady) {
            handleNormalRecoveryTick(KEY_VISUAL_FLUID, 3, nowEpochMs)
        }

        // 4. Optional baby visual movement notice (only if movement monitoring & movement notifications are enabled)
        if (!featureSettings.babyVisualMovementEnabled || !featureSettings.babyMovementNotificationsEnabled) {
            resolveCondition(KEY_BABY_MOVEMENT, nowEpochMs)
        } else if (movementObservation != null && movementObservation.shouldNotifyUser && movementObservation.state.isNotableMotion) {
            activateOrUpdateCondition(
                conditionKey = KEY_BABY_MOVEMENT,
                category = AlertCategory.BABY_MOVEMENT_OBSERVED,
                priority = AlertPriority.WARNING,
                title = movementObservation.state.label,
                description = movementObservation.detail,
                metricName = "Baby Movement",
                observedValueText = movementObservation.state.label,
                thresholdText = "${featureSettings.movementSensitivity.label} sensitivity",
                sustainedSeconds = 0,
                familyId = familyId,
                deviceId = deviceId,
                deviceOwnerUid = deviceOwnerUid,
                sourceTimestampEpochMs = nowEpochMs,
                nowEpochMs = nowEpochMs,
                allowSound = true,
                outCreated = created,
                outAlarmTriggers = alarmTriggers,
            )
        } else if (movementObservation?.state == BabyMovementState.NO_OBSERVABLE_MOVEMENT) {
            handleNormalRecoveryTick(KEY_BABY_MOVEMENT, 3, nowEpochMs)
        }

        // 5. Oximeter display unreadable / tracking unavailable (strictly TECHNICAL WARNING, never CRITICAL)
        val oximeterNeeded = featureSettings.spo2MeasurementEnabled || featureSettings.pulseMeasurementEnabled
        val isOximeterReadingActive = validSpo2 != null || validPulse != null
        if (!oximeterNeeded || calError != null) {
            oximeterUnavailableConsecutiveMisses = 0
            resolveCondition(KEY_OXIMETER_UNAVAILABLE, nowEpochMs)
        } else if (isOximeterReadingActive && trackingSnapshot.oximeter.status != TrackingStatus.RECALIBRATION_NEEDED) {
            oximeterUnavailableConsecutiveMisses = 0
            resolveCondition(KEY_OXIMETER_UNAVAILABLE, nowEpochMs)
        } else {
            val ocrStaleExceeded = lastValidOcrTimestampMs > 0L &&
                (nowEpochMs - lastValidOcrTimestampMs) > thresholds.ocrStaleTimeoutMs * 2L
            val trackingLost = trackingSnapshot.oximeter.status == TrackingStatus.RECALIBRATION_NEEDED
            val invalidReadingSustained = (ocrSnapshot.spo2.validationStatus == OcrValidationStatus.INVALID_REJECTED ||
                ocrSnapshot.pulse.validationStatus == OcrValidationStatus.INVALID_REJECTED) && ocrStaleExceeded

            if (trackingLost || ocrStaleExceeded || invalidReadingSustained) {
                oximeterUnavailableConsecutiveMisses++
                if (oximeterUnavailableConsecutiveMisses >= 2 && featureSettings.technicalNotificationsEnabled) {
                    val detail = if (trackingLost) {
                        "Flight-80 display tracking lost. Recalibrate the oximeter region or verify framing."
                    } else {
                        "No validated Flight-80 OCR readings received recently. Check display visibility and lighting."
                    }
                    activateOrUpdateCondition(
                        conditionKey = KEY_OXIMETER_UNAVAILABLE,
                        category = AlertCategory.OXIMETER_DATA_UNAVAILABLE,
                        priority = AlertPriority.WARNING,
                        title = AlertCategory.OXIMETER_DATA_UNAVAILABLE.defaultTitle,
                        description = detail,
                        metricName = "Oximeter OCR",
                        observedValueText = if (trackingLost) "Tracking lost" else "Reading unavailable",
                        thresholdText = "Technical notice (not a low vital)",
                        sustainedSeconds = 0,
                        familyId = familyId,
                        deviceId = deviceId,
                        deviceOwnerUid = deviceOwnerUid,
                        sourceTimestampEpochMs = nowEpochMs,
                        nowEpochMs = nowEpochMs,
                        // Technical notification does NOT fire physiological alarm siren unless user opted into technical sound
                        allowSound = featureSettings.technicalNotificationsAudible,
                        outCreated = created,
                        outAlarmTriggers = alarmTriggers,
                    )
                }
            }
        }

        val highestAlarm = alarmTriggers.maxByOrNull { it.priority.rank }?.priority
        return EvaluationResult(
            generatedAlerts = created,
            alarmTriggers = alarmTriggers,
            shouldSoundLocalAlarm = alarmTriggers.isNotEmpty(),
            highestPriority = highestAlarm,
            activeConditions = activeConditionsSnapshot(),
            recentResolvedConditions = resolvedHistory.toList().reversed(),
            sustainedSpo2Evaluation = sustainedSpo2Eval,
            sustainedPulseEvaluation = sustainedPulseEval,
        )
    }

    fun recordSystemAlert(
        category: AlertCategory,
        description: String,
        familyId: String,
        deviceId: String,
        deviceOwnerUid: String,
        nowEpochMs: Long,
        technicalAudible: Boolean = false,
        conditionKey: String = "tech_${category.name.lowercase()}",
    ): SharedAlertRecord? {
        val existing = activeConditionsMap[conditionKey]
        if (existing != null) {
            // Condition already active; update lastObservedAtMs cleanly without creating a duplicate alert
            activeConditionsMap[conditionKey] = existing.copy(
                lastObservedAtMs = nowEpochMs,
                description = description,
            )
            return null
        }

        val eventId = idGenerator()
        val active = ActiveConditionRecord(
            conditionKey = conditionKey,
            eventId = eventId,
            category = category,
            classification = category.classification,
            priority = category.defaultPriority,
            title = category.defaultTitle,
            description = description,
            metricName = "System",
            observedValueText = category.defaultTitle,
            thresholdText = "Technical event",
            firstStartedAtMs = nowEpochMs,
            lastObservedAtMs = nowEpochMs,
        )
        activeConditionsMap[conditionKey] = active

        return SharedAlertRecord(
            eventId = eventId,
            familyId = familyId,
            deviceId = deviceId,
            deviceOwnerUid = deviceOwnerUid,
            category = category,
            priority = category.defaultPriority,
            title = category.defaultTitle,
            description = description,
            createdAtEpochMs = nowEpochMs,
            sourceTimestampEpochMs = nowEpochMs,
            syncStatus = SyncStatus.PENDING,
            notificationDeliveryState = NotificationDeliveryState.PENDING,
            classification = category.classification,
            metricName = "System",
            observedValueText = if (technicalAudible) "Audible technical notice" else "Technical notice",
            thresholdText = "Technical",
            conditionKey = conditionKey,
        )
    }

    fun resetCooldowns() {
        activeConditionsMap.clear()
        normalRecoveryCounters.clear()
        oximeterUnavailableConsecutiveMisses = 0
    }

    private fun activateOrUpdateCondition(
        conditionKey: String,
        category: AlertCategory,
        priority: AlertPriority,
        title: String,
        description: String,
        metricName: String?,
        observedValueText: String?,
        thresholdText: String?,
        sustainedSeconds: Int,
        familyId: String,
        deviceId: String,
        deviceOwnerUid: String,
        sourceTimestampEpochMs: Long,
        nowEpochMs: Long,
        allowSound: Boolean,
        escalateIfHigherPriority: Boolean = false,
        outCreated: MutableList<SharedAlertRecord>,
        outAlarmTriggers: MutableList<ActiveConditionRecord>,
    ) {
        val existing = activeConditionsMap[conditionKey]
        if (existing != null) {
            val priorityEscalated = escalateIfHigherPriority && priority.rank > existing.priority.rank
            val updated = existing.copy(
                category = category,
                priority = if (priorityEscalated) priority else existing.priority,
                title = if (priorityEscalated) title else existing.title,
                description = description,
                observedValueText = observedValueText,
                thresholdText = thresholdText ?: existing.thresholdText,
                lastObservedAtMs = nowEpochMs,
                sustainedSeconds = maxOf(existing.sustainedSeconds, sustainedSeconds),
            )
            activeConditionsMap[conditionKey] = updated

            if (!priorityEscalated) {
                // Already active episode — do NOT generate duplicate events or re-fire alarms per frame/cooldown
                return
            }

            // Escalated severity (e.g., SpO2 dropped from Warning to Critical) emits one escalated event
            val escId = idGenerator()
            val escActive = updated.copy(
                eventId = escId,
                lifecycleState = AlertLifecycleState.ACTIVE,
            )
            activeConditionsMap[conditionKey] = escActive
            outCreated.add(
                SharedAlertRecord(
                    eventId = escId,
                    familyId = familyId,
                    deviceId = deviceId,
                    deviceOwnerUid = deviceOwnerUid,
                    category = category,
                    priority = priority,
                    title = title,
                    description = description,
                    createdAtEpochMs = nowEpochMs,
                    sourceTimestampEpochMs = sourceTimestampEpochMs,
                    classification = category.classification,
                    metricName = metricName,
                    observedValueText = observedValueText,
                    thresholdText = thresholdText,
                    durationSeconds = escActive.durationSec.toInt(),
                    conditionKey = conditionKey,
                ),
            )
            if (allowSound) outAlarmTriggers.add(escActive)
            return
        }

        val eventId = idGenerator()
        activateWithExplicitEventId(
            eventId = eventId,
            conditionKey = conditionKey,
            category = category,
            priority = priority,
            title = title,
            description = description,
            metricName = metricName,
            observedValueText = observedValueText,
            thresholdText = thresholdText,
            sustainedSeconds = sustainedSeconds,
            conditionStartedAtMs = nowEpochMs,
            familyId = familyId,
            deviceId = deviceId,
            deviceOwnerUid = deviceOwnerUid,
            sourceTimestampEpochMs = sourceTimestampEpochMs,
            nowEpochMs = nowEpochMs,
            allowSound = allowSound,
            outCreated = outCreated,
            outAlarmTriggers = outAlarmTriggers,
        )
    }

    private fun activateWithExplicitEventId(
        eventId: String,
        conditionKey: String,
        category: AlertCategory,
        priority: AlertPriority,
        title: String,
        description: String,
        metricName: String?,
        observedValueText: String?,
        thresholdText: String?,
        sustainedSeconds: Int,
        conditionStartedAtMs: Long,
        familyId: String,
        deviceId: String,
        deviceOwnerUid: String,
        sourceTimestampEpochMs: Long,
        nowEpochMs: Long,
        allowSound: Boolean,
        outCreated: MutableList<SharedAlertRecord>,
        outAlarmTriggers: MutableList<ActiveConditionRecord>,
    ) {
        val active = ActiveConditionRecord(
            conditionKey = conditionKey,
            eventId = eventId,
            category = category,
            classification = category.classification,
            priority = priority,
            title = title,
            description = description,
            metricName = metricName,
            observedValueText = observedValueText,
            thresholdText = thresholdText,
            firstStartedAtMs = conditionStartedAtMs,
            lastObservedAtMs = nowEpochMs,
            sustainedSeconds = sustainedSeconds,
            lifecycleState = AlertLifecycleState.ACTIVE,
        )
        activeConditionsMap[conditionKey] = active
        outCreated.add(
            SharedAlertRecord(
                eventId = eventId,
                familyId = familyId,
                deviceId = deviceId,
                deviceOwnerUid = deviceOwnerUid,
                category = category,
                priority = priority,
                title = title,
                description = description,
                createdAtEpochMs = nowEpochMs,
                sourceTimestampEpochMs = sourceTimestampEpochMs,
                classification = category.classification,
                metricName = metricName,
                observedValueText = observedValueText,
                thresholdText = thresholdText,
                durationSeconds = sustainedSeconds,
                conditionKey = conditionKey,
            ),
        )
        if (allowSound) {
            outAlarmTriggers.add(active)
        }
    }

    private fun refreshActiveCondition(
        conditionKey: String,
        observedValueText: String?,
        sustainedSeconds: Int,
        nowEpochMs: Long,
    ) {
        val existing = activeConditionsMap[conditionKey] ?: return
        activeConditionsMap[conditionKey] = existing.copy(
            observedValueText = observedValueText ?: existing.observedValueText,
            sustainedSeconds = maxOf(existing.sustainedSeconds, sustainedSeconds),
            lastObservedAtMs = nowEpochMs,
        )
    }

    private fun handleNormalRecoveryTick(
        conditionKey: String,
        requiredNormalCount: Int,
        nowEpochMs: Long,
    ) {
        if (!activeConditionsMap.containsKey(conditionKey)) {
            normalRecoveryCounters.remove(conditionKey)
            return
        }
        val count = (normalRecoveryCounters[conditionKey] ?: 0) + 1
        if (count >= requiredNormalCount) {
            resolveCondition(conditionKey, nowEpochMs)
        } else {
            normalRecoveryCounters[conditionKey] = count
        }
    }

    companion object {
        const val KEY_SPO2_IMMEDIATE = "spo2_immediate"
        const val KEY_SPO2_SUSTAINED = "spo2_sustained"
        const val KEY_PULSE_IMMEDIATE = "pulse_immediate"
        const val KEY_PULSE_SUSTAINED = "pulse_sustained"
        const val KEY_VISUAL_FLUID = "visual_fluid"
        const val KEY_BABY_MOVEMENT = "baby_movement"
        const val KEY_OXIMETER_UNAVAILABLE = "tech_oximeter_unavailable"
        const val KEY_CALIBRATION_INVALID = "tech_calibration_invalid"
        const val KEY_CAMERA_DISCONNECTED = "tech_camera_disconnected"
    }
}
