package com.flight80.monitor.calibration

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.calibrationDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "flight80_calibration",
)

interface CalibrationStore {
    val calibrationFlow: Flow<CalibrationConfig>
    suspend fun save(config: CalibrationConfig)
    suspend fun reset()
}

/**
 * Persists only normalized calibration regions and rotation metadata locally via Jetpack DataStore.
 * Safely migrates legacy v1 payloads without losing existing user calibration.
 * Camera credentials are never written to DataStore or disk.
 */
class DataStoreCalibrationRepository(
    private val context: Context,
) : CalibrationStore {

    private val legacyV1Key = stringPreferencesKey("calibration_v1")
    private val payloadV2Key = stringPreferencesKey("calibration_v2")

    override val calibrationFlow: Flow<CalibrationConfig> = context.calibrationDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val v2Payload = prefs[payloadV2Key]
            val decodedV2 = if (!v2Payload.isNullOrBlank()) CalibrationCodec.decode(v2Payload) else null
            if (decodedV2 != null && (decodedV2.isCalibrated || decodedV2.updatedAtEpochMs > 0L)) {
                decodedV2
            } else {
                val legacyPayload = prefs[legacyV1Key]
                if (!legacyPayload.isNullOrBlank()) {
                    CalibrationCodec.decode(legacyPayload)
                } else {
                    decodedV2 ?: CalibrationConfig()
                }
            }
        }

    override suspend fun save(config: CalibrationConfig) {
        val encoded = CalibrationCodec.encode(config.copy(isCalibrated = true))
        context.calibrationDataStore.edit { prefs ->
            prefs[payloadV2Key] = encoded
        }
    }

    override suspend fun reset() {
        context.calibrationDataStore.edit { prefs ->
            prefs.remove(payloadV2Key)
            prefs.remove(legacyV1Key)
        }
    }
}

class InMemoryCalibrationStore(
    initial: CalibrationConfig = CalibrationConfig(),
) : CalibrationStore {
    private val state = MutableStateFlow(initial.normalized())
    override val calibrationFlow: Flow<CalibrationConfig> = state.asStateFlow()

    override suspend fun save(config: CalibrationConfig) {
        val encoded = CalibrationCodec.encode(config.copy(isCalibrated = true))
        state.value = CalibrationCodec.decode(encoded)
    }

    override suspend fun reset() {
        state.value = CalibrationConfig()
    }
}
