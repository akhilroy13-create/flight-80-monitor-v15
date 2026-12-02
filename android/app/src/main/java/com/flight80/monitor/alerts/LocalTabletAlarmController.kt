package com.flight80.monitor.alerts

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Triggers audible and haptic alarms locally on the monitoring tablet without requiring internet.
 * Remote parent acknowledgement NEVER calls [silenceLocalAlarm]; only physical interaction on
 * the monitoring tablet stops the local alarm.
 */
class LocalTabletAlarmController(context: Context) {
    private val appContext = context.applicationContext

    private val _isAlarmActive = MutableStateFlow(false)
    val isAlarmActive: StateFlow<Boolean> = _isAlarmActive.asStateFlow()

    private val _activeAlarmPriority = MutableStateFlow<AlertPriority?>(null)
    val activeAlarmPriority: StateFlow<AlertPriority?> = _activeAlarmPriority.asStateFlow()

    private var activeRingtone: Ringtone? = null

    fun triggerAlarm(
        priority: AlertPriority,
        soundEnabled: Boolean,
        vibrationEnabled: Boolean,
    ) {
        _isAlarmActive.value = true
        val currentRank = _activeAlarmPriority.value?.rank ?: 0
        if (priority.rank >= currentRank) {
            _activeAlarmPriority.value = priority
        }

        if (soundEnabled) {
            playAlarmTone(priority)
        }
        if (vibrationEnabled) {
            triggerVibration(priority)
        }
    }

    fun silenceLocalAlarm() {
        runCatching {
            activeRingtone?.stop()
        }
        activeRingtone = null
        cancelVibration()
        _isAlarmActive.value = false
        _activeAlarmPriority.value = null
    }

    private fun playAlarmTone(priority: AlertPriority) {
        if (activeRingtone?.isPlaying == true) return
        val toneType = if (priority.rank >= AlertPriority.HIGH.rank) {
            RingtoneManager.TYPE_ALARM
        } else {
            RingtoneManager.TYPE_NOTIFICATION
        }
        val uri = RingtoneManager.getDefaultUri(toneType)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: return

        runCatching {
            val ringtone = RingtoneManager.getRingtone(appContext, uri)
            if (ringtone != null) {
                ringtone.audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ringtone.isLooping = priority.rank >= AlertPriority.HIGH.rank
                }
                ringtone.play()
                activeRingtone = ringtone
            }
        }
    }

    private fun triggerVibration(priority: AlertPriority) {
        val vibrator = resolveVibrator() ?: return
        if (!vibrator.hasVibrator()) return

        val pattern = if (priority.rank >= AlertPriority.HIGH.rank) {
            longArrayOf(0, 450, 220, 450, 220, 450)
        } else {
            longArrayOf(0, 280, 160, 280)
        }
        runCatching {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    }

    private fun cancelVibration() {
        runCatching {
            resolveVibrator()?.cancel()
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            manager?.defaultVibrator
        } else {
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }
}
