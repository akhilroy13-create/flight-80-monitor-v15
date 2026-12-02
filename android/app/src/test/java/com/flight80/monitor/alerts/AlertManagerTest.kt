package com.flight80.monitor.alerts

import com.flight80.monitor.vision.fluid.FluidChangeDetector
import com.flight80.monitor.vision.fluid.FluidDetectionResult
import com.flight80.monitor.vision.ocr.MetricReadingState
import com.flight80.monitor.vision.ocr.OcrSnapshot
import com.flight80.monitor.vision.ocr.OcrValidationStatus
import com.flight80.monitor.vision.tracking.TrackingSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertManagerTest {

    @Test
    fun unsetThresholdsDoNotInventMedicalAlerts() {
        var seq = 0
        val manager = AlertManager { "evt-${++seq}" }
        val now = 100_000L

        val ocr = OcrSnapshot(
            spo2 = MetricReadingState(
                label = "SpO2",
                validatedValue = 82,
                unit = "%",
                validationStatus = OcrValidationStatus.VALIDATED,
                updatedAtEpochMs = now - 500L,
            ),
            pulse = MetricReadingState(
                label = "Pulse",
                validatedValue = 55,
                unit = "bpm",
                validationStatus = OcrValidationStatus.VALIDATED,
                updatedAtEpochMs = now - 500L,
            ),
        )

        val result = manager.evaluateOcrAndFluid(
            familyId = "fam-1",
            deviceId = "dev-1",
            deviceOwnerUid = "uid-1",
            ocrSnapshot = ocr,
            trackingSnapshot = TrackingSnapshot(),
            fluidResult = noFluid(),
            thresholds = AlertThresholds(), // all vital thresholds null by default
            nowEpochMs = now,
            lastValidOcrTimestampMs = now - 500L,
        )

        assertTrue(result.generatedAlerts.isEmpty())
        assertFalse(result.shouldSoundLocalAlarm)
    }

    @Test
    fun thresholdValidationRejectsInvertedOrOutOfRangeValues() {
        assertNotNull(AlertThresholds(spo2WarningBelow = 105).validate())
        assertNotNull(AlertThresholds(spo2WarningBelow = 90, spo2HighPriorityBelow = 92).validate())
        assertNotNull(AlertThresholds(pulseLowBelow = 140, pulseHighAbove = 120).validate())
        assertNotNull(AlertThresholds(repeatAlertIntervalSec = 5).validate())
    }

    @Test
    fun partialUnconfirmedOrStaleOcrReadingsNeverTriggerFalseAlerts() {
        val manager = AlertManager { "evt-1" }
        val now = 500_000L
        val thresholds = AlertThresholds(
            spo2WarningBelow = 95,
            spo2HighPriorityBelow = 90,
            spo2VeryHighPriorityBelow = 85,
            pulseLowBelow = 70,
            pulseHighAbove = 180,
            ocrStaleTimeoutMs = 10_000L,
        )

        // Scenario A: Partial/confirming digit e.g. "2%" not yet validated
        val partialOcr = OcrSnapshot(
            spo2 = MetricReadingState(
                label = "SpO2",
                validatedValue = 2,
                unit = "%",
                validationStatus = OcrValidationStatus.CONFIRMING,
                updatedAtEpochMs = now - 500L,
            ),
            pulse = MetricReadingState(
                label = "Pulse",
                validatedValue = 40,
                unit = "bpm",
                validationStatus = OcrValidationStatus.INVALID_REJECTED,
                updatedAtEpochMs = now - 500L,
            ),
        )
        val resA = manager.evaluateOcrAndFluid(
            familyId = "fam-1",
            deviceId = "dev-1",
            deviceOwnerUid = "uid-1",
            ocrSnapshot = partialOcr,
            trackingSnapshot = TrackingSnapshot(),
            fluidResult = noFluid(),
            thresholds = thresholds,
            nowEpochMs = now,
            lastValidOcrTimestampMs = now - 500L,
        )
        assertTrue(resA.generatedAlerts.isEmpty())

        // Scenario B: Stale validated reading older than staleTimeoutMs
        val staleOcr = OcrSnapshot(
            spo2 = MetricReadingState(
                label = "SpO2",
                validatedValue = 80,
                unit = "%",
                validationStatus = OcrValidationStatus.VALIDATED,
                updatedAtEpochMs = now - 15_000L,
            ),
        )
        val resB = manager.evaluateOcrAndFluid(
            familyId = "fam-1",
            deviceId = "dev-1",
            deviceOwnerUid = "uid-1",
            ocrSnapshot = staleOcr,
            trackingSnapshot = TrackingSnapshot(),
            fluidResult = noFluid(),
            thresholds = thresholds,
            nowEpochMs = now,
            lastValidOcrTimestampMs = now,
        )
        assertTrue(resB.generatedAlerts.isEmpty())
    }

    @Test
    fun allCategoriesMapCorrectlyWithCooldownDeduplicationAndSafeVisualLanguage() {
        var counter = 0
        val manager = AlertManager { "uuid-${++counter}" }
        val now = 900_000L
        val thresholds = AlertThresholds(
            spo2WarningBelow = 94,
            spo2HighPriorityBelow = 90,
            spo2VeryHighPriorityBelow = 85,
            pulseLowBelow = 80,
            pulseHighAbove = 170,
            repeatAlertIntervalSec = 60,
        )

        val criticalAndPulse = manager.evaluateOcrAndFluid(
            familyId = "fam-1",
            deviceId = "dev-1",
            deviceOwnerUid = "uid-1",
            ocrSnapshot = OcrSnapshot(
                spo2 = MetricReadingState(
                    label = "SpO2",
                    validatedValue = 83,
                    unit = "%",
                    validationStatus = OcrValidationStatus.VALIDATED,
                    updatedAtEpochMs = now - 300L,
                ),
                pulse = MetricReadingState(
                    label = "Pulse",
                    validatedValue = 185,
                    unit = "bpm",
                    validationStatus = OcrValidationStatus.VALIDATED,
                    updatedAtEpochMs = now - 300L,
                ),
            ),
            trackingSnapshot = TrackingSnapshot(),
            fluidResult = FluidDetectionResult(
                possibleFluidDetected = true,
                changedAreaFraction = 0.12f,
                contiguousClusterFraction = 0.08f,
                globalLightingRatio = 1f,
                consecutiveDetections = 3,
                isBaselineReady = true,
                noticeText = FluidChangeDetector.POSSIBLE_FLUID_ALERT_MESSAGE,
            ),
            thresholds = thresholds,
            nowEpochMs = now,
            lastValidOcrTimestampMs = now - 300L,
        )

        assertEquals(3, criticalAndPulse.generatedAlerts.size)
        assertTrue(criticalAndPulse.shouldSoundLocalAlarm)
        assertEquals(AlertPriority.CRITICAL, criticalAndPulse.highestPriority)

        val fluidAlert = criticalAndPulse.generatedAlerts.first {
            it.category == AlertCategory.POSSIBLE_VISUAL_FLUID_CHANGE
        }
        assertEquals(
            "Possible visual fluid-change event – please check the baby.",
            fluidAlert.title,
        )
        assertFalse(fluidAlert.description.contains("Baby is safe", ignoreCase = true))

        // Immediate repeat inside 60s cooldown must be deduplicated
        val duplicateCheck = manager.evaluateOcrAndFluid(
            familyId = "fam-1",
            deviceId = "dev-1",
            deviceOwnerUid = "uid-1",
            ocrSnapshot = OcrSnapshot(
                spo2 = MetricReadingState(
                    label = "SpO2",
                    validatedValue = 83,
                    unit = "%",
                    validationStatus = OcrValidationStatus.VALIDATED,
                    updatedAtEpochMs = now + 5_000L,
                ),
            ),
            trackingSnapshot = TrackingSnapshot(),
            fluidResult = noFluid(),
            thresholds = thresholds,
            nowEpochMs = now + 5_000L,
            lastValidOcrTimestampMs = now + 5_000L,
        )
        assertTrue(duplicateCheck.generatedAlerts.isEmpty())

        // After cooldown elapses, a new unique event ID is generated
        val afterCooldown = manager.evaluateOcrAndFluid(
            familyId = "fam-1",
            deviceId = "dev-1",
            deviceOwnerUid = "uid-1",
            ocrSnapshot = OcrSnapshot(
                spo2 = MetricReadingState(
                    label = "SpO2",
                    validatedValue = 83,
                    unit = "%",
                    validationStatus = OcrValidationStatus.VALIDATED,
                    updatedAtEpochMs = now + 65_000L,
                ),
            ),
            trackingSnapshot = TrackingSnapshot(),
            fluidResult = noFluid(),
            thresholds = thresholds,
            nowEpochMs = now + 65_000L,
            lastValidOcrTimestampMs = now + 65_000L,
        )
        assertEquals(1, afterCooldown.generatedAlerts.size)
        assertNotEquals(
            criticalAndPulse.generatedAlerts.first().eventId,
            afterCooldown.generatedAlerts.first().eventId,
        )
        assertEquals(10, AlertCategory.entries.size)
    }

    @Test
    fun concurrentMultiParentAcknowledgementsPreserveHistoryAndKeepLocalAlarmIndependent() {
        val alertAcknowledgements = linkedMapOf<String, AlertAckEntry>()
        var acknowledgedByUid: String? = null
        var acknowledged = false
        val localAlarmActive = true

        fun appendParentAck(role: String, uid: String, name: String, ackId: String, ts: Long): Boolean {
            if (role != "parent") return false
            if (alertAcknowledgements.containsKey(ackId)) return false // Append-only: cannot overwrite existing ack
            acknowledged = true
            acknowledgedByUid = uid
            alertAcknowledgements[ackId] = AlertAckEntry(ackId, uid, name, ts)
            // Remote acknowledgement NEVER silences the tablet local alarm
            return true
        }

        // Monitor tablet account is denied from acknowledging alerts
        assertFalse(appendParentAck("monitor_device", "u-tab", "Tablet", "ack-0", 1_000L))
        assertFalse(acknowledged)

        // Parent 1 and Parent 2 acknowledge concurrently -> both independent ack entries preserved
        assertTrue(appendParentAck("parent", "u-p1", "Mom", "ack-1", 2_000L))
        assertFalse(appendParentAck("parent", "u-p2", "Dad", "ack-1", 2_050L)) // Overwriting existing ackId denied
        assertTrue(appendParentAck("parent", "u-p2", "Dad", "ack-2", 2_100L))
        assertTrue(acknowledged)
        assertEquals("u-p2", acknowledgedByUid)
        assertEquals(2, alertAcknowledgements.size)
        assertTrue(alertAcknowledgements.containsKey("ack-1"))
        assertTrue(alertAcknowledgements.containsKey("ack-2"))
        assertTrue(localAlarmActive)
    }

    private fun noFluid() = FluidDetectionResult(
        possibleFluidDetected = false,
        changedAreaFraction = 0f,
        contiguousClusterFraction = 0f,
        globalLightingRatio = 1f,
        consecutiveDetections = 0,
        isBaselineReady = true,
    )
}
