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
 * Persists only normalized calibration regions locally via Jetpack DataStore.
 * Camera credentials are never written to DataStore or disk.
 */
class DataStoreCalibrationRepository(
    private val context: Context,
) : CalibrationStore {

    private val payloadKey = stringPreferencesKey("calibration_v1")

    override val calibrationFlow: Flow<CalibrationConfig> = context.calibrationDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            CalibrationCodec.decode(prefs[payloadKey])
        }

    override suspend fun save(config: CalibrationConfig) {
        val encoded = CalibrationCodec.encode(config.copy(isCalibrated = true))
        context.calibrationDataStore.edit { prefs ->
            prefs[payloadKey] = encoded
        }
    }

    override suspend fun reset() {
        context.calibrationDataStore.edit { prefs ->
            prefs.remove(payloadKey)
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
