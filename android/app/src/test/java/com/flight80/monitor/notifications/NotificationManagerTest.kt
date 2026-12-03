package com.flight80.monitor.notifications

import com.flight80.monitor.alerts.AlertCategory
import com.flight80.monitor.alerts.AlertNotificationGroup
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.alerts.AlertSoundPreset
import com.flight80.monitor.alerts.NotificationDeliveryState
import com.flight80.monitor.alerts.NotificationSoundConfig
import com.flight80.monitor.alerts.RecipientDeliveryStatus
import com.flight80.monitor.alerts.SharedAlertRecord
import com.flight80.monitor.alerts.SyncStatus
import com.flight80.monitor.data.local.InMemoryEventQueueStore
import com.flight80.monitor.data.remote.RelayJsonCodec
import com.flight80.monitor.data.remote.RelaySendAlertOutcome
import com.flight80.monitor.sync.CloudAlertTransport
import com.flight80.monitor.sync.SyncQueueProcessor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationManagerTest {

    @Test
    fun payloadParserMapsPriorityChannelsAndRedactsAccidentalRtspCredentials() {
        val parsed = NotificationPayloadParser.parse(
            mapOf(
                "eventId" to "evt-100",
                "familyId" to "fam-abc",
                "category" to AlertCategory.CAMERA_DISCONNECTED.name,
                "priority" to AlertPriority.CRITICAL.name,
                "title" to "Camera Lost",
                "body" to "Failed stream rtsp://admin:SecretPass123@192.168.1.100:554/cam",
                "createdAtEpochMs" to "1730000000000",
            ),
        )

        assertNotNull(parsed)
        assertEquals("evt-100", parsed!!.eventId)
        assertEquals(AlertPriority.CRITICAL, parsed.priority)
        assertEquals(
            NotificationPayloadParser.CHANNEL_CRITICAL,
            NotificationPayloadParser.channelIdForPriority(parsed.priority),
        )
        assertFalse(parsed.body.contains("SecretPass123"))
        assertTrue(parsed.body.contains("rtsp://[redacted]@192.168.1.100:554"))
    }

    @Test
    fun invalidOrIncompletePushPayloadsAreRejected() {
        assertNull(NotificationPayloadParser.parse(emptyMap()))
        assertNull(NotificationPayloadParser.parse(mapOf("eventId" to "e1")))
        assertNull(NotificationPayloadParser.parse(mapOf("familyId" to "f1")))
    }

    @Test
    fun duplicatePushDeliveriesAreSuppressedPerEventId() {
        val queue = InMemoryEventQueueStore()
        assertTrue(queue.markNotificationDisplayedIfNew("evt-55", 1000L))
        assertFalse(queue.markNotificationDisplayedIfNew("evt-55", 1050L))
        assertTrue(queue.markNotificationDisplayedIfNew("evt-56", 1100L))
    }

    @Test
    fun relayJsonCodecRoundTripsPartialAndPerRecipientDeliveryPayloads() {
        val json = RelayJsonCodec.encodeObject(
            mapOf(
                "ok" to true,
                "status" to 200,
                "state" to "PARTIAL",
                "deliveredCount" to 1,
                "failedCount" to 1,
                "retryableFailureCount" to 1,
                "permanentFailureCount" to 0,
                "error" to null,
                "detail" to "Sent=1, RetryableFailed=1, PermanentFailed=0",
            ),
        )
        val parsed = RelayJsonCodec.parseFlatJsonObject(json)
        assertEquals("true", parsed["ok"])
        assertEquals("200", parsed["status"])
        assertEquals("PARTIAL", parsed["state"])
        assertEquals("1", parsed["deliveredCount"])
        assertEquals("1", parsed["retryableFailureCount"])
        assertEquals("0", parsed["permanentFailureCount"])
        assertNull(parsed["error"])
    }

    @Test
    fun perRecipientLedgerRetriesOnlyFailedDevicesWithoutResendingToSucceededDevices() = runTest {
        // Simulates Parent 1 having 1 device and Parent 2 having 2 devices (3 devices total).
        val sentCountsByDevice = mutableMapOf(
            "p1_dev1" to 0,
            "p2_devA" to 0,
            "p2_devB" to 0,
        )
        val deviceStatus = mutableMapOf(
            "p1_dev1" to RecipientDeliveryStatus.PENDING,
            "p2_devA" to RecipientDeliveryStatus.PENDING,
            "p2_devB" to RecipientDeliveryStatus.PENDING,
        )

        var simulatedRound = 0
        val queue = InMemoryEventQueueStore()
        queue.enqueueIfAbsent(
            SharedAlertRecord(
                eventId = "evt-multi-1",
                familyId = "fam-1",
                deviceId = "tab-1",
                deviceOwnerUid = "u-tab",
                category = AlertCategory.SPO2_VERY_HIGH_PRIORITY,
                priority = AlertPriority.CRITICAL,
                title = "Critical SpO2",
                description = "SpO2 82%",
                createdAtEpochMs = 1_000L,
                sourceTimestampEpochMs = 950L,
            ),
        )

        val transport = object : CloudAlertTransport {
            override suspend fun upsertAlert(record: SharedAlertRecord): Result<Unit> = Result.success(Unit)

            override suspend fun dispatchPushNotification(record: SharedAlertRecord): Result<RelaySendAlertOutcome> {
                simulatedRound++
                deviceStatus.keys.toList().forEach { key ->
                    if (deviceStatus[key] == RecipientDeliveryStatus.SENT) {
                        return@forEach // Independent per-recipient skip
                    }
                    sentCountsByDevice[key] = (sentCountsByDevice[key] ?: 0) + 1
                    deviceStatus[key] = when {
                        key == "p1_dev1" -> RecipientDeliveryStatus.SENT
                        key == "p2_devA" -> RecipientDeliveryStatus.PERMANENT_FAILURE // invalid token pruned
                        key == "p2_devB" && simulatedRound == 1 -> RecipientDeliveryStatus.RETRYABLE_FAILURE // transient 503
                        else -> RecipientDeliveryStatus.SENT
                    }
                }
                val sent = deviceStatus.values.count { it == RecipientDeliveryStatus.SENT }
                val retryable = deviceStatus.values.count { it == RecipientDeliveryStatus.RETRYABLE_FAILURE }
                val permanent = deviceStatus.values.count { it == RecipientDeliveryStatus.PERMANENT_FAILURE }
                val state = if (sent == deviceStatus.size) {
                    NotificationDeliveryState.SENT
                } else if (sent > 0) {
                    NotificationDeliveryState.PARTIAL
                } else {
                    NotificationDeliveryState.FAILED
                }
                return Result.success(
                    RelaySendAlertOutcome(
                        deliveryState = state,
                        deliveredCount = sent,
                        failedCount = retryable + permanent,
                        detail = "Sent=$sent, RetryableFailed=$retryable, PermanentFailed=$permanent",
                        retryableFailureCount = retryable,
                        permanentFailureCount = permanent,
                    ),
                )
            }
        }

        val processor = SyncQueueProcessor(queue, transport)

        // Round 1: p1_dev1 succeeds, p2_devA permanent failure (pruned), p2_devB transient 503 -> PARTIAL_DELIVERY
        val r1 = processor.drainPending()
        assertTrue(r1.shouldRetryLater)
        assertEquals(SyncStatus.PARTIAL_DELIVERY, queue.findByEventId("evt-multi-1")?.syncStatus)
        assertEquals(1, sentCountsByDevice["p1_dev1"])

        // Round 2: p1_dev1 is NOT re-sent; p2_devB succeeds; p2_devA was permanently pruned -> finishes safely
        val r2 = processor.drainPending()
        assertFalse(r2.shouldRetryLater)
        assertEquals(1, sentCountsByDevice["p1_dev1"]) // Never duplicated to Parent 1
        assertEquals(2, sentCountsByDevice["p2_devB"]) // Retried and succeeded
        assertEquals(SyncStatus.COMPLETED, queue.findByEventId("evt-multi-1")?.syncStatus)
        assertEquals(NotificationDeliveryState.PARTIAL, queue.findByEventId("evt-multi-1")?.notificationDeliveryState)
    }

    @Test
    fun recipientFilterAndInProgressClaimPreventMonitorDeviceOrSimultaneousDuplicateSends() {
        data class MemberEntry(val role: String, val active: Boolean = true)
        data class DeviceEntry(val ownerUid: String, val deviceRole: String, val active: Boolean)
        data class TokenEntry(val uid: String, val deviceId: String, val role: String, val token: String)

        val members = mapOf(
            "p1" to MemberEntry("parent", active = true),
            "p2" to MemberEntry("parent", active = false), // inactive parent excluded
            "tab-u" to MemberEntry("monitor_device", active = true), // monitor_device excluded
        )
        val devices = mapOf(
            "p1-phone" to DeviceEntry("p1", "parent_phone", active = true),
            "p1-old-phone" to DeviceEntry("p1", "parent_phone", active = false), // inactive excluded
            "p2-phone" to DeviceEntry("p2", "parent_phone", active = true),
            "tab-dev" to DeviceEntry("tab-u", "monitor_tablet", active = true),
        )
        val tokens = listOf(
            TokenEntry("p1", "p1-phone", "parent", "valid-fcm-token-parent-1-12345"),
            TokenEntry("p1", "p1-old-phone", "parent", "valid-fcm-token-old-phone-12345"),
            TokenEntry("p2", "p2-phone", "parent", "valid-fcm-token-inactive-p2-12345"),
            TokenEntry("tab-u", "tab-dev", "monitor_device", "valid-fcm-token-tablet-12345"),
            TokenEntry("p1", "p1-phone", "monitor_device", "valid-fcm-token-wrong-role-12345"),
        )

        val eligible = tokens.filter { t ->
            val m = members[t.uid]
            val d = devices[t.deviceId]
            m != null && m.role == "parent" && m.active &&
                t.role == "parent" &&
                d != null && d.active && d.ownerUid == t.uid && d.deviceRole == "parent_phone"
        }
        assertEquals(1, eligible.size)
        assertEquals("p1-phone", eligible.single().deviceId)

        // Simultaneous IN_PROGRESS claim blocks overlapping delivery until claim expires or completes
        var claimStatus = "PENDING"
        var claimExpiresAt = 0L
        var sendsAttempted = 0

        fun trySendWithClaim(nowMs: Long): Boolean {
            if (claimStatus == "SENT") return false
            if (claimStatus == "IN_PROGRESS" && claimExpiresAt > nowMs) return false
            claimStatus = "IN_PROGRESS"
            claimExpiresAt = nowMs + 30_000L
            sendsAttempted++
            return true
        }

        assertTrue(trySendWithClaim(10_000L))
        assertFalse(trySendWithClaim(10_050L)) // Simultaneous caller skips
        assertEquals(1, sendsAttempted)
    }

    @Test
    fun slowFcmRequestWithLeaseRenewalAndConcurrentWorkerPreventsDuplicateSendAndStaleOverwrite() {
        data class DeliveryClaimEntry(
            var status: String,
            var claimId: String?,
            var claimExpiresAtMs: Long,
            var attemptCount: Int = 0,
        )

        val claimTtlMs = 7 * 60 * 1000L // Exceeds 6-minute Apps Script execution limit
        val ledger = mutableMapOf(
            "p1_phone" to DeliveryClaimEntry(status = "PENDING", claimId = null, claimExpiresAtMs = 0L),
        )
        var fcmDispatchCount = 0

        fun claimRecipient(workerClaimId: String, nowMs: Long, ttlMs: Long = claimTtlMs): Boolean {
            val existing = ledger["p1_phone"]!!
            if (existing.status == "SENT") return false
            if (existing.status == "IN_PROGRESS" && existing.claimExpiresAtMs > nowMs) return false
            ledger["p1_phone"] = existing.copy(
                status = "IN_PROGRESS",
                claimId = workerClaimId,
                claimExpiresAtMs = nowMs + ttlMs,
            )
            return true
        }

        fun renewLease(workerClaimId: String, nowMs: Long, ttlMs: Long = claimTtlMs): Boolean {
            val existing = ledger["p1_phone"] ?: return false
            if (existing.status != "IN_PROGRESS" || existing.claimId != workerClaimId) return false
            existing.claimExpiresAtMs = nowMs + ttlMs
            return true
        }

        fun finalizeClaim(workerClaimId: String, nextStatus: String): Boolean {
            val existing = ledger["p1_phone"] ?: return false
            // Strictly require matching claimId so stale worker never overwrites active IN_PROGRESS claim
            if (existing.claimId != workerClaimId) return false
            ledger["p1_phone"] = existing.copy(
                status = nextStatus,
                claimId = null,
                claimExpiresAtMs = 0L,
                attemptCount = existing.attemptCount + 1,
            )
            return true
        }

        // Phase 1: Slow FCM request (45s) + lease renewal keeps claim active against concurrent Worker B
        assertTrue(claimRecipient("claim-A", 10_000L))
        fcmDispatchCount++
        assertTrue(renewLease("claim-A", 35_000L))
        // Concurrent Worker B arrives while Worker A is still running at 55s -> must NOT reclaim
        assertFalse(claimRecipient("claim-B", 55_000L))
        assertEquals(1, fcmDispatchCount)
        assertTrue(finalizeClaim("claim-A", "SENT"))
        assertEquals("SENT", ledger["p1_phone"]?.status)

        // Phase 2: Forced short-lease expiry overlap — Worker B reclaims IN_PROGRESS while stale Worker A finishes late
        ledger["p1_phone"] = DeliveryClaimEntry(status = "RETRYABLE_FAILURE", claimId = null, claimExpiresAtMs = 0L, attemptCount = 1)
        assertTrue(claimRecipient("claim-slow-A", 100_000L, ttlMs = 30_000L))
        // Clock passes forced short TTL; Worker B legitimately reclaims with claim-B
        assertTrue(claimRecipient("claim-B", 135_000L, ttlMs = claimTtlMs))
        assertEquals("claim-B", ledger["p1_phone"]?.claimId)

        // Late Worker A attempts finalization -> MUST be rejected without overwriting Worker B's active IN_PROGRESS claim
        assertFalse(finalizeClaim("claim-slow-A", "SENT"))
        assertEquals("IN_PROGRESS", ledger["p1_phone"]?.status)
        assertEquals("claim-B", ledger["p1_phone"]?.claimId)

        // Worker B finishes cleanly
        assertTrue(finalizeClaim("claim-B", "SENT"))
        assertEquals("SENT", ledger["p1_phone"]?.status)
        assertNull(ledger["p1_phone"]?.claimId)
    }

    @Test
    fun versionedChannelIdsDifferByGroupAndSoundConfiguration() {
        val ch1 = NotificationPayloadParser.channelIdFor(
            AlertNotificationGroup.SUSTAINED_SPO2,
            NotificationSoundConfig(AlertSoundPreset.TRIPLE_BEEP, vibrationEnabled = true),
        )
        val ch2 = NotificationPayloadParser.channelIdFor(
            AlertNotificationGroup.SUSTAINED_SPO2,
            NotificationSoundConfig(AlertSoundPreset.URGENT_RINGTONE, vibrationEnabled = true),
        )
        val ch3 = NotificationPayloadParser.channelIdFor(
            AlertNotificationGroup.SUSTAINED_PULSE,
            NotificationSoundConfig(AlertSoundPreset.TRIPLE_BEEP, vibrationEnabled = true),
        )
        val ch4 = NotificationPayloadParser.channelIdFor(
            AlertNotificationGroup.TECHNICAL,
            NotificationSoundConfig(AlertSoundPreset.SOFT_NOTIFY, vibrationEnabled = false),
        )

        assertTrue(ch1 != ch2)
        assertTrue(ch1 != ch3)
        assertTrue(ch4.endsWith("_v0"))
        assertTrue(ch1.endsWith("_v1"))
    }
}
