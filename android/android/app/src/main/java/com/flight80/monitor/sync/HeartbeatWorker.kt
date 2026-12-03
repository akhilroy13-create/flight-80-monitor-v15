package com.flight80.monitor.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.flight80.monitor.auth.DeviceRole
import com.flight80.monitor.data.local.SqliteEventQueueStore
import com.flight80.monitor.data.remote.FirebaseFamilyRepository
import kotlinx.coroutines.flow.first

/**
 * Periodic background heartbeat safety net for paired monitoring tablets.
 */
class HeartbeatWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = FirebaseFamilyRepository.getInstance(applicationContext)
        if (!repo.isFirebaseConfigured() || repo.currentSessionOrNull() == null) {
            return Result.success()
        }

        val prefs = repo.preferencesStore.preferencesFlow.first()
        if (prefs.deviceRole != DeviceRole.MONITOR_TABLET || prefs.activeFamilyId.isBlank()) {
            return Result.success()
        }

        val pendingCount = SqliteEventQueueStore.getInstance(applicationContext).pendingCount()
        val appVersion = runCatching {
            val info = applicationContext.packageManager.getPackageInfo(applicationContext.packageName, 0)
            info.versionName ?: "0.1.0"
        }.getOrDefault("0.1.0")

        val ok = repo.writeHeartbeat(
            monitoringStatus = "BACKGROUND_IDLE",
            cameraConnectionState = "BACKGROUND",
            lastValidOcrTimestampMs = 0L,
            pendingSyncCount = pendingCount,
            connectivityStatus = currentConnectivityLabel(applicationContext),
            appVersion = appVersion,
            minUnchangedIntervalMs = 120_000L,
        )
        return if (ok) Result.success() else Result.retry()
    }

    companion object {
        fun currentConnectivityLabel(context: Context): String {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return "UNKNOWN"
            val network = cm.activeNetwork ?: return "OFFLINE"
            val caps = cm.getNetworkCapabilities(network) ?: return "OFFLINE"
            return when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI_CONNECTED"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR_CONNECTED"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET_CONNECTED"
                else -> "ONLINE"
            }
        }
    }
}
