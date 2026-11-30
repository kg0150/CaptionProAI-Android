package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.CaptionFontOption
import com.example.model.CaptionStyleConfig
import com.example.model.CaptionStylePreset
import com.example.model.LastExportedVideo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.captionPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "caption_pro_preferences"
)

class StylePreferencesRepository(private val context: Context) {

    private object Keys {
        val PRESET = stringPreferencesKey("style_preset")
        val FONT = stringPreferencesKey("style_font")
        val MAIN_COLOR = longPreferencesKey("style_main_color")
        val HIGHLIGHT_COLOR = longPreferencesKey("style_highlight_color")
        val SECONDARY_COLOR = longPreferencesKey("style_secondary_color")
        val FONT_SIZE = floatPreferencesKey("style_font_size")
        val VERTICAL_POS = floatPreferencesKey("style_vertical_pos")
        val GLOW_INTENSITY = floatPreferencesKey("style_glow_intensity")
        val IS_ITALIC = booleanPreferencesKey("style_is_italic")
        val IS_UPPERCASE = booleanPreferencesKey("style_is_uppercase")
        val SHOW_ACCENT_BAR = booleanPreferencesKey("style_show_accent_bar")
        val LAST_EXPORT_URI = stringPreferencesKey("last_export_uri")
        val LAST_EXPORT_NAME = stringPreferencesKey("last_export_name")
    }

    val styleConfigFlow: Flow<CaptionStyleConfig> = context.captionPrefsDataStore.data.map { prefs ->
        CaptionStyleConfig(
            preset = prefs[Keys.PRESET]?.let { name ->
                CaptionStylePreset.entries.find { it.name == name }
            } ?: CaptionStylePreset.NEON_REELS,
            fontOption = prefs[Keys.FONT]?.let { name ->
                CaptionFontOption.entries.find { it.name == name }
            } ?: CaptionFontOption.MONTSERRAT,
            mainColorArgb = prefs[Keys.MAIN_COLOR] ?: 0xFFFFFFFFL,
            highlightColorArgb = prefs[Keys.HIGHLIGHT_COLOR] ?: 0xFF00F0FFL,
            secondaryHighlightArgb = prefs[Keys.SECONDARY_COLOR] ?: 0xFF22FF66L,
            fontSizeSp = prefs[Keys.FONT_SIZE] ?: 28f,
            verticalPosition = prefs[Keys.VERTICAL_POS] ?: 0.72f,
            glowIntensity = prefs[Keys.GLOW_INTENSITY] ?: 0.85f,
            isItalic = prefs[Keys.IS_ITALIC] ?: true,
            isUppercase = prefs[Keys.IS_UPPERCASE] ?: false,
            showAccentBar = prefs[Keys.SHOW_ACCENT_BAR] ?: true
        )
    }

    val lastExportedVideoFlow: Flow<LastExportedVideo?> = context.captionPrefsDataStore.data.map { prefs ->
        val uri = prefs[Keys.LAST_EXPORT_URI]
        val name = prefs[Keys.LAST_EXPORT_NAME]
        if (!uri.isNullOrBlank() && !name.isNullOrBlank()) {
            LastExportedVideo(uriString = uri, fileName = name)
        } else {
            null
        }
    }

    suspend fun saveStyleConfig(config: CaptionStyleConfig) {
        context.captionPrefsDataStore.edit { prefs ->
            prefs[Keys.PRESET] = config.preset.name
            prefs[Keys.FONT] = config.fontOption.name
            prefs[Keys.MAIN_COLOR] = config.mainColorArgb
            prefs[Keys.HIGHLIGHT_COLOR] = config.highlightColorArgb
            prefs[Keys.SECONDARY_COLOR] = config.secondaryHighlightArgb
            prefs[Keys.FONT_SIZE] = config.fontSizeSp
            prefs[Keys.VERTICAL_POS] = config.verticalPosition
            prefs[Keys.GLOW_INTENSITY] = config.glowIntensity
            prefs[Keys.IS_ITALIC] = config.isItalic
            prefs[Keys.IS_UPPERCASE] = config.isUppercase
            prefs[Keys.SHOW_ACCENT_BAR] = config.showAccentBar
        }
    }

    suspend fun saveLastExportedVideo(uriString: String, fileName: String) {
        context.captionPrefsDataStore.edit { prefs ->
            prefs[Keys.LAST_EXPORT_URI] = uriString
            prefs[Keys.LAST_EXPORT_NAME] = fileName
        }
    }
}
