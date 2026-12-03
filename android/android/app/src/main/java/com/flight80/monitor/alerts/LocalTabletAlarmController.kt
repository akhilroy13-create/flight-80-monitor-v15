package com.flight80.monitor.alerts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Triggers audible and haptic alerts locally on the monitoring tablet without requiring internet.
 * Supports distinct sound presets and vibration behavior per [AlertNotificationGroup]:
 * physiological alarms loop appropriately while technical/visual notices do not hijack
 * or loop as critical medical alarms.
 * Remote parent acknowledgements NEVER call [silenceLocalAlarm].
 */
class LocalTabletAlarmController(context: Context) {
    private val appContext = context.applicationContext

    private val _isAlarmActive = MutableStateFlow(false)
    val isAlarmActive: StateFlow<Boolean> = _isAlarmActive.asStateFlow()

    private val _activeAlarmPriority = MutableStateFlow<AlertPriority?>(null)
    val activeAlarmPriority: StateFlow<AlertPriority?> = _activeAlarmPriority.asStateFlow()

    private val _activeAlarmClassification = MutableStateFlow<AlertClassification?>(null)
    val activeAlarmClassification: StateFlow<AlertClassification?> = _activeAlarmClassification.asStateFlow()

    private var activeRingtone: Ringtone? = null
    private var activeToneGenerator: ToneGenerator? = null

    fun triggerAlarm(
        priority: AlertPriority,
        soundEnabled: Boolean,
        vibrationEnabled: Boolean,
        classification: AlertClassification = AlertClassification.PHYSIOLOGICAL,
        soundPreset: AlertSoundPreset = if (classification == AlertClassification.PHYSIOLOGICAL && priority.rank >= AlertPriority.HIGH.rank) {
            AlertSoundPreset.ALARM_SIREN
        } else {
            AlertSoundPreset.DISTINCT_CHIME
        },
    ) {
        // Only raise the local red tablet alarm banner for Physiological or Visual Fluid alerts;
        // technical notices use discrete technical banners unless explicitly audible/urgent.
        if (classification != AlertClassification.TECHNICAL || priority.rank >= AlertPriority.HIGH.rank) {
            _isAlarmActive.value = true
            val currentRank = _activeAlarmPriority.value?.rank ?: 0
            if (priority.rank >= currentRank) {
                _activeAlarmPriority.value = priority
                _activeAlarmClassification.value = classification
            }
        }

        val effectiveLooping = classification == AlertClassification.PHYSIOLOGICAL &&
            soundPreset == AlertSoundPreset.ALARM_SIREN &&
            priority.rank >= AlertPriority.HIGH.rank

        if (soundEnabled && soundPreset != AlertSoundPreset.SILENT) {
            playSoundPreset(preset = soundPreset, looping = effectiveLooping, priority = priority)
        }
        if (vibrationEnabled && soundPreset != AlertSoundPreset.SILENT) {
            triggerVibration(priority, classification)
        }
    }

    fun previewSound(preset: AlertSoundPreset, vibrationEnabled: Boolean) {
        stopAudioOnly()
        if (preset == AlertSoundPreset.SILENT) return
        playSoundPreset(preset = preset, looping = false, priority = AlertPriority.WARNING, forcePlay = true)
        if (vibrationEnabled) {
            triggerVibration(AlertPriority.WARNING, AlertClassification.VISUAL_OBSERVATION)
        }
    }

    fun silenceLocalAlarm() {
        stopAudioOnly()
        cancelVibration()
        _isAlarmActive.value = false
        _activeAlarmPriority.value = null
        _activeAlarmClassification.value = null
    }

    private fun stopAudioOnly() {
        runCatching { activeRingtone?.stop() }
        activeRingtone = null
        runCatching {
            activeToneGenerator?.stopTone()
            activeToneGenerator?.release()
        }
        activeToneGenerator = null
    }

    private fun playSoundPreset(
        preset: AlertSoundPreset,
        looping: Boolean,
        priority: AlertPriority,
        forcePlay: Boolean = false,
    ) {
        if (!forcePlay && activeRingtone?.isPlaying == true) return

        if (preset == AlertSoundPreset.TRIPLE_BEEP) {
            runCatching {
                val streamType = if (priority.rank >= AlertPriority.HIGH.rank) {
                    AudioManager.STREAM_ALARM
                } else {
                    AudioManager.STREAM_NOTIFICATION
                }
                val toneGen = ToneGenerator(streamType, 85)
                toneGen.startTone(ToneGenerator.TONE_PROP_BEEP2, 650)
                activeToneGenerator = toneGen
            }
            return
        }

        val uri = resolveRingtoneUri(appContext, preset) ?: return
        runCatching {
            val ringtone = RingtoneManager.getRingtone(appContext, uri)
            if (ringtone != null) {
                val usage = if (preset == AlertSoundPreset.ALARM_SIREN || priority.rank >= AlertPriority.HIGH.rank) {
                    AudioAttributes.USAGE_ALARM
                } else {
                    AudioAttributes.USAGE_NOTIFICATION
                }
                ringtone.audioAttributes = AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ringtone.isLooping = looping
                }
                ringtone.play()
                activeRingtone = ringtone
            }
        }
    }

    private fun triggerVibration(priority: AlertPriority, classification: AlertClassification) {
        val vibrator = resolveVibrator() ?: return
        if (!vibrator.hasVibrator()) return

        val pattern = when {
            classification == AlertClassification.TECHNICAL -> longArrayOf(0, 140, 100, 140)
            priority.rank >= AlertPriority.HIGH.rank -> longArrayOf(0, 450, 220, 450, 220, 450)
            else -> longArrayOf(0, 260, 160, 260)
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

    companion object {
        fun resolveRingtoneUri(context: Context, preset: AlertSoundPreset): Uri? = when (preset) {
            AlertSoundPreset.SILENT -> null
            AlertSoundPreset.ALARM_SIREN ->
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            AlertSoundPreset.URGENT_RINGTONE ->
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            AlertSoundPreset.DISTINCT_CHIME,
            AlertSoundPreset.TRIPLE_BEEP,
            AlertSoundPreset.SOFT_NOTIFY,
            -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        }
    }
}
