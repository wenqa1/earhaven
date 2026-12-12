package com.lastwave.app.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeGlassPreferencesTest {
    private val enabledKey = booleanPreferencesKey("lw_liquidGlass")
    private val presetKey = stringPreferencesKey("lw_glassPreset")
    private val customKey = stringPreferencesKey("lw_glassCustom")

    @Test
    fun oldPreferencesKeepTheGlassSwitchAndUseBalanced() = runTest {
        val store = MemoryPreferences(preferencesOf(enabledKey to false))

        val saved = ThemePreferences(store).prefs.first()

        assertFalse(saved.liquidGlass)
        assertEquals(GlassPreset.BALANCED, saved.glassPreset)
        assertEquals(GlassPreset.HEADER, saved.glassHeaderPreset)
    }

    @Test
    fun aCustomRecipeSurvivesSelectingAnotherPresetAndResetClearsIt() = runTest {
        val store = MemoryPreferences(preferencesOf(enabledKey to false))
        val preferences = ThemePreferences(store)
        val custom = GlassParams(blurDp = 0f, chromaticAberration = true, scrimDarkAlpha = 0.28f)

        preferences.setGlassCustomParams(custom)
        assertEquals(1, store.editCount)
        val saved = ThemePreferences(store).prefs.first()
        assertEquals(GlassPreset.CUSTOM, saved.glassPreset)
        assertEquals(custom, saved.glassCustom)

        preferences.setGlassPreset(GlassPreset.CLEAR)
        val reselected = ThemePreferences(store).prefs.first()
        assertEquals(GlassPreset.CLEAR, reselected.glassPreset)
        assertEquals(custom, reselected.glassCustom)

        preferences.setGlassPreset(GlassPreset.CUSTOM)
        val reopened = ThemePreferences(store).prefs.first()
        assertEquals(GlassPreset.CUSTOM, reopened.glassPreset)
        assertEquals(custom, reopened.glassCustom)

        preferences.resetGlassParams()
        val restored = ThemePreferences(store).prefs.first()
        assertEquals(4, store.editCount)
        assertEquals(GlassPreset.BALANCED, restored.glassPreset)
        assertFalse(restored.liquidGlass)
        assertNull(restored.glassCustom)
        assertNull(store.data.first()[customKey])
    }

    @Test
    fun damagedCustomJsonUsesTheBalancedPreset() = runTest {
        val store = MemoryPreferences(preferencesOf(
            presetKey to GlassPreset.CUSTOM.name,
            customKey to "{bad json",
        ))

        assertEquals(GlassPreset.BALANCED, ThemePreferences(store).prefs.first().glassPreset)
    }

    @Test
    fun readingCustomPreservesValidFieldsAlongsideUnsafeAndUnknownValues() = runTest {
        val store = MemoryPreferences(preferencesOf(
            presetKey to GlassPreset.CUSTOM.name,
            customKey to """{"blurDp":NaN,"refractionHeight":2,"scrimDarkAlpha":-Infinity,"depthEffect":true,"future":1}""",
        ))

        val saved = ThemePreferences(store).prefs.first()

        assertEquals(GlassPreset.CUSTOM, saved.glassPreset)
        assertEquals(GlassParams(refractionHeight = 0.5f, depthEffect = true), saved.glassCustom)
    }

    @Test
    fun savingUnsafeValuesWritesAFiniteRecipe() = runTest {
        val store = MemoryPreferences(preferencesOf())
        val preferences = ThemePreferences(store)

        preferences.setGlassCustomParams(GlassParams(
            blurDp = 41f,
            scrimDarkAlpha = 1f,
            brightness = -0.75f,
            highlightWidthDp = Float.NEGATIVE_INFINITY,
            shadowAlpha = -1f,
            pressScale = 0.45f,
        ))

        val expected = GlassParams(
            blurDp = 40f,
            scrimDarkAlpha = 0.8f,
            brightness = -0.5f,
            shadowAlpha = 0f,
            pressScale = 1f,
        )
        assertEquals(expected, preferences.prefs.first().glassCustom)
        val encoded = requireNotNull(store.data.first()[customKey])
        assertFalse(encoded.contains("Infinity"))
        assertFalse(encoded.contains("NaN"))
    }

    @Test
    fun headerPresetIsIndependentAndResetRestoresTheHeaderDefault() = runTest {
        val store = MemoryPreferences(preferencesOf())
        val preferences = ThemePreferences(store)

        preferences.setGlassHeaderPreset(GlassPreset.FROSTED)
        preferences.setGlassPreset(GlassPreset.CLEAR)
        val saved = ThemePreferences(store).prefs.first()
        assertEquals(GlassPreset.CLEAR, saved.glassPreset)
        assertEquals(GlassPreset.FROSTED, saved.glassHeaderPreset)

        preferences.resetGlassParams()
        assertEquals(GlassPreset.HEADER, ThemePreferences(store).prefs.first().glassHeaderPreset)
    }

    @Test
    fun legacyClassicThemeKeyIsReadAndMigratedToTheNewKey() = runTest {
        val legacyKey = booleanPreferencesKey("lw_lastwave_theme")
        val currentKey = booleanPreferencesKey("lw_earhaven_theme")
        val store = MemoryPreferences(preferencesOf(legacyKey to true))
        val preferences = ThemePreferences(store)

        assertTrue(preferences.prefs.first().earHavenTheme)

        preferences.migrateLegacyThemeKey()

        val migrated = store.data.first()
        assertEquals(true, migrated[currentKey])
        assertNull(migrated[legacyKey])
    }

    @Test
    fun theNewClassicThemeKeyWinsOverTheLegacyOne() = runTest {
        val legacyKey = booleanPreferencesKey("lw_lastwave_theme")
        val currentKey = booleanPreferencesKey("lw_earhaven_theme")
        val store = MemoryPreferences(preferencesOf(legacyKey to true, currentKey to false))

        assertFalse(ThemePreferences(store).prefs.first().earHavenTheme)
    }

    private class MemoryPreferences(initial: Preferences) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        override val data = state
        var editCount = 0
            private set

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(state.value).also {
                editCount += 1
                state.value = it
            }
    }
}
