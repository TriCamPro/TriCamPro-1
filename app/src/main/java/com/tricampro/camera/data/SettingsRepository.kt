package com.tricampro.camera.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.FrontFlashColor
import com.tricampro.camera.model.GridMode
import com.tricampro.camera.model.SaveFolderPreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "tricam_settings")

data class PersistedSettings(
    val watermarkEnabled: Boolean = true,
    val customWatermarkText: String = "",
    val brandMode: BrandMode = BrandMode.IPHONE,
    val gridMode: GridMode = GridMode.RULE_OF_THIRDS,
    val shutterSoundEnabled: Boolean = true,
    val keepScreenOn: Boolean = true,
    val frontScreenFlashEnabled: Boolean = true,
    val frontFlashColor: FrontFlashColor = FrontFlashColor.WARM_IVORY,
    val saveFolderPath: String = SaveFolderPreset.DCIM_TRICAM.relativePath,
    val customTreeUri: String? = null,
    val customFolderLabel: String? = null
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val WATERMARK_ENABLED = booleanPreferencesKey("camera_watermark_enabled")
        val CUSTOM_WATERMARK_TEXT = stringPreferencesKey("custom_watermark_text")
        val BRAND_MODE = stringPreferencesKey("active_brand_mode")
        val GRID_MODE = stringPreferencesKey("grid_mode")
        val SHUTTER_SOUND = booleanPreferencesKey("shutter_sound_enabled")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val FRONT_SCREEN_FLASH = booleanPreferencesKey("front_screen_flash_enabled")
        val FRONT_FLASH_COLOR = stringPreferencesKey("front_flash_color")
        val SAVE_FOLDER_PATH = stringPreferencesKey("save_folder_path")
        val CUSTOM_TREE_URI = stringPreferencesKey("custom_save_tree_uri")
        val CUSTOM_FOLDER_LABEL = stringPreferencesKey("custom_save_folder_label")
    }

    val settingsFlow: Flow<PersistedSettings> = context.dataStore.data.map { prefs ->
        val brand = prefs[Keys.BRAND_MODE]?.let { name ->
            BrandMode.entries.firstOrNull { it.name == name }
        } ?: BrandMode.IPHONE

        val grid = prefs[Keys.GRID_MODE]?.let { name ->
            GridMode.entries.firstOrNull { it.name == name }
        } ?: GridMode.RULE_OF_THIRDS

        val frontFlashColor = prefs[Keys.FRONT_FLASH_COLOR]?.let { name ->
            FrontFlashColor.entries.firstOrNull { it.name == name }
        } ?: FrontFlashColor.WARM_IVORY

        PersistedSettings(
            watermarkEnabled = prefs[Keys.WATERMARK_ENABLED] ?: true,
            customWatermarkText = prefs[Keys.CUSTOM_WATERMARK_TEXT].orEmpty(),
            brandMode = brand,
            gridMode = grid,
            shutterSoundEnabled = prefs[Keys.SHUTTER_SOUND] ?: true,
            keepScreenOn = prefs[Keys.KEEP_SCREEN_ON] ?: true,
            frontScreenFlashEnabled = prefs[Keys.FRONT_SCREEN_FLASH] ?: true,
            frontFlashColor = frontFlashColor,
            saveFolderPath = prefs[Keys.SAVE_FOLDER_PATH] ?: SaveFolderPreset.DCIM_TRICAM.relativePath,
            customTreeUri = prefs[Keys.CUSTOM_TREE_URI],
            customFolderLabel = prefs[Keys.CUSTOM_FOLDER_LABEL]
        )
    }

    suspend fun setWatermarkEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.WATERMARK_ENABLED] = enabled }
    }

    suspend fun setCustomWatermarkText(text: String) {
        context.dataStore.edit { prefs ->
            val sanitized = text.take(48)
            if (sanitized.isBlank()) {
                prefs.remove(Keys.CUSTOM_WATERMARK_TEXT)
            } else {
                prefs[Keys.CUSTOM_WATERMARK_TEXT] = sanitized
            }
        }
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

    suspend fun setKeepScreenOn(enabled: Boolean) {
        context.dataStore.edit { it[Keys.KEEP_SCREEN_ON] = enabled }
    }

    suspend fun setFrontScreenFlashEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.FRONT_SCREEN_FLASH] = enabled }
    }

    suspend fun setFrontFlashColor(color: FrontFlashColor) {
        context.dataStore.edit { it[Keys.FRONT_FLASH_COLOR] = color.name }
    }

    suspend fun setPresetSaveFolder(relativePath: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SAVE_FOLDER_PATH] = relativePath
            prefs.remove(Keys.CUSTOM_TREE_URI)
            prefs.remove(Keys.CUSTOM_FOLDER_LABEL)
        }
    }

    suspend fun setCustomSaveFolder(treeUriString: String, displayLabel: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.CUSTOM_TREE_URI] = treeUriString
            prefs[Keys.CUSTOM_FOLDER_LABEL] = displayLabel
        }
    }
}
