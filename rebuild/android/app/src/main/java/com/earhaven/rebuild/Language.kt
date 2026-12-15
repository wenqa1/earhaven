package com.earhaven.rebuild

import java.util.Locale

/** English is the existing persisted choice, now explicitly US English. */
internal enum class Language(val tag: String?, val autonym: String?) {
    System(null, null),
    Chinese("zh-Hans", "简体中文"),
    TraditionalChinese("zh-Hant", "繁體中文"),
    BritishEnglish("en-GB", "English (UK)"),
    English("en-US", "English (US)"),
    Japanese("ja", "日本語"),
    Korean("ko", "한국어");

    companion object {
        fun restore(saved: String?): Language =
            if (saved == "en") English else entries.firstOrNull { it.name == saved || it.tag == saved } ?: System

        // Only the per-app override belongs here, not the system's effective locale.
        // A pre-33 preference is used once if Android has no override of its own.
        fun platformChoice(override: Locale?, legacy: String?): Language {
            if (override == null) return restore(legacy)
            return when (override.language) {
                "zh" -> when {
                    override.script == "Hans" -> Chinese
                    override.script == "Hant" -> TraditionalChinese
                    override.script.isNotEmpty() -> System
                    override.country in setOf("TW", "HK", "MO") -> TraditionalChinese
                    else -> Chinese
                }
                "en" -> when (override.country) {
                    "GB" -> BritishEnglish
                    "US", "" -> English
                    else -> System // Keep the OS's other regional formats.
                }
                "ja" -> Japanese
                "ko" -> Korean
                else -> System
            }
        }
    }
}
