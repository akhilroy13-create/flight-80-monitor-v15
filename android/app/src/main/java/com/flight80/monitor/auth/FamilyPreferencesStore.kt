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
import com.flight80.monitor.alerts.AlertThresholds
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
    val lastHeartbeatSentMs: Long = 0L,
    val lastHeartbeatStatusSignature: String = "",
)

/**
 * Local DataStore preferences for non-secret device identity, family pairing, clinician thresholds,
 * and Apps Script relay URL. Never stores user passwords, Firebase secrets, or RTSP credentials.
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

        val lastHeartbeatSentMs = longPreferencesKey("last_heartbeat_sent_ms")
        val lastHeartbeatSignature = stringPreferencesKey("last_heartbeat_signature")
    }

    val preferencesFlow: Flow<FamilyPreferencesSnapshot> = appContext.familyDataStore.data
        .catch { err ->
            if (err is IOException) emit(emptyPreferences()) else throw err
        }
        .map { prefs ->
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
