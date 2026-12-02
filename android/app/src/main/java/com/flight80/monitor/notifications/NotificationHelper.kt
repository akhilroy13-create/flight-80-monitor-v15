package com.flight80.monitor.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.flight80.monitor.MainActivity
import com.flight80.monitor.R
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.data.local.SqliteEventQueueStore

/**
 * Configures Android 13+ notification channels and renders deduplicated alert push notifications
 * that deep-link directly to the matching shared alert detail screen.
 */
object NotificationHelper {
    const val EXTRA_EVENT_ID = "flight80_extra_event_id"
    const val EXTRA_FAMILY_ID = "flight80_extra_family_id"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        val alarmSoundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val notifySoundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val alarmAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val critical = NotificationChannel(
            NotificationPayloadParser.CHANNEL_CRITICAL,
            "Critical Baby & Oximeter Alerts",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Urgent Flight-80 SpO2 and monitoring alerts."
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 450, 200, 450, 200, 450)
            setSound(alarmSoundUri, alarmAttrs)
        }

        val high = NotificationChannel(
            NotificationPayloadParser.CHANNEL_HIGH_PRIORITY,
            "High-Priority Monitoring Alerts",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Pulse, high-priority SpO2, visual fluid notices, and offline alerts."
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 350, 180, 350)
            setSound(notifySoundUri, alarmAttrs)
        }

        val standard = NotificationChannel(
            NotificationPayloadParser.CHANNEL_STANDARD,
            "Warning & Camera Status Alerts",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Warning thresholds, camera disconnects, and oximeter status."
            enableVibration(true)
        }

        manager.createNotificationChannels(listOf(critical, high, standard))
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun showPushAlert(
        context: Context,
        alert: ParsedPushAlert,
        soundEnabled: Boolean = true,
        vibrationEnabled: Boolean = true,
    ): Boolean {
        ensureChannels(context)
        if (!hasNotificationPermission(context)) {
            return false
        }

        val queueStore = SqliteEventQueueStore.getInstance(context)
        if (!queueStore.markNotificationDisplayedIfNew(alert.eventId, System.currentTimeMillis())) {
            return false // Duplicate FCM delivery suppressed
        }

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_EVENT_ID, alert.eventId)
            putExtra(EXTRA_FAMILY_ID, alert.familyId)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            alert.eventId.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val channelId = NotificationPayloadParser.channelIdForPriority(alert.priority)
        val compatPriority = when (alert.priority) {
            AlertPriority.CRITICAL -> NotificationCompat.PRIORITY_MAX
            AlertPriority.HIGH -> NotificationCompat.PRIORITY_HIGH
            AlertPriority.WARNING -> NotificationCompat.PRIORITY_DEFAULT
            AlertPriority.LOW -> NotificationCompat.PRIORITY_LOW
        }

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(alert.title)
            .setContentText(alert.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.body))
            .setPriority(compatPriority)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        if (!soundEnabled && !vibrationEnabled) {
            builder.setSilent(true)
        }

        return runCatching {
            NotificationManagerCompat.from(context).notify(alert.eventId.hashCode(), builder.build())
            true
        }.getOrDefault(false)
    }
}
