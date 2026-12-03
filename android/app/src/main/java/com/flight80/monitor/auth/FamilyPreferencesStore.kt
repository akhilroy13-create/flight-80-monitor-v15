package com.flight80.monitor.auth

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.flight80.monitor.alerts.AlertNotificationGroup
import com.flight80.monitor.alerts.AlertPriority
import com.flight80.monitor.alerts.AlertSoundPreferences
import com.flight80.monitor.alerts.AlertSoundPreset
import com.flight80.monitor.alerts.AlertThresholds
import com.flight80.monitor.alerts.DataGapPolicy
import com.flight80.monitor.alerts.MonitoringFeatureSettings
import com.flight80.monitor.alerts.MovementSensitivity
import com.flight80.monitor.alerts.NotificationSoundConfig
import com.flight80.monitor.alerts.RecoveryPolicy
import com.flight80.monitor.alerts.SustainedRuleConfig
import com.flight80.monitor.alerts.SustainedRuleSet
import com.flight80.monitor.alerts.SustainedTimerSnapshot
import com.flight80.monitor.alerts.ThresholdComparison
import com.flight80.monitor.alerts.VitalMetric
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.util.UUID

private val Context.familyDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "flight80_family_settings",
)

data class FamilyPreferencesSnapshot(
    val deviceId: String = "",
    val deviceName: String = "",
    val deviceRole: DeviceRole = DeviceRole.PARENT_PHONE,
    val activeFamilyId: String = "",
    val activeFamilyName: String = "",
    val relayUrl: String = "",
    val thresholds: AlertThresholds = AlertThresholds(),
    val featureSettings: MonitoringFeatureSettings = MonitoringFeatureSettings(),
    val sustainedRules: SustainedRuleSet = SustainedRuleSet(),
    val soundPreferences: AlertSoundPreferences = AlertSoundPreferences(),
    val sustainedSnapshots: List<SustainedTimerSnapshot> = emptyList(),
    val historyRetentionDays: Int = DEFAULT_HISTORY_RETENTION_DAYS,
    val lastHeartbeatSentMs: Long = 0L,
    val lastHeartbeatStatusSignature: String = "",
) {
    companion object {
        const val DEFAULT_HISTORY_RETENTION_DAYS = 14
    }
}

/**
 * Local DataStore preferences for non-secret device identity, family pairing, clinician thresholds,
 * independent sensor switches, sustained rules, notification sound selections, and Apps Script relay URL.
 * Never stores user passwords, Firebase secrets, or RTSP credentials.
 */
class FamilyPreferencesStore(context: Context) {
    private val appContext = context.applicationContext

    private object Keys {
        val deviceId = stringPreferencesKey("device_id")
        val deviceName = stringPreferencesKey("device_name")
        val deviceRole = stringPreferencesKey("device_role")
        val activeFamilyId = stringPreferencesKey("active_family_id")
        val activeFamilyName = stringPreferencesKey("active_family_name")
        val relayUrl = stringPreferencesKey("relay_url")

        val spo2Warning = intPreferencesKey("threshold_spo2_warning")
        val spo2High = intPreferencesKey("threshold_spo2_high")
        val spo2VeryHigh = intPreferencesKey("threshold_spo2_very_high")
        val pulseLow = intPreferencesKey("threshold_pulse_low")
        val pulseHigh = intPreferencesKey("threshold_pulse_high")
        val repeatIntervalSec = intPreferencesKey("threshold_repeat_sec")
        val ocrStaleTimeoutMs = longPreferencesKey("threshold_ocr_stale_ms")
        val soundEnabled = booleanPreferencesKey("alert_sound_enabled")
        val vibrationEnabled = booleanPreferencesKey("alert_vibration_enabled")

        // Independent feature toggles
        val babyMovementEnabled = booleanPreferencesKey("feat_baby_movement_enabled")
        val babyMovementNotify = booleanPreferencesKey("feat_baby_movement_notify")
        val movementSensitivity = stringPreferencesKey("feat_movement_sensitivity")
        val spo2MeasureEnabled = booleanPreferencesKey("feat_spo2_measure_enabled")
        val spo2AlertsEnabled = booleanPreferencesKey("feat_spo2_alerts_enabled")
        val pulseMeasureEnabled = booleanPreferencesKey("feat_pulse_measure_enabled")
        val pulseAlertsEnabled = booleanPreferencesKey("feat_pulse_alerts_enabled")
        val fluidDetectionEnabled = booleanPreferencesKey("feat_fluid_detection_enabled")
        val techNotifyEnabled = booleanPreferencesKey("feat_tech_notify_enabled")
        val techNotifyAudible = booleanPreferencesKey("feat_tech_notify_audible")

