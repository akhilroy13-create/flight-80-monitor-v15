package com.flight80.monitor.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.flight80.monitor.alerts.NotificationDeliveryState
import com.flight80.monitor.alerts.SharedAlertRecord
import com.flight80.monitor.alerts.SyncStatus
import com.flight80.monitor.data.local.LocalEventQueueStore
import com.flight80.monitor.data.remote.RelaySendAlertOutcome
import java.util.concurrent.TimeUnit

class AuthBlockedSyncException(
    message: String,
    val statusCode: Int = 401,
) : IllegalStateException(message)

class PermanentRelayConfigException(
    message: String,
) : IllegalStateException(message)

sealed interface CloudAlertTransport {
    suspend fun upsertAlert(record: SharedAlertRecord): Result<Unit>
    suspend fun dispatchPushNotification(record: SharedAlertRecord): Result<RelaySendAlertOutcome>
}

data class SyncDrainSummary(
    val processedCount: Int,
    val completedCount: Int,
    val failedCount: Int,
    val shouldRetryLater: Boolean,
    val authBlockedCount: Int = 0,
)

/**
 * Pure-Kotlin offline-first sync processor that drains locally queued alerts in chronological order,
 * preserves original eventId and createdAtEpochMs, writes idempotently to Firebase Realtime Database
 * exactly once (tracked via [SharedAlertRecord.dbSynced]), handles partial FCM delivery retries
 * without repeating already-delivered recipients, and pauses permanent auth/permission errors
 * without infinite WorkManager retry loops.
 */
class SyncQueueProcessor(
    private val queueStore: LocalEventQueueStore,
    private val transport: CloudAlertTransport,
) {
    suspend fun drainPending(maxBatch: Int = 25): SyncDrainSummary {
        val pending = queueStore.getPendingForSync(maxBatch)
        if (pending.isEmpty()) {
            return SyncDrainSummary(0, 0, 0, shouldRetryLater = false, authBlockedCount = 0)
        }

        var completed = 0
        var failed = 0
        var authBlocked = 0

        for (record in pending) {
            val alreadyInDb = record.dbSynced ||
                record.syncStatus == SyncStatus.SYNCED_ALERT_ONLY ||
                record.syncStatus == SyncStatus.PARTIAL_DELIVERY

            // Step 1: Write alert idempotently to RTDB only if not already synced
            if (!alreadyInDb) {
                val dbResult = transport.upsertAlert(record)
                if (dbResult.isFailure) {
                    val err = dbResult.exceptionOrNull()
                    val msg = err?.message ?: "Firebase DB write failed."
                    if (isAuthOrPermissionFailure(err, msg)) {
                        queueStore.markAuthBlocked(record.eventId, msg)
                        authBlocked++
                    } else {
                        queueStore.markSyncFailed(record.eventId, msg)
                        failed++
                    }
                    continue
                }
                queueStore.markAlertSyncedInDb(record.eventId)
            }

            // Step 2: Dispatch FCM push via trusted Apps Script relay (handles PARTIAL retries safely)
            val pushResult = transport.dispatchPushNotification(record)
            if (pushResult.isSuccess) {
                val outcome = pushResult.getOrThrow()
                when (outcome.deliveryState) {
                    NotificationDeliveryState.SENT,
                    NotificationDeliveryState.NO_RECIPIENTS,
                    NotificationDeliveryState.NOT_CONFIGURED -> {
                        queueStore.markSyncCompleted(
                            eventId = record.eventId,
                            deliveryState = outcome.deliveryState,
                            detail = outcome.detail,
                        )
                        completed++
                    }

                    NotificationDeliveryState.PARTIAL -> {
                        if (outcome.retryableFailureCount > 0) {
                            queueStore.markPartialDeliveryRetryable(
                                eventId = record.eventId,
                                detail = outcome.detail,
                            )
                            failed++
                        } else {
                            queueStore.markSyncCompleted(
                                eventId = record.eventId,
                                deliveryState = NotificationDeliveryState.PARTIAL,
                                detail = outcome.detail,
                            )
                            completed++
                        }
                    }

                    NotificationDeliveryState.FAILED,
                    NotificationDeliveryState.PENDING -> {
                        if (outcome.retryableFailureCount > 0 || outcome.permanentFailureCount == 0) {
                            queueStore.markSyncFailed(record.eventId, outcome.detail)
                            failed++
                        } else {
                            queueStore.markSyncCompleted(
                                eventId = record.eventId,
                                deliveryState = NotificationDeliveryState.FAILED,
                                detail = outcome.detail,
                            )
                            completed++
                        }
                    }
                }
            } else {
                val err = pushResult.exceptionOrNull()
                val msg = err?.message ?: "Notification relay failed."
                if (err is PermanentRelayConfigException ||
                    msg.contains("Relay URL is not configured", ignoreCase = true)
                ) {
                    // Alert is safely persisted in RTDB for parents polling/listening; don't spin endlessly
                    queueStore.markSyncCompleted(
                        eventId = record.eventId,
                        deliveryState = NotificationDeliveryState.NOT_CONFIGURED,
                        detail = msg,
                    )
                    completed++
                } else if (isAuthOrPermissionFailure(err, msg)) {
                    queueStore.markAuthBlocked(record.eventId, msg)
                    authBlocked++
                } else {
                    queueStore.markSyncFailed(record.eventId, msg)
                    failed++
                }
            }
        }

        return SyncDrainSummary(
            processedCount = pending.size,
            completedCount = completed,
            failedCount = failed,
            shouldRetryLater = failed > 0,
            authBlockedCount = authBlocked,
        )
    }

    private fun isAuthOrPermissionFailure(err: Throwable?, message: String): Boolean {
        if (err is AuthBlockedSyncException) return true
        val lower = message.lowercase()
        return lower.contains("permission denied") ||
            lower.contains("permission_denied") ||
            lower.contains("unauthenticated") ||
            lower.contains("invalid or expired firebase id token") ||
            lower.contains("invalid, expired, or wrong-project firebase id token") ||
            lower.contains("not a member of this family") ||
            lower.contains("device is not an active authorized monitor tablet")
    }
}

/**
 * Schedules idempotent WorkManager sync and periodic tablet heartbeat jobs without duplicating work.
 */
object AlertSyncScheduler {
    private const val ALERT_SYNC_WORK_NAME = "flight80_alert_sync_unique"
    private const val HEARTBEAT_PERIODIC_WORK_NAME = "flight80_tablet_heartbeat_periodic"

    fun enqueueImmediateSync(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<AlertSyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            ALERT_SYNC_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    fun ensurePeriodicHeartbeatScheduled(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val periodicRequest = PeriodicWorkRequestBuilder<HeartbeatWorker>(
            15,
            TimeUnit.MINUTES,
        )
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            HEARTBEAT_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            periodicRequest,
        )
    }

    fun cancelHeartbeatWork(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(HEARTBEAT_PERIODIC_WORK_NAME)
    }
}
