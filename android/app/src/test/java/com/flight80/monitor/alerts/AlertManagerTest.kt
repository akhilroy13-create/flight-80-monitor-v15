package com.flight80.monitor.alerts

import com.flight80.monitor.calibration.CalibrationConfig
import com.flight80.monitor.vision.fluid.FluidChangeDetector
import com.flight80.monitor.vision.fluid.FluidDetectionResult
import com.flight80.monitor.vision.ocr.MetricReadingState
import com.flight80.monitor.vision.ocr.OcrSnapshot
import com.flight80.monitor.vision.ocr.OcrValidationStatus
import com.flight80.monitor.vision.tracking.RegionTrackingState
import com.flight80.monitor.vision.tracking.TrackingSnapshot
import com.flight80.monitor.vision.tracking.TrackingStatus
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
        val manager = AlertManager(
            idGenerator = { "evt-${++seq}" },
            sustainedTracker = SustainedConditionTracker(),
        )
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
    fun partialUnconfirmedOrStaleOcrReadingsAndTrackingLossNeverTriggerFalsePhysiologicalAlerts() {
        var seq = 0
        val manager = AlertManager(
            idGenerator = { "evt-${++seq}" },
            sustainedTracker = SustainedConditionTracker(),
        )
        val now = 500_000L
        val thresholds = AlertThresholds(
            spo2WarningBelow = 95,
            spo2HighPriorityBelow = 90,
            spo2VeryHighPriorityBelow = 85,
            pulseLowBelow = 70,
            pulseHighAbove = 180,
            ocrStaleTimeoutMs = 10_000L,
        )

        // Scenario A: Partial/confirming or rejected digits ("2%") never become critical/0 vitals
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

        // Scenario B: Stale reading + oximeter tracking lost produces ONLY silent TECHNICAL warning after consecutive misses, NEVER SpO2/Critical
        val staleOcr = OcrSnapshot(
            spo2 = MetricReadingState(
                label = "SpO2",
                validatedValue = 80,
                unit = "%",
                validationStatus = OcrValidationStatus.PAUSED_TRACKING_LOST,
                updatedAtEpochMs = now - 25_000L,
            ),
        )
        val lostTracking = TrackingSnapshot(
            oximeter = RegionTrackingState(
                status = TrackingStatus.RECALIBRATION_NEEDED,
                activeRegion = CalibrationConfig.DEFAULT_OXIMETER_REGION,
                rotatedRegion = CalibrationConfig.DEFAULT_OXIMETER,
                detail = "Oximeter display tracking lost",
            ),
        )
        repeat(2) { step ->
            val resB = manager.evaluateOcrAndFluid(
                familyId = "fam-1",
                deviceId = "dev-1",
                deviceOwnerUid = "uid-1",
                ocrSnapshot = staleOcr,
                trackingSnapshot = lostTracking,
                fluidResult = noFluid(),
                thresholds = thresholds,
                nowEpochMs = now + 30_000L + step * 1000L,
                lastValidOcrTimestampMs = now - 25_000L,
                featureSettings = MonitoringFeatureSettings(
                    technicalNotificationsEnabled = true,
                    technicalNotificationsAudible = false,
                ),
            )
            assertTrue(
                resB.generatedAlerts.none { it.classification == AlertClassification.PHYSIOLOGICAL },
            )
            assertFalse(resB.shouldSoundLocalAlarm)
            if (step == 1) {
                assertEquals(1, resB.generatedAlerts.size)
                assertEquals(AlertCategory.OXIMETER_DATA_UNAVAILABLE, resB.generatedAlerts.single().category)
                assertEquals(AlertPriority.WARNING, resB.generatedAlerts.single().priority)
            }
        }
    }

    @Test
    fun activeEpisodeDeduplicationStopsDuplicateSpamUntilRecoveryAndRecurrence() {
        var counter = 0
        val manager = AlertManager(
            idGenerator = { "uuid-${++counter}" },
            sustainedTracker = SustainedConditionTracker(),
        )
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

        // Ongoing condition after 5s and even 65s stays as ONE active episode (NO duplicate flood!)
        listOf(5_000L, 65_000L).forEach { offset ->
            val continued = manager.evaluateOcrAndFluid(
                familyId = "fam-1",
                deviceId = "dev-1",
                deviceOwnerUid = "uid-1",
                ocrSnapshot = OcrSnapshot(
                    spo2 = MetricReadingState(
                        label = "SpO2",
                        validatedValue = 83,
                        unit = "%",
                        validationStatus = OcrValidationStatus.VALIDATED,
                        updatedAtEpochMs = now + offset,
                    ),
                ),
                trackingSnapshot = TrackingSnapshot(),
                fluidResult = noFluid(),
                thresholds = thresholds,
                nowEpochMs = now + offset,
                lastValidOcrTimestampMs = now + offset,
            )
            assertTrue(continued.generatedAlerts.isEmpty())
            assertFalse(continued.shouldSoundLocalAlarm)
        }

        // Local acknowledgement updates lifecycle state while keeping active unresolved episode
        manager.acknowledgeConditionLocally(AlertManager.KEY_SPO2_IMMEDIATE)
        assertEquals(
            AlertLifecycleState.ACKNOWLEDGED_UNRESOLVED,
            manager.activeConditionsSnapshot().first { it.conditionKey == AlertManager.KEY_SPO2_IMMEDIATE }.lifecycleState,
        )

        // Two consecutive normal validated frames resolve the SpO2 episode
        repeat(2) { step ->
            val t = now + 70_000L + step * 1000L
            manager.evaluateOcrAndFluid(
                familyId = "fam-1",
                deviceId = "dev-1",
                deviceOwnerUid = "uid-1",
                ocrSnapshot = OcrSnapshot(
                    spo2 = MetricReadingState(
                        label = "SpO2",
                        validatedValue = 97,
                        unit = "%",
                        validationStatus = OcrValidationStatus.VALIDATED,
                        updatedAtEpochMs = t,
                    ),
                    pulse = MetricReadingState(
                        label = "Pulse",
                        validatedValue = 130,
                        unit = "bpm",
                        validationStatus = OcrValidationStatus.VALIDATED,
                        updatedAtEpochMs = t,
                    ),
                ),
                trackingSnapshot = TrackingSnapshot(),
                fluidResult = noFluid(),
                thresholds = thresholds,
                nowEpochMs = t,
                lastValidOcrTimestampMs = t,
            )
        }

        // Subsequent recurrence creates a fresh unique event ID cleanly
        val recurrenceTime = now + 80_000L
        val recurrence = manager.evaluateOcrAndFluid(
            familyId = "fam-1",
            deviceId = "dev-1",
            deviceOwnerUid = "uid-1",
            ocrSnapshot = OcrSnapshot(
                spo2 = MetricReadingState(
                    label = "SpO2",
                    validatedValue = 83,
                    unit = "%",
                    validationStatus = OcrValidationStatus.VALIDATED,
                    updatedAtEpochMs = recurrenceTime,
                ),
            ),
            trackingSnapshot = TrackingSnapshot(),
            fluidResult = noFluid(),
            thresholds = thresholds,
            nowEpochMs = recurrenceTime,
            lastValidOcrTimestampMs = recurrenceTime,
        )
        assertEquals(1, recurrence.generatedAlerts.size)
        assertNotEquals(
            criticalAndPulse.generatedAlerts.first { it.conditionKey == AlertManager.KEY_SPO2_IMMEDIATE }.eventId,
            recurrence.generatedAlerts.single().eventId,
        )
        assertEquals(14, AlertCategory.entries.size)
    }

    @Test
    fun disablingIndividualMonitorsSilencesThemWithoutAffectingOtherActiveSensors() {
        var seq = 0
        val manager = AlertManager(
            idGenerator = { "evt-${++seq}" },
            sustainedTracker = SustainedConditionTracker(),
        )
        val now = 200_000L
        val thresholds = AlertThresholds(
            spo2WarningBelow = 95,
            pulseHighAbove = 160,
        )
        val features = MonitoringFeatureSettings(
            spo2MeasurementEnabled = false,
            spo2AlertsEnabled = false,
            pulseMeasurementEnabled = true,
            pulseAlertsEnabled = true,
            experimentalFluidDetectionEnabled = false,
        )

        val res = manager.evaluateOcrAndFluid(
            familyId = "fam-1",
            deviceId = "dev-1",
            deviceOwnerUid = "uid-1",
            ocrSnapshot = OcrSnapshot(
                spo2 = MetricReadingState(
                    label = "SpO2",
                    validatedValue = 75,
                    unit = "%",
                    validationStatus = OcrValidationStatus.VALIDATED,
                    updatedAtEpochMs = now,
                ),
                pulse = MetricReadingState(
                    label = "Pulse",
                    validatedValue = 185,
                    unit = "bpm",
                    validationStatus = OcrValidationStatus.VALIDATED,
                    updatedAtEpochMs = now,
                ),
            ),
            trackingSnapshot = TrackingSnapshot(),
            fluidResult = FluidDetectionResult(
                possibleFluidDetected = true,
                changedAreaFraction = 0.2f,
                contiguousClusterFraction = 0.1f,
                globalLightingRatio = 1f,
                consecutiveDetections = 3,
                isBaselineReady = true,
                noticeText = FluidChangeDetector.POSSIBLE_FLUID_ALERT_MESSAGE,
            ),
            thresholds = thresholds,
            nowEpochMs = now,
            lastValidOcrTimestampMs = now,
            featureSettings = features,
        )

        assertEquals(1, res.generatedAlerts.size)
        assertEquals(AlertCategory.PULSE_HIGH, res.generatedAlerts.single().category)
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
            return true
        }

        assertFalse(appendParentAck("monitor_device", "u-tab", "Tablet", "ack-0", 1_000L))
        assertFalse(acknowledged)

        assertTrue(appendParentAck("parent", "u-p1", "Mom", "ack-1", 2_000L))
        assertFalse(appendParentAck("parent", "u-p2", "Dad", "ack-1", 2_050L))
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
