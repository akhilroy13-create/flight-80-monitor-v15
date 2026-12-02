package com.flight80.monitor.data.local

import com.flight80.monitor.alerts.NotificationDeliveryState
import com.flight80.monitor.alerts.SharedAlertRecord
import com.flight80.monitor.alerts.SyncStatus

/**
 * Durable offline-first queue contract for monitoring alerts and notification deduplication.
 * Preserves original [SharedAlertRecord.createdAtEpochMs], [SharedAlertRecord.eventId], and
 * [SharedAlertRecord.dbSynced] independently across app restarts, device reboots, sign-outs,
 * and partial FCM push retries.
 */
interface LocalEventQueueStore {
    fun enqueueIfAbsent(record: SharedAlertRecord): Boolean
    fun getPendingForSync(limit: Int = 50): List<SharedAlertRecord>
    fun getAllRecent(limit: Int = 100): List<SharedAlertRecord>
    fun findByEventId(eventId: String): SharedAlertRecord?
    fun markAlertSyncedInDb(eventId: String)
    fun markPartialDeliveryRetryable(eventId: String, detail: String)
    fun markSyncCompleted(
        eventId: String,
        deliveryState: NotificationDeliveryState,
        detail: String = "",
    )
    fun markSyncFailed(eventId: String, errorMessage: String)
    fun markAuthBlocked(eventId: String, errorMessage: String)
    fun requeueAuthBlocked(): Int
    fun updateAcknowledgementFromCloud(
        eventId: String,
        acknowledged: Boolean,
        acknowledgedByUid: String?,
        acknowledgedByName: String?,
        acknowledgedAtEpochMs: Long?,
    )
    fun pendingCount(): Int

    /**
     * Records a received FCM notification ID to prevent duplicate notification banners.
     * Returns true if this [eventId] had not been displayed previously.
     */
    fun markNotificationDisplayedIfNew(eventId: String, receivedAtEpochMs: Long): Boolean
}

/**
 * Deterministic in-memory implementation used by JVM unit tests.
 */
class InMemoryEventQueueStore : LocalEventQueueStore {
    private val records = linkedMapOf<String, SharedAlertRecord>()
    private val displayedNotifications = linkedMapOf<String, Long>()

    @Synchronized
    override fun enqueueIfAbsent(record: SharedAlertRecord): Boolean {
        if (records.containsKey(record.eventId)) return false
        records[record.eventId] = record
        return true
    }

    @Synchronized
    override fun getPendingForSync(limit: Int): List<SharedAlertRecord> =
        records.values
            .filter {
                it.syncStatus == SyncStatus.PENDING ||
                    it.syncStatus == SyncStatus.FAILED ||
                    it.syncStatus == SyncStatus.SYNCED_ALERT_ONLY ||
                    it.syncStatus == SyncStatus.PARTIAL_DELIVERY
            }
            .sortedBy { it.createdAtEpochMs }
            .take(limit)

    @Synchronized
    override fun getAllRecent(limit: Int): List<SharedAlertRecord> =
        records.values
            .sortedByDescending { it.createdAtEpochMs }
            .take(limit)

    @Synchronized
    override fun findByEventId(eventId: String): SharedAlertRecord? = records[eventId]

    @Synchronized
    override fun markAlertSyncedInDb(eventId: String) {
        val current = records[eventId] ?: return
        records[eventId] = current.copy(
            dbSynced = true,
            syncStatus = SyncStatus.SYNCED_ALERT_ONLY,
            lastSyncError = null,
        )
    }

    @Synchronized
    override fun markPartialDeliveryRetryable(eventId: String, detail: String) {
        val current = records[eventId] ?: return
        records[eventId] = current.copy(
            dbSynced = true,
            syncStatus = SyncStatus.PARTIAL_DELIVERY,
            notificationDeliveryState = NotificationDeliveryState.PARTIAL,
            notificationDetail = detail,
            retryCount = current.retryCount + 1,
            lastSyncError = detail,
        )
    }

    @Synchronized
    override fun markSyncCompleted(
        eventId: String,
        deliveryState: NotificationDeliveryState,
        detail: String,
    ) {
        val current = records[eventId] ?: return
        records[eventId] = current.copy(
            dbSynced = true,
            syncStatus = SyncStatus.COMPLETED,
            notificationDeliveryState = deliveryState,
            notificationDetail = detail,
            lastSyncError = null,
        )
    }

    @Synchronized
    override fun markSyncFailed(eventId: String, errorMessage: String) {
        val current = records[eventId] ?: return
        records[eventId] = current.copy(
            syncStatus = SyncStatus.FAILED,
            notificationDeliveryState = if (current.dbSynced && current.notificationDeliveryState == NotificationDeliveryState.PENDING) {
                NotificationDeliveryState.FAILED
            } else {
                current.notificationDeliveryState
            },
            retryCount = current.retryCount + 1,
            lastSyncError = errorMessage,
        )
    }

    @Synchronized
    override fun markAuthBlocked(eventId: String, errorMessage: String) {
        val current = records[eventId] ?: return
        records[eventId] = current.copy(
            syncStatus = SyncStatus.AUTH_BLOCKED,
            lastSyncError = errorMessage,
        )
    }

    @Synchronized
    override fun requeueAuthBlocked(): Int {
        var count = 0
        records.entries.forEach { (id, current) ->
            if (current.syncStatus == SyncStatus.AUTH_BLOCKED) {
                records[id] = current.copy(
                    syncStatus = if (current.dbSynced) SyncStatus.SYNCED_ALERT_ONLY else SyncStatus.PENDING,
                    lastSyncError = null,
                )
                count++
            }
        }
        return count
    }

    @Synchronized
    override fun updateAcknowledgementFromCloud(
        eventId: String,
        acknowledged: Boolean,
        acknowledgedByUid: String?,
        acknowledgedByName: String?,
        acknowledgedAtEpochMs: Long?,
    ) {
        val current = records[eventId] ?: return
        records[eventId] = current.copy(
            acknowledged = acknowledged,
            acknowledgedByUid = acknowledgedByUid,
            acknowledgedByName = acknowledgedByName,
            acknowledgedAtEpochMs = acknowledgedAtEpochMs,
        )
    }

    @Synchronized
    override fun pendingCount(): Int =
        records.values.count {
            it.syncStatus != SyncStatus.COMPLETED
        }

    @Synchronized
    override fun markNotificationDisplayedIfNew(eventId: String, receivedAtEpochMs: Long): Boolean {
        if (displayedNotifications.containsKey(eventId)) return false
        displayedNotifications[eventId] = receivedAtEpochMs
        return true
    }
}
