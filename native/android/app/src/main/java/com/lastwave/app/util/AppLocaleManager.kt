package com.lastwave.app.util

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import com.lastwave.app.data.local.AppLanguage
import com.lastwave.app.data.local.SettingsPreferences
import com.lastwave.app.data.local.appLocale
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * An empty framework locale list follows the device language on API 33+.
 * Earlier releases read the preference mirror before Activity creation.
 */
@Singleton
class AppLocaleManager @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val settingsPreferences: SettingsPreferences,
    private val applicationScope: CoroutineScope,
) {
    @Volatile
    private var started = false
    private val localeChange = Mutex()

    /** Call once from EarHavenApplication.onCreate. Never throws. */
    fun start() {
        if (started) return
        started = true
        applicationScope.launch {
            try {
                syncFromSystemIfNeeded()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("AppLocaleManager", "Could not sync app language", error)
            }
        }
    }

    /**
     * Persist + apply a new language. Safe from any thread; the framework
     * call is marshalled to main (it may restart the Activity).
     */
    fun applyLanguage(language: AppLanguage) {
        applicationScope.launch {
            try {
                localeChange.withLock {
                    val selected = AppLanguage.forRelease(language.tag)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        withContext(Dispatchers.Main) { setFrameworkLocale(appContext, selected) }
                    }
                    settingsPreferences.setAppLanguage(selected)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("AppLocaleManager", "Could not update app language", error)
            }
        }
    }

    /**
     * API 33+: if the framework holds a different value than DataStore
     * (user changed it via system Settings), adopt it so the in-app picker
     * shows the truth. Called when MainActivity returns to the foreground.
     */
    suspend fun syncFromSystemIfNeeded() = withContext(Dispatchers.IO) {
        localeChange.withLock {
            val persistedTag = settingsPreferences.readLanguageTagSync()
            val adopted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                AppLanguage.forRelease(readFrameworkTag(appContext))
            } else {
                AppLanguage.forRelease(persistedTag)
            }
            if (adopted.tag != persistedTag || adopted.tag != settingsPreferences.settings.first().appLanguageTag) {
                settingsPreferences.setAppLanguage(adopted)
            }
        }
    }

    companion object {
        private const val FOLLOW_SYSTEM_MIGRATED = "follow_system_migrated"
        private const val FRAMEWORK_LOCALE_MIGRATED = "framework_locale_migrated"

        /** Reset the old fixed locale and transfer post-reset choices on a device upgrade. */
        fun migrateLegacyPreference(context: Context) {
            migrateLegacySyncFile(context)
            val preferences = context.getSharedPreferences(AppLanguage.SYNC_FILE, Context.MODE_PRIVATE)
            val followsSystemMigrated = preferences.getBoolean(FOLLOW_SYSTEM_MIGRATED, false)
            val frameworkAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            if (followsSystemMigrated && (!frameworkAvailable ||
                    preferences.getBoolean(FRAMEWORK_LOCALE_MIGRATED, false))
            ) return

            val legacy = AppLanguage.forRelease(preferences.getString(AppLanguage.SYNC_KEY, null))
            val edit = preferences.edit()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val frameworkTag = readFrameworkTag(context)
                if (followsSystemMigrated && frameworkTag == null && legacy != AppLanguage.SYSTEM) {
                    setFrameworkLocale(context, legacy)
                } else if (!followsSystemMigrated && legacy == AppLanguage.CHINESE_SIMPLIFIED &&
                    AppLanguage.forRelease(frameworkTag) == legacy
                ) {
                    setFrameworkLocale(context, AppLanguage.SYSTEM)
                }
                edit.putBoolean(FRAMEWORK_LOCALE_MIGRATED, true)
            }
            if (!followsSystemMigrated) {
                edit.remove(AppLanguage.SYNC_KEY).putBoolean(FOLLOW_SYSTEM_MIGRATED, true)
            }
            edit.apply()
        }

        /**
         * Copies the pre-rename SharedPreferences file into [AppLanguage.SYNC_FILE]
         * when the new file has not been written yet, so upgraded installs keep
         * their selected language. Idempotent; the old file is left untouched.
         */
        private fun migrateLegacySyncFile(context: Context) {
            val current = context.getSharedPreferences(AppLanguage.SYNC_FILE, Context.MODE_PRIVATE)
            if (current.contains(AppLanguage.SYNC_KEY) || current.contains(FOLLOW_SYSTEM_MIGRATED)) return
            val entries = context
                .getSharedPreferences(AppLanguage.LEGACY_SYNC_FILE, Context.MODE_PRIVATE)
                .all
            if (entries.isEmpty()) return
            val editor = current.edit()
            (entries[AppLanguage.SYNC_KEY] as? String)?.let { editor.putString(AppLanguage.SYNC_KEY, it) }
            (entries[FOLLOW_SYSTEM_MIGRATED] as? Boolean)?.let { editor.putBoolean(FOLLOW_SYSTEM_MIGRATED, it) }
            (entries[FRAMEWORK_LOCALE_MIGRATED] as? Boolean)?.let { editor.putBoolean(FRAMEWORK_LOCALE_MIGRATED, it) }
            editor.apply()
        }

        @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun setFrameworkLocale(context: Context, language: AppLanguage) {
            val manager = context.getSystemService(LocaleManager::class.java) ?: return
            manager.applicationLocales = if (language == AppLanguage.SYSTEM) LocaleList.getEmptyLocaleList()
                else LocaleList.forLanguageTags(language.tag)
        }

        /** Null/blank when the framework list is empty (= follow system). */
        fun readFrameworkTag(context: Context): String? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
            return try {
                val manager = context.getSystemService(LocaleManager::class.java)
                    ?: return null
                val list = manager.applicationLocales
                if (list.isEmpty) null else list[0]?.toLanguageTag()
            } catch (_: Exception) {
                null
            } catch (_: LinkageError) {
                null
            }
        }

        /** Pick from the device's original language order, before resource matching reorders it. */
        fun wrap(base: Context): Context {
            val frameworkAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            val appTag = if (frameworkAvailable) readFrameworkTag(base) else {
                base.getSharedPreferences(AppLanguage.SYNC_FILE, Context.MODE_PRIVATE)
                    .getString(AppLanguage.SYNC_KEY, null)
            }
            val chosen = AppLanguage.forRelease(appTag)
            val locale = when {
                chosen != AppLanguage.SYSTEM -> chosen.appLocale()
                else -> {
                    val systemLocales = if (frameworkAvailable) {
                        base.getSystemService(LocaleManager::class.java)?.systemLocales
                    } else null
                    val primary = systemLocales?.get(0) ?: Resources.getSystem().configuration.locales[0]
                    when (primary?.language) {
                        "zh" -> Locale.SIMPLIFIED_CHINESE
                        "en" -> primary
                        else -> Locale.ENGLISH
                    }
                }
            }
            val current = base.resources.configuration.locales
            if (current.size() == 1 && current[0] == locale) return base
            return base.createConfigurationContext(Configuration().apply { setLocale(locale) })
        }
    }
}
