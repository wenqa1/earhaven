package com.lastwave.app.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

enum class AccentMode(val storageValue: String) {
    MANUAL("manual"),
    DYNAMIC("dynamic"),
    MONOCHROME("monochrome");

    companion object {
        fun fromStorage(value: String?): AccentMode =
            entries.firstOrNull { it.storageValue == value } ?: MANUAL
    }
}

enum class ThemeMode(val storageValue: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromStorage(value: String?): ThemeMode =
            entries.firstOrNull { it.storageValue == value } ?: SYSTEM
    }
}

data class ThemePrefs(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accentColor: String = "#E03030",
    val accentLight: String = "#FF6060",
    val accentMode: AccentMode = AccentMode.MANUAL,
    val amoled: Boolean = false,
    /** iOS-style liquid-glass materials. Enabled by default. */
    val liquidGlass: Boolean = true,
    val glassPreset: GlassPreset = GlassPreset.BALANCED,
    val glassCustom: GlassParams? = null,
    val glassHeaderPreset: GlassPreset = GlassPreset.HEADER,
    /** Optional compact Material 3 floating dock instead of the standard bottom tabs. */
    val md3NavBar: Boolean = false,
    /** Whether bottom navigation tabs are completely hidden. */
    val hideNavTabs: Boolean = false,
    /** Haptic feedback on taps, buttons, toggles and gestures across the app. */
    val uiHaptics: Boolean = true,
    /** EarHaven's classic palette. Existing preference keys are kept for upgrades. */
    val earHavenTheme: Boolean = false,
    val useLegacyColors: Boolean = false,
    val appIcon: AppIcon = AppIcon.DEFAULT,
)

