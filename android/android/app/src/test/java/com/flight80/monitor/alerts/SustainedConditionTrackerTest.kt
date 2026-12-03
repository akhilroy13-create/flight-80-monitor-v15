package com.flight80.monitor.alerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SustainedConditionTrackerTest {

    @Test
    fun transientBreachClearingBeforeDurationNeverTriggersAlert() {
        val tracker = SustainedConditionTracker()
        val rule = SustainedRuleConfig.defaultSpo2().copy(
            enabled = true,
            comparison = ThresholdComparison.BELOW,
            thresholdValue = 90,
            requiredDurationSec = 10,
            dataGapPolicy = DataGapPolicy.RESET_TIMER,
        )

        var seq = 0
        val e1 = tracker.evaluate(rule, freshValidatedValue = 88, sampleTimestampEpochMs = 1_000L, nowEpochMs = 1_000L) { "e-${++seq}" }
        assertEquals(SustainedPhase.TIMING, e1.phase)
        assertFalse(e1.shouldTriggerNewAlert)

        val e2 = tracker.evaluate(rule, freshValidatedValue = 87, sampleTimestampEpochMs = 6_000L, nowEpochMs = 6_000L) { "e-${++seq}" }
        assertEquals(SustainedPhase.TIMING, e2.phase)
        assertEquals(5, e2.elapsedViolationSec)
        assertFalse(e2.shouldTriggerNewAlert)

        // Normal reading at 8s clears timer cleanly
        val e3 = tracker.evaluate(rule, freshValidatedValue = 95, sampleTimestampEpochMs = 8_000L, nowEpochMs = 8_000L) { "e-${++seq}" }
        assertEquals(SustainedPhase.NORMAL, e3.phase)
        assertEquals(0, e3.elapsedViolationSec)
        assertFalse(e3.shouldTriggerNewAlert)
    }

    @Test
    fun sustainedBreachTriggersOnceAndDeduplicatesUntilRecoveredAndRecurred() {
        val tracker = SustainedConditionTracker()
        val rule = SustainedRuleConfig.defaultSpo2().copy(
            enabled = true,
            comparison = ThresholdComparison.BELOW,
            thresholdValue = 90,
            requiredDurationSec = 10,
            recoveryPolicy = RecoveryPolicy.CONSECUTIVE_NORMAL,
            recoveryRequiredNormalCount = 2,
        )
        var seq = 0

        // Violation starts at t = 1_000; supply <= 5s interval sample so maxFrameDeltaAdvanceMs accumulates 10s
        val start = tracker.evaluate(rule, 88, 1_000L, 1_000L) { "s-${++seq}" }
        assertEquals(SustainedPhase.TIMING, start.phase)

        val mid = tracker.evaluate(rule, 87, 6_000L, 6_000L) { "s-${++seq}" }
        assertEquals(SustainedPhase.TIMING, mid.phase)
        assertFalse(mid.shouldTriggerNewAlert)

        // Meets 10s at t = 11_000
        val triggered = tracker.evaluate(rule, 86, 11_000L, 11_000L) { "s-${++seq}" }
        assertEquals(SustainedPhase.ACTIVE_ALERT, triggered.phase)
        assertTrue(triggered.shouldTriggerNewAlert)
        assertEquals("s-1", triggered.activeEventId)

        // Continued breach at 16s, 21s, and 25s stays deduplicated
        tracker.evaluate(rule, 85, 16_000L, 16_000L) { "s-${++seq}" }
        tracker.evaluate(rule, 85, 21_000L, 21_000L) { "s-${++seq}" }
        val dup = tracker.evaluate(rule, 85, 25_000L, 25_000L) { "s-${++seq}" }
        assertEquals(SustainedPhase.ACTIVE_ALERT, dup.phase)
        assertFalse(dup.shouldTriggerNewAlert)

        // 1st normal frame is not enough under CONSECUTIVE_NORMAL(2)
        val norm1 = tracker.evaluate(rule, 96, 26_000L, 26_000L) { "s-${++seq}" }
        assertEquals(SustainedPhase.RECOVERING, norm1.phase)
        assertFalse(norm1.didResolveActiveAlert)

        // 2nd normal frame resolves cleanly
        val norm2 = tracker.evaluate(rule, 97, 27_000L, 27_000L) { "s-${++seq}" }
        assertEquals(SustainedPhase.NORMAL, norm2.phase)
        assertTrue(norm2.didResolveActiveAlert)

        // New breach after recovery starts fresh timer and triggers new event after 10s (<= 5s steps)
        tracker.evaluate(rule, 87, 30_000L, 30_000L) { "s-${++seq}" }
        tracker.evaluate(rule, 87, 35_000L, 35_000L) { "s-${++seq}" }
        val retrigger = tracker.evaluate(rule, 87, 40_000L, 40_000L) { "s-${++seq}" }
        assertTrue(retrigger.shouldTriggerNewAlert)
        assertEquals("s-2", retrigger.activeEventId)
    }

    @Test
    fun gapPoliciesResetOrSuspendTimersAccordingToConfiguration() {
        var seq = 0
        // Mode A: RESET_TIMER resets immediately on missing/stale data
        val resetTracker = SustainedConditionTracker()
        val resetRule = SustainedRuleConfig.defaultPulse().copy(
            enabled = true,
            comparison = ThresholdComparison.ABOVE,
            thresholdValue = 160,
            requiredDurationSec = 10,
            dataGapPolicy = DataGapPolicy.RESET_TIMER,
        )
        resetTracker.evaluate(resetRule, 172, 1_000L, 1_000L) { "p-${++seq}" }
        resetTracker.evaluate(resetRule, 175, 6_000L, 6_000L) { "p-${++seq}" }
        val afterGapReset = resetTracker.evaluate(resetRule, null, 0L, 7_000L) { "p-${++seq}" }
        assertEquals(SustainedPhase.WAITING_FOR_VALID_DATA, afterGapReset.phase)
        assertEquals(0, afterGapReset.elapsedViolationSec)

        // Mode B: SUSPEND_TIMER pauses during brief gap <= maxGapSuspendSec, resets if exceeded
        val suspendTracker = SustainedConditionTracker()
        val suspendRule = resetRule.copy(
            dataGapPolicy = DataGapPolicy.SUSPEND_TIMER,
            maxGapSuspendSec = 5,
        )
        suspendTracker.evaluate(suspendRule, 172, 1_000L, 1_000L) { "p-${++seq}" }
        suspendTracker.evaluate(suspendRule, 174, 7_000L, 7_000L) { "p-${++seq}" } // 6s elapsed
        val pausedEval = suspendTracker.evaluate(suspendRule, null, 0L, 9_500L) { "p-${++seq}" } // 2.5s gap <= 5s
        assertEquals(SustainedPhase.PAUSED_IN_GAP, pausedEval.phase)
        // Resumes cleanly and adds post-gap breach duration
        val resumed1 = suspendTracker.evaluate(suspendRule, 175, 10_000L, 10_000L) { "p-${++seq}" }
        assertEquals(SustainedPhase.TIMING, resumed1.phase)
        val resumed2 = suspendTracker.evaluate(suspendRule, 176, 14_500L, 14_500L) { "p-${++seq}" }
        assertEquals(SustainedPhase.ACTIVE_ALERT, resumed2.phase)
        assertTrue(resumed2.shouldTriggerNewAlert)
    }

    @Test
    fun snapshotsPersistAndRestoreAcrossAppRestart() {
        val tracker1 = SustainedConditionTracker()
        val rule = SustainedRuleConfig.defaultSpo2().copy(
            enabled = true,
            comparison = ThresholdComparison.BELOW,
            thresholdValue = 90,
            requiredDurationSec = 15,
        )
        var seq = 0
        tracker1.evaluate(rule, 86, 1_000L, 1_000L) { "r-${++seq}" }
        tracker1.evaluate(rule, 86, 6_000L, 6_000L) { "r-${++seq}" } // 5s elapsed
        tracker1.evaluate(rule, 86, 10_000L, 10_000L) { "r-${++seq}" } // 9s elapsed
        val encoded = tracker1.snapshotAll().mapNotNull { SustainedTimerSnapshot.decode(it.encode()) }
        assertEquals(1, encoded.size)

        // Simulate app restart at t = 12_000; continue with <= 5s sample intervals
        val tracker2 = SustainedConditionTracker()
        tracker2.restoreSnapshots(encoded, nowEpochMs = 12_000L)
        val beforeThreshold = tracker2.evaluate(rule, 86, 13_000L, 13_000L) { "r-${++seq}" } // 12s elapsed
        assertFalse(beforeThreshold.shouldTriggerNewAlert)
        assertEquals(SustainedPhase.TIMING, beforeThreshold.phase)

        val afterRestart = tracker2.evaluate(rule, 86, 17_000L, 17_000L) { "r-${++seq}" } // 16s >= 15s
        assertNotNull(afterRestart)
        assertTrue(afterRestart.shouldTriggerNewAlert)
        assertEquals(SustainedPhase.ACTIVE_ALERT, afterRestart.phase)

        val afterDuplicate = tracker2.evaluate(rule, 86, 18_000L, 18_000L) { "r-${++seq}" }
        assertFalse(afterDuplicate.shouldTriggerNewAlert)
        assertEquals(SustainedPhase.ACTIVE_ALERT, afterDuplicate.phase)
    }
}