        // Sustained SpO2 rule
        val sustSpo2Enabled = booleanPreferencesKey("sust_spo2_enabled")
        val sustSpo2Comparison = stringPreferencesKey("sust_spo2_comparison")
        val sustSpo2Threshold = intPreferencesKey("sust_spo2_threshold")
        val sustSpo2DurationSec = intPreferencesKey("sust_spo2_duration_sec")
        val sustSpo2Priority = stringPreferencesKey("sust_spo2_priority")
        val sustSpo2GapPolicy = stringPreferencesKey("sust_spo2_gap_policy")
        val sustSpo2MaxGapSec = intPreferencesKey("sust_spo2_max_gap_sec")
        val sustSpo2RecoveryPolicy = stringPreferencesKey("sust_spo2_recovery_policy")
        val sustSpo2RecoveryCount = intPreferencesKey("sust_spo2_recovery_count")
        val sustSpo2RecoveryDelaySec = intPreferencesKey("sust_spo2_recovery_delay_sec")

        // Sustained Pulse rule
        val sustPulseEnabled = booleanPreferencesKey("sust_pulse_enabled")
        val sustPulseComparison = stringPreferencesKey("sust_pulse_comparison")
        val sustPulseThreshold = intPreferencesKey("sust_pulse_threshold")
        val sustPulseDurationSec = intPreferencesKey("sust_pulse_duration_sec")
        val sustPulsePriority = stringPreferencesKey("sust_pulse_priority")
        val sustPulseGapPolicy = stringPreferencesKey("sust_pulse_gap_policy")
        val sustPulseMaxGapSec = intPreferencesKey("sust_pulse_max_gap_sec")
        val sustPulseRecoveryPolicy = stringPreferencesKey("sust_pulse_recovery_policy")
        val sustPulseRecoveryCount = intPreferencesKey("sust_pulse_recovery_count")
        val sustPulseRecoveryDelaySec = intPreferencesKey("sust_pulse_recovery_delay_sec")

        // Persisted active sustained timer state snapshots
        val sustSpo2Snapshot = stringPreferencesKey("sust_spo2_snapshot")
        val sustPulseSnapshot = stringPreferencesKey("sust_pulse_snapshot")

        // Per-group sound presets & vibration flags
        val sndPhysImmPreset = stringPreferencesKey("snd_phys_imm_preset")
        val sndPhysImmVib = booleanPreferencesKey("snd_phys_imm_vib")
        val sndSustSpo2Preset = stringPreferencesKey("snd_sust_spo2_preset")
        val sndSustSpo2Vib = booleanPreferencesKey("snd_sust_spo2_vib")
        val sndSustPulsePreset = stringPreferencesKey("snd_sust_pulse_preset")
        val sndSustPulseVib = booleanPreferencesKey("snd_sust_pulse_vib")
        val sndTechPreset = stringPreferencesKey("snd_tech_preset")
        val sndTechVib = booleanPreferencesKey("snd_tech_vib")
        val sndVisualPreset = stringPreferencesKey("snd_visual_preset")
        val sndVisualVib = booleanPreferencesKey("snd_visual_vib")

        val historyRetentionDays = intPreferencesKey("history_retention_days")

        val lastHeartbeatSentMs = longPreferencesKey("last_heartbeat_sent_ms")
        val lastHeartbeatSignature = stringPreferencesKey("last_heartbeat_signature")
    }

