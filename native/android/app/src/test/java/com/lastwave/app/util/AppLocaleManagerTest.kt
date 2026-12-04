package com.lastwave.app.util

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import com.lastwave.app.data.local.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-rUS", manifest = Config.NONE, application = Application::class)
class AppLocaleManagerTest {
    private val application = RuntimeEnvironment.getApplication()
    private val preferences = application.getSharedPreferences(AppLanguage.SYNC_FILE, Context.MODE_PRIVATE)

    @Test
    fun upgradeFollowsSystemAndPreservesLaterOverrides() {
        val deviceContext = application.createConfigurationContext(
            Configuration().apply { setLocale(Locale.US) },
        )
        preferences.edit().putString(AppLanguage.SYNC_KEY, AppLanguage.CHINESE_SIMPLIFIED.tag).commit()

        AppLocaleManager.migrateLegacyPreference(deviceContext)
        assertEquals(Locale.US, localeOf(deviceContext))

        preferences.edit().putString(AppLanguage.SYNC_KEY, AppLanguage.CHINESE_SIMPLIFIED.tag).commit()
        AppLocaleManager.migrateLegacyPreference(deviceContext)
        assertEquals(Locale.SIMPLIFIED_CHINESE, localeOf(deviceContext))

        preferences.edit().putString(AppLanguage.SYNC_KEY, AppLanguage.SYSTEM.tag).commit()
        assertEquals(Locale.US, localeOf(deviceContext))
    }

    @Test
    @Config(qualifiers = "zh-rTW")
    fun traditionalChineseDeviceUsesShippedChineseCopy() {
        val deviceContext = application.createConfigurationContext(
            Configuration().apply { setLocale(Locale.ENGLISH) },
        )
        assertEquals(Locale.SIMPLIFIED_CHINESE, localeOf(deviceContext))
    }

    @Test
    @Config(sdk = [29, 33], qualifiers = "fr-rFR")
    fun unsupportedDeviceLanguageFallsBackToEnglishWhenAppResourcesResolveToChinese() {
        val context = application.createConfigurationContext(Configuration().apply {
            setLocales(LocaleList(Locale.SIMPLIFIED_CHINESE, Locale.FRANCE))
        })

        assertEquals("en", AppLocaleManager.wrap(context).resources.configuration.locales.toLanguageTags())
    }

    @Test
    @Config(sdk = [33], qualifiers = "zh-rTW")
    fun explicitEnglishOverridesChineseDeviceOnAndroid13() {
        val manager = checkNotNull(application.getSystemService(LocaleManager::class.java))
        manager.applicationLocales = LocaleList.forLanguageTags("en")

        assertEquals("en", AppLocaleManager.wrap(application).resources.configuration.locales.toLanguageTags())
    }

    @Test
    @Config(sdk = [33])
    fun android13UpgradeTransfersOverrideOnceAndRespectsLaterFrameworkReset() {
        val manager = checkNotNull(application.getSystemService(LocaleManager::class.java))
        preferences.edit().putBoolean("follow_system_migrated", true)
            .putString(AppLanguage.SYNC_KEY, AppLanguage.ENGLISH.tag).commit()

        AppLocaleManager.migrateLegacyPreference(application)
        assertEquals("en", manager.applicationLocales.toLanguageTags())

        manager.applicationLocales = LocaleList.getEmptyLocaleList()
        AppLocaleManager.migrateLegacyPreference(application)
        assertEquals("", manager.applicationLocales.toLanguageTags())
    }

    private fun localeOf(context: Context): Locale? =
        AppLocaleManager.wrap(context).resources.configuration.locales[0]
}
