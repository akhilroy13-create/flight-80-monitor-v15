package com.flight80.monitor.sync

import com.flight80.monitor.alerts.AlertCategory
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.alerts.NotificationDeliveryState
import com.flight80.monitor.alerts.SharedAlertRecord
import com.flight80.monitor.alerts.SyncStatus
import com.flight80.monitor.auth.DeviceHeartbeat
import com.flight80.monitor.auth.MonitoringDeviceHealth
import com.flight80.monitor.auth.MonitoringHealthEvaluator
import com.flight80.monitor.data.local.InMemoryEventQueueStore
import com.flight80.monitor.data.remote.RelaySendAlertOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineQueueAndHeartbeatTest {

    @Test
    fun offlineAlertsPersistOriginalTimestampSkipDuplicateDbUpsertAndHandlePartialRetry() = runTest {
        val queue = InMemoryEventQueueStore()
        val originalCreatedAt = 1_730_000_123_456L
        val record = SharedAlertRecord(
            eventId = "evt-offline-1",
            familyId = "fam-1",
            deviceId = "dev-tablet",
            deviceOwnerUid = "uid-tablet",
            category = AlertCategory.SPO2_HIGH_PRIORITY,
            priority = AlertPriority.HIGH,
            title = AlertCategory.SPO2_HIGH_PRIORITY.defaultTitle,
            description = "SpO2 88%",
            createdAtEpochMs = originalCreatedAt,
            sourceTimestampEpochMs = originalCreatedAt - 500L,
        )

        assertTrue(queue.enqueueIfAbsent(record))
        // Duplicate local enqueue of same eventId must be ignored
        assertFalse(queue.enqueueIfAbsent(record))
        assertEquals(1, queue.pendingCount())

        var dbWrites = 0
        var relayCalls = 0
        var failDb = true
        var relayMode = "FAIL" // FAIL -> PARTIAL -> SENT

        val transport = object : CloudAlertTransport {
            override suspend fun upsertAlert(record: SharedAlertRecord): Result<Unit> {
                dbWrites++
                return if (failDb) Result.failure(IllegalStateException("Offline")) else Result.success(Unit)
            }

            override suspend fun dispatchPushNotification(record: SharedAlertRecord): Result<RelaySendAlertOutcome> {
                relayCalls++
                return when (relayMode) {
                    "FAIL" -> Result.failure(IllegalStateException("Relay timeout"))
                    "PARTIAL" -> Result.success(
                        RelaySendAlertOutcome(
                            deliveryState = NotificationDeliveryState.PARTIAL,
                            deliveredCount = 1,
                            failedCount = 1,
                            detail = "Sent=1, RetryableFailed=1, PermanentFailed=0",
                            retryableFailureCount = 1,
                            permanentFailureCount = 0,
                        ),
                    )
                    else -> Result.success(
                        RelaySendAlertOutcome(
                            deliveryState = NotificationDeliveryState.SENT,
                            deliveredCount = 2,
                            failedCount = 0,
                            detail = "Sent=2, RetryableFailed=0, PermanentFailed=0",
                            retryableFailureCount = 0,
                            permanentFailureCount = 0,
                        ),
                    )
                }
            }
        }

        val processor = SyncQueueProcessor(queue, transport)

        // Attempt 1: Offline DB error -> stays FAILED with retryCount=1, dbSynced=false, relay not called
        val attempt1 = processor.drainPending()
        assertTrue(attempt1.shouldRetryLater)
        assertEquals(1, dbWrites)
        assertEquals(0, relayCalls)
        assertEquals(SyncStatus.FAILED, queue.findByEventId("evt-offline-1")?.syncStatus)
        assertFalse(queue.findByEventId("evt-offline-1")!!.dbSynced)

        // Attempt 2: DB comes online, relay still fails -> dbSynced=true preserved even while syncStatus=FAILED
        failDb = false
        val attempt2 = processor.drainPending()
        assertTrue(attempt2.shouldRetryLater)
        assertEquals(2, dbWrites)
        assertEquals(1, relayCalls)
        assertTrue(queue.findByEventId("evt-offline-1")!!.dbSynced)
        assertEquals(SyncStatus.FAILED, queue.findByEventId("evt-offline-1")?.syncStatus)

        // Attempt 3: DB write is NOT repeated; relay delivers to Parent 1 only (PARTIAL, retryable=1)
        relayMode = "PARTIAL"
        val attempt3 = processor.drainPending()
        assertTrue(attempt3.shouldRetryLater)
        assertEquals(2, dbWrites) // skipped redundant DB upsert
        assertEquals(2, relayCalls)
        val afterPartial = queue.findByEventId("evt-offline-1")!!
        assertEquals(SyncStatus.PARTIAL_DELIVERY, afterPartial.syncStatus)
        assertEquals(NotificationDeliveryState.PARTIAL, afterPartial.notificationDeliveryState)
        assertEquals(1, queue.pendingCount())

        // Attempt 4: Relay retry succeeds for Parent 2 -> COMPLETED, DB still not rewritten
        relayMode = "SENT"
        val attempt4 = processor.drainPending()
        assertFalse(attempt4.shouldRetryLater)
        assertEquals(1, attempt4.completedCount)
        assertEquals(2, dbWrites)
        assertEquals(3, relayCalls)
        val finalRecord = queue.findByEventId("evt-offline-1")!!
        assertEquals(SyncStatus.COMPLETED, finalRecord.syncStatus)
        assertEquals(NotificationDeliveryState.SENT, finalRecord.notificationDeliveryState)
        assertEquals(originalCreatedAt, finalRecord.createdAtEpochMs)
        assertEquals(0, queue.pendingCount())

        // Attempt 5: No remaining pending items -> zero network calls
        val attempt5 = processor.drainPending()
        assertEquals(0, attempt5.processedCount)
        assertEquals(3, relayCalls)
    }

    @Test
    fun permanentAuthErrorsPauseQueueWithoutSpinningAndResumeAfterReauthentication() = runTest {
        val queue = InMemoryEventQueueStore()
        val record = SharedAlertRecord(
            eventId = "evt-auth-1",
            familyId = "fam-1",
            deviceId = "dev-tablet",
            deviceOwnerUid = "uid-tablet",
            category = AlertCategory.CAMERA_DISCONNECTED,
            priority = AlertPriority.WARNING,
            title = AlertCategory.CAMERA_DISCONNECTED.defaultTitle,
            description = "Camera lost",
            createdAtEpochMs = 1_730_000_000_000L,
            sourceTimestampEpochMs = 1_730_000_000_000L,
        )
        queue.enqueueIfAbsent(record)

        var blockAuth = true
        var dbCalls = 0
        val transport = object : CloudAlertTransport {
            override suspend fun upsertAlert(record: SharedAlertRecord): Result<Unit> {
                dbCalls++
                return Result.success(Unit)
            }

            override suspend fun dispatchPushNotification(record: SharedAlertRecord): Result<RelaySendAlertOutcome> {
                return if (blockAuth) {
                    Result.failure(AuthBlockedSyncException("Invalid or expired Firebase ID token.", 401))
                } else {
                    Result.success(
                        RelaySendAlertOutcome(
                            deliveryState = NotificationDeliveryState.SENT,
                            deliveredCount = 2,
                            failedCount = 0,
                            detail = "Sent=2",
                        ),
                    )
                }
            }
        }

        val processor = SyncQueueProcessor(queue, transport)

        // Permanent 401 pauses queue in AUTH_BLOCKED and does NOT schedule WorkManager retry loop
        val blockedRun = processor.drainPending()
        assertFalse(blockedRun.shouldRetryLater)
        assertEquals(1, blockedRun.authBlockedCount)
        assertEquals(SyncStatus.AUTH_BLOCKED, queue.findByEventId("evt-auth-1")?.syncStatus)
        assertTrue(queue.findByEventId("evt-auth-1")!!.dbSynced)
        assertEquals(1, queue.pendingCount())

        // Calling drainPending before re-auth performs zero work (prevents battery/quota loop)
        val idleRun = processor.drainPending()
        assertEquals(0, idleRun.processedCount)
        assertEquals(1, dbCalls)

        // User re-authenticates -> requeueAuthBlocked restores SYNCED_ALERT_ONLY and drains cleanly
        blockAuth = false
        assertEquals(1, queue.requeueAuthBlocked())
        val resumedRun = processor.drainPending()
        assertFalse(resumedRun.shouldRetryLater)
        assertEquals(1, resumedRun.completedCount)
        assertEquals(1, dbCalls) // DB write still not duplicated
        assertEquals(SyncStatus.COMPLETED, queue.findByEventId("evt-auth-1")?.syncStatus)
        assertEquals(0, queue.pendingCount())
    }

    @Test
    fun heartbeatHealthEvaluatorReportsActivePotentiallyStaleAndOfflineAccurately() {
        val now = 1_000_000L
        assertEquals(
            MonitoringDeviceHealth.UNPAIRED,
            MonitoringHealthEvaluator.evaluate(null, now).health,
        )

        val recent = DeviceHeartbeat(
            deviceId = "dev-1",
            ownerUid = "u1",
            lastSeenEpochMs = now - 45_000L,
            appVersion = "0.1.0",
            monitoringStatus = "MONITORING_ACTIVE",
            cameraConnectionState = "CONNECTED",
            lastValidOcrTimestampMs = now - 1_000L,
            pendingSyncCount = 0,
            connectivityStatus = "WIFI_CONNECTED",
        )
        assertEquals(
            MonitoringDeviceHealth.ACTIVE,
            MonitoringHealthEvaluator.evaluate(recent, now).health,
        )

        // Missed one heartbeat (180s ago): marked Potentially Stale, not immediately Offline
        val stale = recent.copy(lastSeenEpochMs = now - 180_000L)
        assertEquals(
            MonitoringDeviceHealth.POTENTIALLY_STALE,
            MonitoringHealthEvaluator.evaluate(stale, now).health,
        )

        val expired = recent.copy(lastSeenEpochMs = now - 450_000L)
        assertEquals(
            MonitoringDeviceHealth.OFFLINE,
            MonitoringHealthEvaluator.evaluate(expired, now).health,
        )
    }
}
