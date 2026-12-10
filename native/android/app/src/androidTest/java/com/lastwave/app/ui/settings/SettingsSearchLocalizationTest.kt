package com.lastwave.app.ui.settings

import android.content.Context
import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lastwave.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SettingsSearchLocalizationTest {
    @Test
    fun chineseQueriesFindLocalizedSettingsAndEnglishAliasesStillWork() {
        val context = contextFor(Locale.SIMPLIFIED_CHINESE)
        val entries = SettingsSearchIndex.entriesFor(context)

        val equalizer = FuzzyMatcher.search("均衡器", entries).first()
        assertEquals("audio.equalizer", equalizer.entry.id)
        assertEquals("均衡器", equalizer.entry.title)
        assertEquals("音频输出与响度", equalizer.entry.section)
        assertEquals(listOf(0..2), equalizer.titleMatchedRanges)
        assertTrue(FuzzyMatcher.search("Equalizer", entries).any { it.entry.id == "audio.equalizer" })
        assertEquals("appearance.liquid_glass", FuzzyMatcher.search("毛玻璃", entries).first().entry.id)
        assertEquals("storage.webdav", FuzzyMatcher.search("飞牛", entries).first().entry.id)
        val platforms = FuzzyMatcher.search("网易云音乐", entries).first().entry
        assertEquals(PLATFORM_CONNECTIONS_SETTING_ID, platforms.id)
        assertEquals("平台同步", platforms.title)
        assertEquals(PLATFORM_CONNECTIONS_SETTING_ID, FuzzyMatcher.search("SMB", entries).first().entry.id)
        assertEquals("声破天", context.getString(R.string.platform_connections_spotify_title))
        assertEquals("油管音乐", context.getString(R.string.platform_connections_youtube))
        assertTrue(FuzzyMatcher.search("声破天", entries).any { it.entry.id == "spotify.account" })
        assertTrue(FuzzyMatcher.search("油管音乐", entries).any { it.entry.id == "youtube.account" })
        assertTrue(FuzzyMatcher.search("导出备份", entries).any { it.entry.id == "backup.create" })
        val livePlaylists = FuzzyMatcher.search("实时同步歌单", entries).first().entry
        assertEquals("spotify.live_playlists", livePlaylists.id)
        assertTrue(livePlaylists.subtitle.startsWith("连接 Spotify 后"))
        val preferCanvas = FuzzyMatcher.search("优先使用 Spotify Canvas", entries).first().entry
        assertEquals("spotify.prefer_canvas", preferCanvas.id)
        assertTrue(preferCanvas.subtitle.startsWith("需要连接 Spotify"))
        assertEquals("找到 2 项设置", context.resources.getQuantityString(R.plurals.settings_search_results, 2, 2))
    }

    @Test
    fun englishSearchUsesEnglishTitlesAndResultCounts() {
        val context = contextFor(Locale.US)
        val entries = SettingsSearchIndex.entriesFor(context)

        assertEquals("Equalizer", FuzzyMatcher.search("Equalizer", entries).first().entry.title)
        assertEquals(PLATFORM_CONNECTIONS_SETTING_ID, FuzzyMatcher.search("Connect other platforms", entries).first().entry.id)
        assertTrue(entries.none { it.id == "library.modules" || it.id == "youtube.history" || it.parentTab == SettingsTab.SCROBBLERS })
        val livePlaylists = FuzzyMatcher.search("Live sync playlists", entries).first().entry
        assertEquals("spotify.live_playlists", livePlaylists.id)
        assertTrue(livePlaylists.subtitle.startsWith("Connect Spotify"))
        val preferCanvas = FuzzyMatcher.search("Prefer Spotify Canvas", entries).first().entry
        assertEquals("spotify.prefer_canvas", preferCanvas.id)
        assertTrue(preferCanvas.subtitle.startsWith("Requires a Spotify connection"))
        assertEquals("EarHaven releases", entries.first { it.id == "about.earhaven_releases" }.title)
        assertEquals("1 setting found", context.resources.getQuantityString(R.plurals.settings_search_results, 1, 1))
        assertEquals("2 settings found", context.resources.getQuantityString(R.plurals.settings_search_results, 2, 2))
    }

    private fun contextFor(locale: Locale): Context {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return context.createConfigurationContext(Configuration().apply { setLocale(locale) })
    }
}
