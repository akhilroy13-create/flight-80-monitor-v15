package com.flight80.monitor.alerts

/**
 * Serializable snapshot of an in-flight sustained threshold timer so elapsed duration and active
 * state can survive brief app restarts without fabricating progress or repeating duplicate alerts.
 */
data class SustainedTimerSnapshot(
    val ruleId: String,
    val metric: VitalMetric,
    val thresholdValue: Int,
    val comparison: ThresholdComparison,
    val conditionStartedAtMs: Long? = null,
    val accumulatedViolationMs: Long = 0L,
    val lastEvaluatedAtMs: Long = 0L,
    val lastValidViolationSampleAtMs: Long = 0L,
    val isSuspendedInGap: Boolean = false,
    val activeEventId: String? = null,
    val consecutiveNormalCount: Int = 0,
    val recoveryStartedAtMs: Long? = null,
    val lastObservedValue: Int? = null,
) {
    fun encode(): String = listOf(
        ruleId,
        metric.name,
        thresholdValue.toString(),
        comparison.name,
        conditionStartedAtMs?.toString() ?: "",
        accumulatedViolationMs.toString(),
        lastEvaluatedAtMs.toString(),
        lastValidViolationSampleAtMs.toString(),
        if (isSuspendedInGap) "1" else "0",
        activeEventId.orEmpty(),
        consecutiveNormalCount.toString(),
        recoveryStartedAtMs?.toString() ?: "",
        lastObservedValue?.toString() ?: "",
    ).joinToString("|")

    companion object {
        fun decode(raw: String?): SustainedTimerSnapshot? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split("|")
            if (parts.size < 13) return null
            val ruleId = parts[0].ifBlank { return null }
            val metric = runCatching { VitalMetric.valueOf(parts[1]) }.getOrNull() ?: return null
            val threshold = parts[2].toIntOrNull() ?: return null
            val comp = runCatching { ThresholdComparison.valueOf(parts[3]) }.getOrNull() ?: return null
            return SustainedTimerSnapshot(
                ruleId = ruleId,
                metric = metric,
                thresholdValue = threshold,
                comparison = comp,
                conditionStartedAtMs = parts[4].toLongOrNull(),
                accumulatedViolationMs = parts[5].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                lastEvaluatedAtMs = parts[6].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                lastValidViolationSampleAtMs = parts[7].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                isSuspendedInGap = parts[8] == "1",
                activeEventId = parts[9].ifBlank { null },
                consecutiveNormalCount = parts[10].toIntOrNull()?.coerceAtLeast(0) ?: 0,
                recoveryStartedAtMs = parts[11].toLongOrNull(),
                lastObservedValue = parts[12].toIntOrNull(),
            )
        }
    }
}

enum class SustainedPhase(val label: String) {
    DISABLED("Rule disabled"),
    NORMAL("Within configured limit"),
    WAITING_FOR_VALID_DATA("Waiting for valid OCR"),
    TIMING("Timing violation"),
    PAUSED_IN_GAP("Paused during OCR gap"),
    ACTIVE_ALERT("Sustained alert active"),
    RECOVERING("Recovering (confirming normal)"),
}

data class SustainedRuleEvaluation(
    val ruleId: String,
    val phase: SustainedPhase,
    val elapsedViolationSec: Int,
    val requiredDurationSec: Int,
    val shouldTriggerNewAlert: Boolean,
    val triggeredValue: Int? = null,
    val triggeredDurationSec: Int = 0,
    val conditionStartedAtMs: Long? = null,
    val didResolveActiveAlert: Boolean = false,
    val resolvedEventId: String? = null,
    val activeEventId: String? = null,
    val observedValue: Int? = null,
    val snapshot: SustainedTimerSnapshot?,
)

/**
 * Pure-Kotlin deterministic duration-based sustained condition evaluator.
 * - Single transient invalid/bad OCR frame or missing/stale gap never advances or falsely triggers timers.
 * - Supports configurable data-gap behavior (reset vs bounded suspend).
 * - Triggers once when elapsed sustained time reaches [SustainedRuleConfig.requiredDurationSec].
 * - Resolves cleanly per [SustainedRuleConfig.recoveryPolicy] and allows new events on recurrence.
 */
