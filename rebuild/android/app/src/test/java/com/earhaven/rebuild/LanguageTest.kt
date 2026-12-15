package com.earhaven.rebuild

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageTest {
    @Test fun savedValuesSurviveUpgrade() {
        for (choice in Language.entries) {
            assertEquals(choice, Language.restore(choice.name))
            assertEquals(choice, Language.restore(choice.tag))
        }
        assertEquals(Language.English, Language.restore("en"))
        assertEquals("en-US", Language.restore("English").tag)
        assertEquals(Language.System, Language.restore("future-language"))
    }

    @Test fun frameworkWinsAndResetDoesNotResurrectTheLegacyChoice() {
        assertEquals(Language.BritishEnglish, Language.platformChoice(Locale.UK, "English"))
        assertEquals(Language.English, Language.platformChoice(null, "English"))
        assertEquals(Language.System, Language.platformChoice(null, null))
        assertNull(Language.System.tag)
    }

    @Test fun explicitEnglishHasARegionNotJustALabel() {
        assertEquals("US", Locale.forLanguageTag(Language.English.tag!!).country)
        assertEquals("GB", Locale.forLanguageTag(Language.BritishEnglish.tag!!).country)
        assertEquals(Language.English, Language.platformChoice(Locale.ENGLISH, null))
        assertEquals(Language.English, Language.platformChoice(Locale.US, null))
    }

    @Test fun supportedRegionalVariantsResolve() {
        assertEquals(Language.Japanese, Language.platformChoice(Locale.JAPAN, null))
        assertEquals(Language.Korean, Language.platformChoice(Locale.KOREA, null))
        assertEquals(Language.Chinese, Language.platformChoice(Locale.SIMPLIFIED_CHINESE, null))
        assertEquals(Language.Chinese, Language.platformChoice(Locale.forLanguageTag("zh-Hans-SG"), null))
    }

    @Test fun unlistedRegionsStayUnderSystemControl() {
        for (tag in listOf("fr-FR", "zh-Hant", "zh-TW", "en-AU")) {
            assertEquals(Language.System, Language.platformChoice(Locale.forLanguageTag(tag), "English"))
        }
    }
}