    val preferencesFlow: Flow<FamilyPreferencesSnapshot> = appContext.familyDataStore.data
        .catch { err ->
            if (err is IOException) emit(emptyPreferences()) else throw err
        }
        .map { prefs ->
            val defaultSpo2Rule = SustainedRuleConfig.defaultSpo2()
            val defaultPulseRule = SustainedRuleConfig.defaultPulse()
            val spo2Rule = SustainedRuleConfig(
                ruleId = defaultSpo2Rule.ruleId,
                metric = VitalMetric.SPO2,
                enabled = prefs[Keys.sustSpo2Enabled] ?: defaultSpo2Rule.enabled,
                comparison = ThresholdComparison.fromWire(prefs[Keys.sustSpo2Comparison], defaultSpo2Rule.comparison),
                thresholdValue = prefs[Keys.sustSpo2Threshold],
                requiredDurationSec = prefs[Keys.sustSpo2DurationSec] ?: defaultSpo2Rule.requiredDurationSec,
                priority = runCatching {
                    AlertPriority.valueOf(prefs[Keys.sustSpo2Priority].orEmpty())
                }.getOrDefault(defaultSpo2Rule.priority),
                dataGapPolicy = DataGapPolicy.fromWire(prefs[Keys.sustSpo2GapPolicy]),
                maxGapSuspendSec = prefs[Keys.sustSpo2MaxGapSec] ?: defaultSpo2Rule.maxGapSuspendSec,
                recoveryPolicy = RecoveryPolicy.fromWire(prefs[Keys.sustSpo2RecoveryPolicy]),
                recoveryRequiredNormalCount = prefs[Keys.sustSpo2RecoveryCount] ?: defaultSpo2Rule.recoveryRequiredNormalCount,
                recoveryDelaySec = prefs[Keys.sustSpo2RecoveryDelaySec] ?: defaultSpo2Rule.recoveryDelaySec,
            )
            val pulseRule = SustainedRuleConfig(
                ruleId = defaultPulseRule.ruleId,
                metric = VitalMetric.PULSE,
                enabled = prefs[Keys.sustPulseEnabled] ?: defaultPulseRule.enabled,
                comparison = ThresholdComparison.fromWire(prefs[Keys.sustPulseComparison], defaultPulseRule.comparison),
                thresholdValue = prefs[Keys.sustPulseThreshold],
                requiredDurationSec = prefs[Keys.sustPulseDurationSec] ?: defaultPulseRule.requiredDurationSec,
                priority = runCatching {
                    AlertPriority.valueOf(prefs[Keys.sustPulsePriority].orEmpty())
                }.getOrDefault(defaultPulseRule.priority),
                dataGapPolicy = DataGapPolicy.fromWire(prefs[Keys.sustPulseGapPolicy]),
                maxGapSuspendSec = prefs[Keys.sustPulseMaxGapSec] ?: defaultPulseRule.maxGapSuspendSec,
                recoveryPolicy = RecoveryPolicy.fromWire(prefs[Keys.sustPulseRecoveryPolicy]),
                recoveryRequiredNormalCount = prefs[Keys.sustPulseRecoveryCount] ?: defaultPulseRule.recoveryRequiredNormalCount,
                recoveryDelaySec = prefs[Keys.sustPulseRecoveryDelaySec] ?: defaultPulseRule.recoveryDelaySec,
            )

            val defaultSounds = AlertSoundPreferences()
            val soundPrefs = AlertSoundPreferences(
                immediatePhysiological = NotificationSoundConfig(
                    soundPreset = AlertSoundPreset.fromWire(
                        prefs[Keys.sndPhysImmPreset],
                        defaultSounds.immediatePhysiological.soundPreset,
                    ),
                    vibrationEnabled = prefs[Keys.sndPhysImmVib]
                        ?: defaultSounds.immediatePhysiological.vibrationEnabled,
                ),
                sustainedSpo2 = NotificationSoundConfig(
                    soundPreset = AlertSoundPreset.fromWire(
                        prefs[Keys.sndSustSpo2Preset],
                        defaultSounds.sustainedSpo2.soundPreset,
                    ),
                    vibrationEnabled = prefs[Keys.sndSustSpo2Vib]
                        ?: defaultSounds.sustainedSpo2.vibrationEnabled,
                ),
                sustainedPulse = NotificationSoundConfig(
                    soundPreset = AlertSoundPreset.fromWire(
                        prefs[Keys.sndSustPulsePreset],
                        defaultSounds.sustainedPulse.soundPreset,
                    ),
                    vibrationEnabled = prefs[Keys.sndSustPulseVib]
                        ?: defaultSounds.sustainedPulse.vibrationEnabled,
                ),
                technical = NotificationSoundConfig(
                    soundPreset = AlertSoundPreset.fromWire(
                        prefs[Keys.sndTechPreset],
                        defaultSounds.technical.soundPreset,
                    ),
                    vibrationEnabled = prefs[Keys.sndTechVib]
                        ?: defaultSounds.technical.vibrationEnabled,
                ),
                visualMovement = NotificationSoundConfig(
                    soundPreset = AlertSoundPreset.fromWire(
                        prefs[Keys.sndVisualPreset],
                        defaultSounds.visualMovement.soundPreset,
                    ),
                    vibrationEnabled = prefs[Keys.sndVisualVib]
                        ?: defaultSounds.visualMovement.vibrationEnabled,
                ),
            )

            val snapshots = listOfNotNull(
                SustainedTimerSnapshot.decode(prefs[Keys.sustSpo2Snapshot]),
                SustainedTimerSnapshot.decode(prefs[Keys.sustPulseSnapshot]),
            )

            FamilyPreferencesSnapshot(
                deviceId = prefs[Keys.deviceId].orEmpty(),
                deviceName = prefs[Keys.deviceName].orEmpty().ifBlank { defaultDeviceModelName() },
                deviceRole = DeviceRole.fromWire(prefs[Keys.deviceRole]),
                activeFamilyId = prefs[Keys.activeFamilyId].orEmpty(),
                activeFamilyName = prefs[Keys.activeFamilyName].orEmpty(),
                relayUrl = prefs[Keys.relayUrl].orEmpty(),
                thresholds = AlertThresholds(
                    spo2WarningBelow = prefs[Keys.spo2Warning],
                    spo2HighPriorityBelow = prefs[Keys.spo2High],
                    spo2VeryHighPriorityBelow = prefs[Keys.spo2VeryHigh],
                    pulseLowBelow = prefs[Keys.pulseLow],
                    pulseHighAbove = prefs[Keys.pulseHigh],
                    repeatAlertIntervalSec = prefs[Keys.repeatIntervalSec]
                        ?: AlertThresholds.DEFAULT_REPEAT_INTERVAL_SEC,
                    ocrStaleTimeoutMs = prefs[Keys.ocrStaleTimeoutMs]
                        ?: AlertThresholds.DEFAULT_OCR_STALE_TIMEOUT_MS,
                    soundEnabled = prefs[Keys.soundEnabled] ?: true,
                    vibrationEnabled = prefs[Keys.vibrationEnabled] ?: true,
                ),
                featureSettings = MonitoringFeatureSettings(
                    babyVisualMovementEnabled = prefs[Keys.babyMovementEnabled] ?: true,
                    babyMovementNotificationsEnabled = prefs[Keys.babyMovementNotify] ?: false,
                    movementSensitivity = MovementSensitivity.fromWire(prefs[Keys.movementSensitivity]),
                    spo2MeasurementEnabled = prefs[Keys.spo2MeasureEnabled] ?: true,
                    spo2AlertsEnabled = prefs[Keys.spo2AlertsEnabled] ?: true,
                    pulseMeasurementEnabled = prefs[Keys.pulseMeasureEnabled] ?: true,
                    pulseAlertsEnabled = prefs[Keys.pulseAlertsEnabled] ?: true,
                    experimentalFluidDetectionEnabled = prefs[Keys.fluidDetectionEnabled] ?: true,
                    technicalNotificationsEnabled = prefs[Keys.techNotifyEnabled] ?: true,
                    technicalNotificationsAudible = prefs[Keys.techNotifyAudible] ?: false,
                ),
                sustainedRules = SustainedRuleSet(spo2Rule = spo2Rule, pulseRule = pulseRule),
                soundPreferences = soundPrefs,
                sustainedSnapshots = snapshots,
                historyRetentionDays = prefs[Keys.historyRetentionDays]
                    ?: FamilyPreferencesSnapshot.DEFAULT_HISTORY_RETENTION_DAYS,
                lastHeartbeatSentMs = prefs[Keys.lastHeartbeatSentMs] ?: 0L,
                lastHeartbeatStatusSignature = prefs[Keys.lastHeartbeatSignature].orEmpty(),
            )
        }

