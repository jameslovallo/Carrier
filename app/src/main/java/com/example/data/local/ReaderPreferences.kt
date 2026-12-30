package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.reader.ReaderMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.readerPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "reader_preferences"
)

/**
 * Persists user reading preferences (such as the last selected Read / Review / Listen mode)
 * across articles and app restarts.
 */
class ReaderPreferences(private val context: Context) {

    private val keySelectedMode = stringPreferencesKey("selected_reader_mode")

    @Volatile
    var cachedMode: ReaderMode = ReaderMode.FULL_TEXT
        private set

    val selectedModeFlow: Flow<ReaderMode> = context.readerPreferencesDataStore.data.map { prefs ->
        val raw = prefs[keySelectedMode]
        val parsed = ReaderMode.entries.firstOrNull { it.name == raw } ?: ReaderMode.FULL_TEXT
        cachedMode = parsed
        parsed
    }

    suspend fun setSelectedMode(mode: ReaderMode) {
        cachedMode = mode
        context.readerPreferencesDataStore.edit { prefs ->
            prefs[keySelectedMode] = mode.name
        }
    }
}
