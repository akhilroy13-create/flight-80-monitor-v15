package com.flight80.monitor.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.flight80.monitor.MainActivity
import com.flight80.monitor.R
import com.flight80.monitor.alerts.AlertClassification
import com.flight80.monitor.alerts.AlertNotificationGroup
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.alerts.AlertSoundPreferences
import com.flight80.monitor.alerts.AlertSoundPreset
import com.flight80.monitor.alerts.LocalTabletAlarmController
import com.flight80.monitor.data.local.SqliteEventQueueStore

/**
 * Configures Android notification channels with versioned channel IDs per alert group & sound
 * selection (avoiding silent failure from Android 8+ NotificationChannel immutability), and renders
 * deduplicated alert push notifications that deep-link to alert details.
 */
object NotificationHelper {
    const val EXTRA_EVENT_ID = "flight80_extra_event_id"
    const val EXTRA_FAMILY_ID = "flight80_extra_family_id"

    fun ensureChannels(
        context: Context,
        soundPreferences: AlertSoundPreferences = AlertSoundPreferences(),
    ) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        val alarmAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val notifyAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val activeChannelIds = mutableSetOf<String>()
        val channels = AlertNotificationGroup.entries.map { group ->
            val cfg = soundPreferences.forGroup(group)
            val id = NotificationPayloadParser.channelIdFor(group, cfg)
            activeChannelIds += id

            val importance = when (group) {
                AlertNotificationGroup.IMMEDIATE_PHYSIOLOGICAL,
                AlertNotificationGroup.SUSTAINED_SPO2,
                AlertNotificationGroup.SUSTAINED_PULSE,
                -> NotificationManager.IMPORTANCE_HIGH
                AlertNotificationGroup.VISUAL_MOVEMENT -> NotificationManager.IMPORTANCE_DEFAULT
                AlertNotificationGroup.TECHNICAL ->
                    if (cfg.soundPreset == AlertSoundPreset.SILENT) {
                        NotificationManager.IMPORTANCE_LOW
                    } else {
                        NotificationManager.IMPORTANCE_DEFAULT
                    }
            }

            NotificationChannel(id, group.label, importance).apply {
                description = group.description
                enableVibration(cfg.vibrationEnabled && cfg.soundPreset != AlertSoundPreset.SILENT)
                if (cfg.vibrationEnabled && cfg.soundPreset != AlertSoundPreset.SILENT) {
                    vibrationPattern = when (group) {
                        AlertNotificationGroup.TECHNICAL -> longArrayOf(0, 140, 100, 140)
                        AlertNotificationGroup.IMMEDIATE_PHYSIOLOGICAL -> longArrayOf(0, 450, 200, 450, 200, 450)
                        else -> longArrayOf(0, 300, 160, 300)
                    }
                }
                val soundUri = LocalTabletAlarmController.resolveRingtoneUri(context, cfg.soundPreset)
                val attrs = if (group == AlertNotificationGroup.IMMEDIATE_PHYSIOLOGICAL ||
                    cfg.soundPreset == AlertSoundPreset.ALARM_SIREN
                ) {
                    alarmAttrs
                } else {
                    notifyAttrs
                }
                if (soundUri != null && cfg.soundPreset != AlertSoundPreset.SILENT) {
                    setSound(soundUri, attrs)
                } else {
                    setSound(null, null)
                }
            }
        }

        // Prune stale previously-created versioned Flight-80 group channels so Settings doesn't clutter
        val prefixes = AlertNotificationGroup.entries.map { it.channelPrefix + "_" }
        runCatching {
            manager.notificationChannels.forEach { existing ->
                val eid = existing.id
                if (prefixes.any { eid.startsWith(it) } && eid !in activeChannelIds) {
                    manager.deleteNotificationChannel(eid)
                }
            }
        }

        manager.createNotificationChannels(channels)
    }

    fun openChannelSettings(
        context: Context,
        group: AlertNotificationGroup,
        soundPreferences: AlertSoundPreferences,
    ) {
        ensureChannels(context, soundPreferences)
        val channelId = NotificationPayloadParser.channelIdFor(group, soundPreferences.forGroup(group))
        val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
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
        soundPreferences: AlertSoundPreferences = AlertSoundPreferences(),
    ): Boolean {
        ensureChannels(context, soundPreferences)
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

        val group = alert.notificationGroup
        val channelId = NotificationPayloadParser.channelIdFor(group, soundPreferences.forGroup(group))
        val compatPriority = when (alert.priority) {
            AlertPriority.CRITICAL -> NotificationCompat.PRIORITY_MAX
            AlertPriority.HIGH -> NotificationCompat.PRIORITY_HIGH
            AlertPriority.WARNING -> NotificationCompat.PRIORITY_DEFAULT
            AlertPriority.LOW -> NotificationCompat.PRIORITY_LOW
        }
        val notifCategory = if (alert.category.classification == AlertClassification.PHYSIOLOGICAL) {
            NotificationCompat.CATEGORY_ALARM
        } else {
            NotificationCompat.CATEGORY_STATUS
        }

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(alert.title)
            .setContentText(alert.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.body))
            .setPriority(compatPriority)
            .setCategory(notifCategory)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        val groupConfig = soundPreferences.forGroup(group)
        if ((!soundEnabled && !vibrationEnabled) || groupConfig.soundPreset == AlertSoundPreset.SILENT) {
            builder.setSilent(true)
        }

        return runCatching {
            NotificationManagerCompat.from(context).notify(alert.eventId.hashCode(), builder.build())
            true
        }.getOrDefault(false)
    }
}