    suspend fun getOrCreateDeviceId(): String {
        val current = preferencesFlow.first()
        if (current.deviceId.isNotBlank()) return current.deviceId
        val generated = "dev-" + UUID.randomUUID().toString()
        appContext.familyDataStore.edit { prefs ->
            if (prefs[Keys.deviceId].isNullOrBlank()) {
                prefs[Keys.deviceId] = generated
            }
            if (prefs[Keys.deviceName].isNullOrBlank()) {
                prefs[Keys.deviceName] = defaultDeviceModelName()
            }
        }
        return preferencesFlow.first().deviceId
    }

    suspend fun setDeviceConfig(role: DeviceRole, deviceName: String) {
        appContext.familyDataStore.edit { prefs ->
            prefs[Keys.deviceRole] = role.wireValue
            prefs[Keys.deviceName] = deviceName.trim().ifBlank { defaultDeviceModelName() }.take(64)
        }
    }

    suspend fun setActiveFamily(familyId: String, familyName: String) {
        appContext.familyDataStore.edit { prefs ->
            prefs[Keys.activeFamilyId] = familyId.trim()
            prefs[Keys.activeFamilyName] = familyName.trim()
        }
    }

    suspend fun clearActiveFamily() {
        appContext.familyDataStore.edit { prefs ->
            prefs.remove(Keys.activeFamilyId)
            prefs.remove(Keys.activeFamilyName)
        }
    }

