package com.tricampro.camera.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.GridMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "tricam_settings")

data class PersistedSettings(
    val watermarkEnabled: Boolean = true,
    val brandMode: BrandMode = BrandMode.IPHONE,
    val gridMode: GridMode = GridMode.RULE_OF_THIRDS,
    val shutterSoundEnabled: Boolean = true
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val WATERMARK_ENABLED = booleanPreferencesKey("camera_watermark_enabled")
        val BRAND_MODE = stringPreferencesKey("active_brand_mode")
        val GRID_MODE = stringPreferencesKey("grid_mode")
        val SHUTTER_SOUND = booleanPreferencesKey("shutter_sound_enabled")
    }

    val settingsFlow: Flow<PersistedSettings> = context.dataStore.data.map { prefs ->
        val brand = prefs[Keys.BRAND_MODE]?.let { name ->
            BrandMode.entries.firstOrNull { it.name == name }
        } ?: BrandMode.IPHONE

        val grid = prefs[Keys.GRID_MODE]?.let { name ->
            GridMode.entries.firstOrNull { it.name == name }
        } ?: GridMode.RULE_OF_THIRDS

        PersistedSettings(
            watermarkEnabled = prefs[Keys.WATERMARK_ENABLED] ?: true,
            brandMode = brand,
            gridMode = grid,
            shutterSoundEnabled = prefs[Keys.SHUTTER_SOUND] ?: true
        )
    }

    suspend fun setWatermarkEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.WATERMARK_ENABLED] = enabled }
    }

    suspend fun setBrandMode(mode: BrandMode) {
        context.dataStore.edit { it[Keys.BRAND_MODE] = mode.name }
    }

    suspend fun setGridMode(gridMode: GridMode) {
        context.dataStore.edit { it[Keys.GRID_MODE] = gridMode.name }
    }

    suspend fun setShutterSoundEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SHUTTER_SOUND] = enabled }
    }
}