class SustainedConditionTracker(
    private val maxRestartStaleMs: Long = 120_000L,
    private val maxFrameDeltaAdvanceMs: Long = 5_000L,
) {
    private val states = mutableMapOf<String, SustainedTimerSnapshot>()

    fun restoreSnapshots(snapshots: List<SustainedTimerSnapshot>, nowEpochMs: Long) {
        snapshots.forEach { snap ->
            val age = (nowEpochMs - snap.lastEvaluatedAtMs).coerceAtLeast(0L)
            if (snap.lastEvaluatedAtMs > 0L && age <= maxRestartStaleMs) {
                states[snap.ruleId] = snap
            }
        }
    }

    fun snapshotAll(): List<SustainedTimerSnapshot> = states.values.toList()

    fun clearRule(ruleId: String) {
        states.remove(ruleId)
    }

    fun evaluate(
        rule: SustainedRuleConfig,
        freshValidatedValue: Int?,
        sampleTimestampEpochMs: Long,
        nowEpochMs: Long,
        eventIdGenerator: () -> String,
    ): SustainedRuleEvaluation {
        val threshold = rule.thresholdValue
        if (!rule.enabled || threshold == null) {
            val prev = states.remove(rule.ruleId)
            return SustainedRuleEvaluation(
                ruleId = rule.ruleId,
                phase = SustainedPhase.DISABLED,
                elapsedViolationSec = 0,
                requiredDurationSec = rule.requiredDurationSec,
                shouldTriggerNewAlert = false,
                didResolveActiveAlert = prev?.activeEventId != null,
                resolvedEventId = prev?.activeEventId,
                snapshot = null,
            )
        }

        val current = states[rule.ruleId]?.let { existing ->
            // Reset if user changed rule parameters or rule configuration shifted
            if (existing.thresholdValue != threshold ||
                existing.comparison != rule.comparison ||
                existing.metric != rule.metric
            ) {
                null
            } else {
                existing
            }
        } ?: SustainedTimerSnapshot(
            ruleId = rule.ruleId,
            metric = rule.metric,
            thresholdValue = threshold,
            comparison = rule.comparison,
            lastEvaluatedAtMs = nowEpochMs,
        )

        // 1. Missing / stale / partial / invalid reading -> apply DataGapPolicy
        if (freshValidatedValue == null) {
            return handleMissingOrInvalidSample(rule, current, threshold, nowEpochMs)
        }

        val violated = rule.comparison.matches(freshValidatedValue, threshold)
        if (violated) {
            return handleViolatedSample(
                rule = rule,
                current = current,
                threshold = threshold,
                value = freshValidatedValue,
                sampleTs = sampleTimestampEpochMs,
                nowEpochMs = nowEpochMs,
                eventIdGenerator = eventIdGenerator,
            )
        } else {
            return handleNormalSample(
                rule = rule,
                current = current,
                threshold = threshold,
                value = freshValidatedValue,
                nowEpochMs = nowEpochMs,
            )
        }
    }

    private fun handleMissingOrInvalidSample(
        rule: SustainedRuleConfig,
        current: SustainedTimerSnapshot,
        threshold: Int,
        nowEpochMs: Long,
    ): SustainedRuleEvaluation {
        val hasActive = current.activeEventId != null
        val hasInProgressTimer = current.conditionStartedAtMs != null && current.accumulatedViolationMs > 0L

        if (!hasActive && !hasInProgressTimer) {
            val updated = current.copy(
                lastEvaluatedAtMs = nowEpochMs,
                isSuspendedInGap = false,
            )
            states[rule.ruleId] = updated
            return SustainedRuleEvaluation(
                ruleId = rule.ruleId,
                phase = SustainedPhase.WAITING_FOR_VALID_DATA,
                elapsedViolationSec = 0,
                requiredDurationSec = rule.requiredDurationSec,
                shouldTriggerNewAlert = false,
                snapshot = updated,
            )
        }

        val gapSinceValidMs = (nowEpochMs - current.lastValidViolationSampleAtMs).coerceAtLeast(0L)
        val maxGapMs = rule.maxGapSuspendSec * 1000L

        if (rule.dataGapPolicy == DataGapPolicy.RESET_TIMER) {
            if (!hasActive) {
                val resetSnap = SustainedTimerSnapshot(
                    ruleId = rule.ruleId,
                    metric = rule.metric,
                    thresholdValue = threshold,
                    comparison = rule.comparison,
                    lastEvaluatedAtMs = nowEpochMs,
                )
                states[rule.ruleId] = resetSnap
                return SustainedRuleEvaluation(
                    ruleId = rule.ruleId,
                    phase = SustainedPhase.WAITING_FOR_VALID_DATA,
                    elapsedViolationSec = 0,
                    requiredDurationSec = rule.requiredDurationSec,
                    shouldTriggerNewAlert = false,
                    snapshot = resetSnap,
                )
            } else {
                // Active sustained alert stays unresolved (not falsely resolved by missing data),
                // but does not advance recovery either.
                val held = current.copy(
                    lastEvaluatedAtMs = nowEpochMs,
                    isSuspendedInGap = true,
                    consecutiveNormalCount = 0,
                    recoveryStartedAtMs = null,
                )
                states[rule.ruleId] = held
                return SustainedRuleEvaluation(
                    ruleId = rule.ruleId,
                    phase = SustainedPhase.ACTIVE_ALERT,
                    elapsedViolationSec = (held.accumulatedViolationMs / 1000L).toInt(),
                    requiredDurationSec = rule.requiredDurationSec,
                    shouldTriggerNewAlert = false,
                    conditionStartedAtMs = held.conditionStartedAtMs,
                    activeEventId = held.activeEventId,
                    observedValue = held.lastObservedValue,
                    snapshot = held,
                )
            }
        }

        // SUSPEND_TIMER policy
        if (!hasActive && gapSinceValidMs > maxGapMs) {
            // Bounded gap expired before trigger -> safely reset timer
            val resetSnap = SustainedTimerSnapshot(
                ruleId = rule.ruleId,
                metric = rule.metric,
                thresholdValue = threshold,
                comparison = rule.comparison,
                lastEvaluatedAtMs = nowEpochMs,
            )
            states[rule.ruleId] = resetSnap
            return SustainedRuleEvaluation(
                ruleId = rule.ruleId,
                phase = SustainedPhase.WAITING_FOR_VALID_DATA,
                elapsedViolationSec = 0,
                requiredDurationSec = rule.requiredDurationSec,
                shouldTriggerNewAlert = false,
                snapshot = resetSnap,
            )
        }

        val suspended = current.copy(
            lastEvaluatedAtMs = nowEpochMs,
            isSuspendedInGap = true,
            consecutiveNormalCount = 0,
            recoveryStartedAtMs = null,
        )
        states[rule.ruleId] = suspended
        return SustainedRuleEvaluation(
            ruleId = rule.ruleId,
            phase = if (hasActive) SustainedPhase.ACTIVE_ALERT else SustainedPhase.PAUSED_IN_GAP,
            elapsedViolationSec = (suspended.accumulatedViolationMs / 1000L).toInt(),
            requiredDurationSec = rule.requiredDurationSec,
            shouldTriggerNewAlert = false,
            conditionStartedAtMs = suspended.conditionStartedAtMs,
            activeEventId = suspended.activeEventId,
            observedValue = suspended.lastObservedValue,
            snapshot = suspended,
        )
    }

    private fun handleViolatedSample(
        rule: SustainedRuleConfig,
        current: SustainedTimerSnapshot,
        threshold: Int,
        value: Int,
        sampleTs: Long,
        nowEpochMs: Long,
        eventIdGenerator: () -> String,
    ): SustainedRuleEvaluation {
        val startedAt = current.conditionStartedAtMs ?: sampleTs.takeIf { it > 0L } ?: nowEpochMs
        val advanceMs = when {
            current.conditionStartedAtMs == null -> 0L
            current.isSuspendedInGap -> {
                val gapDuration = (nowEpochMs - current.lastValidViolationSampleAtMs).coerceAtLeast(0L)
                if (rule.dataGapPolicy == DataGapPolicy.SUSPEND_TIMER && gapDuration <= rule.maxGapSuspendSec * 1000L) {
                    // Resumed across brief gap without awarding free gap duration
                    1000L.coerceAtMost((nowEpochMs - current.lastEvaluatedAtMs).coerceAtLeast(0L))
                } else {
                    0L
                }
            }
            else -> (nowEpochMs - current.lastEvaluatedAtMs).coerceIn(0L, maxFrameDeltaAdvanceMs)
        }

        val isRestartAfterGapReset = current.isSuspendedInGap &&
            rule.dataGapPolicy == DataGapPolicy.RESET_TIMER &&
            current.activeEventId == null

        val nextStart = if (isRestartAfterGapReset) nowEpochMs else startedAt
        val nextAccumulatedMs = if (isRestartAfterGapReset) 0L else (current.accumulatedViolationMs + advanceMs)
        val elapsedSec = (nextAccumulatedMs / 1000L).toInt()
        val requiredMs = rule.requiredDurationSec * 1000L

        val alreadyTriggered = current.activeEventId != null
        val triggerNow = !alreadyTriggered && nextAccumulatedMs >= requiredMs
        val activeEventId = if (triggerNow) eventIdGenerator() else current.activeEventId

        val updated = current.copy(
            conditionStartedAtMs = nextStart,
            accumulatedViolationMs = nextAccumulatedMs,
            lastEvaluatedAtMs = nowEpochMs,
            lastValidViolationSampleAtMs = nowEpochMs,
            isSuspendedInGap = false,
            activeEventId = activeEventId,
            consecutiveNormalCount = 0,
            recoveryStartedAtMs = null,
            lastObservedValue = value,
        )
        states[rule.ruleId] = updated

        return SustainedRuleEvaluation(
            ruleId = rule.ruleId,
            phase = if (activeEventId != null) SustainedPhase.ACTIVE_ALERT else SustainedPhase.TIMING,
            elapsedViolationSec = elapsedSec,
            requiredDurationSec = rule.requiredDurationSec,
            shouldTriggerNewAlert = triggerNow,
            triggeredValue = if (triggerNow) value else null,
            triggeredDurationSec = if (triggerNow) elapsedSec.coerceAtLeast(rule.requiredDurationSec) else elapsedSec,
            conditionStartedAtMs = nextStart,
            activeEventId = activeEventId,
            observedValue = value,
            snapshot = updated,
        )
    }

    private fun handleNormalSample(
        rule: SustainedRuleConfig,
        current: SustainedTimerSnapshot,
        threshold: Int,
        value: Int,
        nowEpochMs: Long,
    ): SustainedRuleEvaluation {
        val prevEventId = current.activeEventId
        if (prevEventId == null) {
            // Early clear before sustained duration completed
            val cleared = SustainedTimerSnapshot(
                ruleId = rule.ruleId,
                metric = rule.metric,
                thresholdValue = threshold,
                comparison = rule.comparison,
                lastEvaluatedAtMs = nowEpochMs,
                lastObservedValue = value,
            )
            states[rule.ruleId] = cleared
            return SustainedRuleEvaluation(
                ruleId = rule.ruleId,
                phase = SustainedPhase.NORMAL,
                elapsedViolationSec = 0,
                requiredDurationSec = rule.requiredDurationSec,
                shouldTriggerNewAlert = false,
                observedValue = value,
                snapshot = cleared,
            )
        }

        val nextNormals = current.consecutiveNormalCount + 1
        val recStart = current.recoveryStartedAtMs ?: nowEpochMs
        val recoveryElapsedMs = (nowEpochMs - recStart).coerceAtLeast(0L)

        val shouldResolve = when (rule.recoveryPolicy) {
            RecoveryPolicy.IMMEDIATE_CLEAR -> nextNormals >= 1
            RecoveryPolicy.CONSECUTIVE_NORMAL -> nextNormals >= rule.recoveryRequiredNormalCount
            RecoveryPolicy.RECOVERY_DELAY -> recoveryElapsedMs >= rule.recoveryDelaySec * 1000L
        }

        if (shouldResolve) {
            val resolvedSnap = SustainedTimerSnapshot(
                ruleId = rule.ruleId,
                metric = rule.metric,
                thresholdValue = threshold,
                comparison = rule.comparison,
                lastEvaluatedAtMs = nowEpochMs,
                lastObservedValue = value,
            )
            states[rule.ruleId] = resolvedSnap
            return SustainedRuleEvaluation(
                ruleId = rule.ruleId,
                phase = SustainedPhase.NORMAL,
                elapsedViolationSec = 0,
                requiredDurationSec = rule.requiredDurationSec,
                shouldTriggerNewAlert = false,
                didResolveActiveAlert = true,
                resolvedEventId = prevEventId,
                observedValue = value,
                snapshot = resolvedSnap,
            )
        }

        val recovering = current.copy(
            lastEvaluatedAtMs = nowEpochMs,
            isSuspendedInGap = false,
            consecutiveNormalCount = nextNormals,
            recoveryStartedAtMs = recStart,
            lastObservedValue = value,
        )
        states[rule.ruleId] = recovering
        return SustainedRuleEvaluation(
            ruleId = rule.ruleId,
            phase = SustainedPhase.RECOVERING,
            elapsedViolationSec = (recovering.accumulatedViolationMs / 1000L).toInt(),
            requiredDurationSec = rule.requiredDurationSec,
            shouldTriggerNewAlert = false,
            conditionStartedAtMs = recovering.conditionStartedAtMs,
            activeEventId = prevEventId,
            observedValue = value,
            snapshot = recovering,
        )
    }
}