    suspend fun setRelayUrl(url: String) {
        appContext.familyDataStore.edit { prefs ->
            prefs[Keys.relayUrl] = url.trim()
        }
    }

    suspend fun saveThresholds(thresholds: AlertThresholds) {
        appContext.familyDataStore.edit { prefs ->
            fun setOrRemove(key: Preferences.Key<Int>, value: Int?) {
                if (value != null) prefs[key] = value else prefs.remove(key)
            }
            setOrRemove(Keys.spo2Warning, thresholds.spo2WarningBelow)
            setOrRemove(Keys.spo2High, thresholds.spo2HighPriorityBelow)
            setOrRemove(Keys.spo2VeryHigh, thresholds.spo2VeryHighPriorityBelow)
            setOrRemove(Keys.pulseLow, thresholds.pulseLowBelow)
            setOrRemove(Keys.pulseHigh, thresholds.pulseHighAbove)
            prefs[Keys.repeatIntervalSec] = thresholds.repeatAlertIntervalSec
            prefs[Keys.ocrStaleTimeoutMs] = thresholds.ocrStaleTimeoutMs
            prefs[Keys.soundEnabled] = thresholds.soundEnabled
            prefs[Keys.vibrationEnabled] = thresholds.vibrationEnabled
        }
    }

    suspend fun saveFeatureSettings(settings: MonitoringFeatureSettings) {
        appContext.familyDataStore.edit { prefs ->
            prefs[Keys.babyMovementEnabled] = settings.babyVisualMovementEnabled
            prefs[Keys.babyMovementNotify] = settings.babyMovementNotificationsEnabled
            prefs[Keys.movementSensitivity] = settings.movementSensitivity.name
            prefs[Keys.spo2MeasureEnabled] = settings.spo2MeasurementEnabled
            prefs[Keys.spo2AlertsEnabled] = settings.spo2AlertsEnabled
            prefs[Keys.pulseMeasureEnabled] = settings.pulseMeasurementEnabled
            prefs[Keys.pulseAlertsEnabled] = settings.pulseAlertsEnabled
            prefs[Keys.fluidDetectionEnabled] = settings.experimentalFluidDetectionEnabled
            prefs[Keys.techNotifyEnabled] = settings.technicalNotificationsEnabled
            prefs[Keys.techNotifyAudible] = settings.technicalNotificationsAudible
        }
    }

