package com.showtimeplayer.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

const val MAX_METRONOME_LATENCY_ADJUSTMENT_MS = 300

private val Context.audioPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "audio_preferences",
)

class AudioPreferences(private val context: Context) {
    private object Keys {
        val METRONOME_LATENCY_ADJUSTMENT_MS = intPreferencesKey("metronome_latency_adjustment_ms")
    }

    val metronomeLatencyAdjustmentMs: Flow<Int> = context.audioPreferencesDataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { preferences ->
            preferences[Keys.METRONOME_LATENCY_ADJUSTMENT_MS]
                ?.coerceIn(-MAX_METRONOME_LATENCY_ADJUSTMENT_MS, MAX_METRONOME_LATENCY_ADJUSTMENT_MS)
                ?: 0
        }

    suspend fun setMetronomeLatencyAdjustmentMs(value: Int) {
        context.audioPreferencesDataStore.edit { preferences ->
            preferences[Keys.METRONOME_LATENCY_ADJUSTMENT_MS] =
                value.coerceIn(-MAX_METRONOME_LATENCY_ADJUSTMENT_MS, MAX_METRONOME_LATENCY_ADJUSTMENT_MS)
        }
    }
}
