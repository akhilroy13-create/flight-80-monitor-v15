package com.flight80.monitor.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.flight80.monitor.alerts.SharedAlertRecord
import com.flight80.monitor.data.local.SqliteEventQueueStore
import com.flight80.monitor.data.remote.FirebaseFamilyRepository
import com.flight80.monitor.data.remote.RelayResponse
import com.flight80.monitor.data.remote.RelaySendAlertOutcome
import com.flight80.monitor.data.remote.RepoResult
import kotlinx.coroutines.flow.first

/**
 * WorkManager worker draining the local SQLite offline queue into Firebase Realtime Database
 * and invoking the trusted Apps Script relay for parent FCM notifications.
 */
class AlertSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = FirebaseFamilyRepository.getInstance(applicationContext)
        val queue = SqliteEventQueueStore.getInstance(applicationContext)
        if (!repo.isFirebaseConfigured()) {
            return Result.failure()
        }
        if (repo.currentSessionOrNull() == null) {
            // Keep items safely in local SQLite without spinning WorkManager while signed out;
            // signIn() / verifyActiveSession() reschedules sync automatically.
            return Result.success()
        }

        val prefs = repo.preferencesStore.preferencesFlow.first()
        val transport = object : CloudAlertTransport {
            override suspend fun upsertAlert(record: SharedAlertRecord): kotlin.Result<Unit> {
                return when (val res = repo.upsertAlertIdempotent(record)) {
                    is RepoResult.Success -> kotlin.Result.success(Unit)
                    is RepoResult.Error -> {
                        val lower = res.message.lowercase()
                        if (lower.contains("permission") || lower.contains("unauthenticated") || lower.contains("sign in")) {
                            kotlin.Result.failure(AuthBlockedSyncException(res.message, 403))
                        } else {
                            kotlin.Result.failure(IllegalStateException(res.message))
                        }
                    }
                }
            }

            override suspend fun dispatchPushNotification(
                record: SharedAlertRecord,
            ): kotlin.Result<RelaySendAlertOutcome> {
                val relayUrl = prefs.relayUrl
                if (relayUrl.isBlank()) {
                    return kotlin.Result.failure(
                        PermanentRelayConfigException("Relay URL is not configured."),
                    )
                }
                val idToken = repo.getFreshIdToken()
                    ?: return kotlin.Result.failure(
                        AuthBlockedSyncException("Firebase session token unavailable. Sign in again.", 401),
                    )
                return when (
                    val resp = repo.relayClient.sendAlertNotification(
                        relayUrl = relayUrl,
                        idToken = idToken,
                        familyId = record.familyId,
                        eventId = record.eventId,
                        deviceId = record.deviceId,
                    )
                ) {
                    is RelayResponse.Success -> kotlin.Result.success(resp.data)
                    is RelayResponse.Error -> {
                        if (resp.httpOrRelayStatus == 401 || resp.httpOrRelayStatus == 403) {
                            kotlin.Result.failure(
                                AuthBlockedSyncException(resp.message, resp.httpOrRelayStatus),
                            )
                        } else {
                            kotlin.Result.failure(IllegalStateException(resp.message))
                        }
                    }
                }
            }
        }

        val summary = SyncQueueProcessor(queue, transport).drainPending()
        return when {
            summary.shouldRetryLater -> Result.retry()
            summary.authBlockedCount > 0 -> Result.failure()
            else -> Result.success()
        }
    }
}