    suspend fun saveSustainedRules(rules: SustainedRuleSet) {
        appContext.familyDataStore.edit { prefs ->
            val s = rules.spo2Rule
            prefs[Keys.sustSpo2Enabled] = s.enabled
            prefs[Keys.sustSpo2Comparison] = s.comparison.name
            if (s.thresholdValue != null) prefs[Keys.sustSpo2Threshold] = s.thresholdValue else prefs.remove(Keys.sustSpo2Threshold)
            prefs[Keys.sustSpo2DurationSec] = s.requiredDurationSec
            prefs[Keys.sustSpo2Priority] = s.priority.name
            prefs[Keys.sustSpo2GapPolicy] = s.dataGapPolicy.name
            prefs[Keys.sustSpo2MaxGapSec] = s.maxGapSuspendSec
            prefs[Keys.sustSpo2RecoveryPolicy] = s.recoveryPolicy.name
            prefs[Keys.sustSpo2RecoveryCount] = s.recoveryRequiredNormalCount
            prefs[Keys.sustSpo2RecoveryDelaySec] = s.recoveryDelaySec

            val p = rules.pulseRule
            prefs[Keys.sustPulseEnabled] = p.enabled
            prefs[Keys.sustPulseComparison] = p.comparison.name
            if (p.thresholdValue != null) prefs[Keys.sustPulseThreshold] = p.thresholdValue else prefs.remove(Keys.sustPulseThreshold)
            prefs[Keys.sustPulseDurationSec] = p.requiredDurationSec
            prefs[Keys.sustPulsePriority] = p.priority.name
            prefs[Keys.sustPulseGapPolicy] = p.dataGapPolicy.name
            prefs[Keys.sustPulseMaxGapSec] = p.maxGapSuspendSec
            prefs[Keys.sustPulseRecoveryPolicy] = p.recoveryPolicy.name
            prefs[Keys.sustPulseRecoveryCount] = p.recoveryRequiredNormalCount
            prefs[Keys.sustPulseRecoveryDelaySec] = p.recoveryDelaySec
        }
    }

    suspend fun saveSoundPreferences(soundPrefs: AlertSoundPreferences) {
        appContext.familyDataStore.edit { prefs ->
            val imm = soundPrefs.forGroup(AlertNotificationGroup.IMMEDIATE_PHYSIOLOGICAL)
            prefs[Keys.sndPhysImmPreset] = imm.soundPreset.wireKey
            prefs[Keys.sndPhysImmVib] = imm.vibrationEnabled

            val sustSpo2 = soundPrefs.forGroup(AlertNotificationGroup.SUSTAINED_SPO2)
            prefs[Keys.sndSustSpo2Preset] = sustSpo2.soundPreset.wireKey
            prefs[Keys.sndSustSpo2Vib] = sustSpo2.vibrationEnabled

            val sustPulse = soundPrefs.forGroup(AlertNotificationGroup.SUSTAINED_PULSE)
            prefs[Keys.sndSustPulsePreset] = sustPulse.soundPreset.wireKey
            prefs[Keys.sndSustPulseVib] = sustPulse.vibrationEnabled

            val tech = soundPrefs.forGroup(AlertNotificationGroup.TECHNICAL)
            prefs[Keys.sndTechPreset] = tech.soundPreset.wireKey
            prefs[Keys.sndTechVib] = tech.vibrationEnabled

            val vis = soundPrefs.forGroup(AlertNotificationGroup.VISUAL_MOVEMENT)
            prefs[Keys.sndVisualPreset] = vis.soundPreset.wireKey
            prefs[Keys.sndVisualVib] = vis.vibrationEnabled
        }
    }

    suspend fun saveSustainedSnapshots(snapshots: List<SustainedTimerSnapshot>) {
        appContext.familyDataStore.edit { prefs ->
            val byId = snapshots.associateBy { it.ruleId }
            val spo2 = byId["sustained_spo2"]?.encode()
            val pulse = byId["sustained_pulse"]?.encode()
            if (spo2 != null) prefs[Keys.sustSpo2Snapshot] = spo2 else prefs.remove(Keys.sustSpo2Snapshot)
            if (pulse != null) prefs[Keys.sustPulseSnapshot] = pulse else prefs.remove(Keys.sustPulseSnapshot)
        }
    }

    suspend fun saveHistoryRetentionDays(days: Int) {
        appContext.familyDataStore.edit { prefs ->
            prefs[Keys.historyRetentionDays] = days.coerceIn(1, 90)
        }
    }

    suspend fun recordHeartbeatSent(timestampMs: Long, signature: String) {
        appContext.familyDataStore.edit { prefs ->
            prefs[Keys.lastHeartbeatSentMs] = timestampMs
            prefs[Keys.lastHeartbeatSignature] = signature
        }
    }

    private fun defaultDeviceModelName(): String {
        val model = Build.MODEL.orEmpty().trim()
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val combined = listOf(manufacturer, model).filter { it.isNotBlank() }.joinToString(" ")
        return combined.ifBlank { "Android Device" }.take(48)
    }
}