@Singleton
class ThemePreferences @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    private object Keys {
        val THEME_MODE = stringPreferencesKey("lw_themeMode")
        val ACCENT_COLOR = stringPreferencesKey("lw_accent")
        val ACCENT_LIGHT = stringPreferencesKey("lw_accentLight")
        val ACCENT_MODE = stringPreferencesKey("lw_accentMode")
        val AMOLED = booleanPreferencesKey("lw_amoled")
        val LIQUID_GLASS = booleanPreferencesKey("lw_liquidGlass")
        val GLASS_PRESET = stringPreferencesKey("lw_glassPreset")
        val GLASS_CUSTOM = stringPreferencesKey("lw_glassCustom")
        val GLASS_HEADER_PRESET = stringPreferencesKey("lw_glassHeaderPreset")
        val MD3_NAV_BAR = booleanPreferencesKey("lw_md3NavBar")
        val HIDE_NAV_TABS = booleanPreferencesKey("lw_hideNavTabs")
        val UI_HAPTICS = booleanPreferencesKey("lw_ui_haptics")
        val EARHAVEN_THEME = booleanPreferencesKey("lw_earhaven_theme")
        /** Pre-rename key, read once and migrated to [EARHAVEN_THEME]. */
        val LEGACY_LASTWAVE_THEME = booleanPreferencesKey("lw_lastwave_theme")
        val USE_LEGACY_COLORS = booleanPreferencesKey("lw_useLegacyColors")
        val APP_ICON = stringPreferencesKey("lw_app_icon")
    }

    val prefs: Flow<ThemePrefs> = dataStore.data
        .recoverPreferences("ThemePreferences")
        .map { p ->
            val storedPreset = p.readSafely(Keys.GLASS_PRESET)
            val customParams = readGlassCustom(p)
            val preset = GlassPreset.entries.firstOrNull { it != GlassPreset.HEADER && it.name == storedPreset }
            val storedHeader = p.readSafely(Keys.GLASS_HEADER_PRESET)
            ThemePrefs(
                themeMode = ThemeMode.fromStorage(p.readSafely(Keys.THEME_MODE)),
                accentColor = p.readSafely(Keys.ACCENT_COLOR) ?: "#E03030",
                accentLight = p.readSafely(Keys.ACCENT_LIGHT) ?: "#FF6060",
                accentMode = AccentMode.fromStorage(p.readSafely(Keys.ACCENT_MODE)),
                amoled = p.readSafely(Keys.AMOLED) ?: false,
                liquidGlass = p.readSafely(Keys.LIQUID_GLASS) ?: true,
                glassPreset = preset?.takeUnless { it == GlassPreset.CUSTOM && customParams == null }
                    ?: GlassPreset.BALANCED,
                glassCustom = customParams,
                glassHeaderPreset = GlassPreset.entries.firstOrNull { it != GlassPreset.CUSTOM && it.name == storedHeader }
                    ?: GlassPreset.HEADER,
                md3NavBar = p.readSafely(Keys.MD3_NAV_BAR) ?: false,
                hideNavTabs = p.readSafely(Keys.HIDE_NAV_TABS) ?: false,
                uiHaptics = p.readSafely(Keys.UI_HAPTICS) ?: true,
                earHavenTheme = p.readSafely(Keys.EARHAVEN_THEME)
                    ?: p.readSafely(Keys.LEGACY_LASTWAVE_THEME)
                    ?: false,
                useLegacyColors = p.readSafely(Keys.USE_LEGACY_COLORS) ?: false,
                appIcon = AppIcon.fromId(p.readSafely(Keys.APP_ICON)),
            )
        }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.storageValue }
    }

    suspend fun setManualAccent(color: String, light: String) {
        dataStore.edit {
            it[Keys.ACCENT_COLOR] = color
            it[Keys.ACCENT_LIGHT] = light
            it[Keys.ACCENT_MODE] = AccentMode.MANUAL.storageValue
            it[Keys.EARHAVEN_THEME] = false
        }
    }

    suspend fun setMode(mode: AccentMode) {
        dataStore.edit {
            it[Keys.ACCENT_MODE] = mode.storageValue
            if (mode == AccentMode.DYNAMIC || mode == AccentMode.MONOCHROME) {
                it[Keys.EARHAVEN_THEME] = false
            }
        }
    }

    suspend fun setAmoled(enabled: Boolean) {
        dataStore.edit { it[Keys.AMOLED] = enabled }
    }

    suspend fun setLiquidGlass(enabled: Boolean) {
        dataStore.edit { it[Keys.LIQUID_GLASS] = enabled }
    }

    suspend fun setGlassPreset(preset: GlassPreset) {
        require(preset != GlassPreset.HEADER)
        dataStore.edit { preferences ->
            if (preset == GlassPreset.CUSTOM && readGlassCustom(preferences) == null) {
                val current = GlassPreset.entries.firstOrNull { it.name == preferences.readSafely(Keys.GLASS_PRESET) }
                val initial = current?.takeUnless { it == GlassPreset.CUSTOM || it == GlassPreset.HEADER } ?: GlassPreset.BALANCED
                preferences[Keys.GLASS_CUSTOM] = glassParamsJson.encodeToString(initial.params)
            }
            preferences[Keys.GLASS_PRESET] = preset.name
        }
    }

    suspend fun setGlassCustomParams(params: GlassParams) {
        val encoded = glassParamsJson.encodeToString(params.normalized())
        dataStore.edit { preferences ->
            preferences[Keys.GLASS_CUSTOM] = encoded
            preferences[Keys.GLASS_PRESET] = GlassPreset.CUSTOM.name
        }
    }

    suspend fun setGlassHeaderPreset(preset: GlassPreset) {
        require(preset != GlassPreset.CUSTOM)
        dataStore.edit { it[Keys.GLASS_HEADER_PRESET] = preset.name }
    }

    suspend fun resetGlassParams() {
        dataStore.edit { preferences ->
            preferences.remove(Keys.GLASS_PRESET)
            preferences.remove(Keys.GLASS_CUSTOM)
            preferences.remove(Keys.GLASS_HEADER_PRESET)
        }
    }

    private fun readGlassCustom(preferences: Preferences): GlassParams? {
        val encoded = preferences.readSafely(Keys.GLASS_CUSTOM) ?: return null
        return try {
            glassParamsJson.decodeFromString<GlassParams>(encoded).normalized()
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    suspend fun setMd3NavBar(enabled: Boolean) {
        dataStore.edit { it[Keys.MD3_NAV_BAR] = enabled }
    }

    suspend fun setHideNavTabs(enabled: Boolean) {
        dataStore.edit { it[Keys.HIDE_NAV_TABS] = enabled }
    }

    suspend fun setUiHaptics(enabled: Boolean) {
        dataStore.edit { it[Keys.UI_HAPTICS] = enabled }
    }

    suspend fun setLegacyColors(enabled: Boolean) {
        dataStore.edit { it[Keys.USE_LEGACY_COLORS] = enabled }
    }

    /**
     * Moves the pre-rename [Keys.LEGACY_LASTWAVE_THEME] value to
     * [Keys.EARHAVEN_THEME] so upgraded installs keep their choice.
     * Idempotent; a no-op when the legacy key is absent.
     */
    suspend fun migrateLegacyThemeKey() {
        dataStore.edit {
            val legacy = it[Keys.LEGACY_LASTWAVE_THEME] ?: return@edit
            if (it[Keys.EARHAVEN_THEME] == null) it[Keys.EARHAVEN_THEME] = legacy
            it.remove(Keys.LEGACY_LASTWAVE_THEME)
        }
    }

    suspend fun setEarHavenTheme(enabled: Boolean) {
        dataStore.edit {
            it[Keys.EARHAVEN_THEME] = enabled
            it.remove(Keys.LEGACY_LASTWAVE_THEME)
            if (enabled) {
                it[Keys.ACCENT_COLOR] = EARHAVEN_CLASSIC_ACCENT
                it[Keys.ACCENT_LIGHT] = EARHAVEN_CLASSIC_ACCENT
                it[Keys.ACCENT_MODE] = AccentMode.MANUAL.storageValue
            }
        }
    }

    suspend fun setAppIcon(icon: AppIcon) {
        dataStore.edit { it[Keys.APP_ICON] = icon.id }
    }
}

private val glassParamsJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    allowSpecialFloatingPointValues = true
}

internal const val EARHAVEN_CLASSIC_ACCENT = "#91B7AB"
