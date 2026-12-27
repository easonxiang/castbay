package com.weenas.castbay.service

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLanguageTest {
    @Test
    fun traditionalChineseUsesTaiwanResources() {
        val locale = AppLanguage.localeFor(ReceiverSettings.LANGUAGE_ZH_TW)
        assertEquals(Locale.TRADITIONAL_CHINESE, locale)
        assertEquals("TW", locale?.country)
    }

    @Test
    fun existingSimplifiedPreferenceKeepsItsMeaning() {
        assertEquals("zh", ReceiverSettings.LANGUAGE_ZH)
        assertEquals(Locale.SIMPLIFIED_CHINESE, AppLanguage.localeFor("zh"))
        assertTrue(ReceiverSettings.LANGUAGES.containsAll(listOf("system", "zh", "zh-TW", "en", "ja", "tr")))
    }

    @Test
    fun systemLanguageRemainsUnchangedAndEnglishIsExplicit() {
        assertNull(AppLanguage.localeFor(ReceiverSettings.LANGUAGE_SYSTEM))
        assertEquals(Locale.ENGLISH, AppLanguage.localeFor(ReceiverSettings.LANGUAGE_EN))
    }

    @Test
    fun languagesAreNamedInThemselves() {
        assertEquals("简体中文", AppLanguage.nativeName("zh"))
        assertEquals("繁體中文", AppLanguage.nativeName("zh-TW"))
        assertEquals("English", AppLanguage.nativeName("en"))
        // Languages that come later from Weblate, once added to ReceiverSettings.LANGUAGES.
        assertEquals("日本語", AppLanguage.nativeName("ja"))
        assertEquals("Deutsch", AppLanguage.nativeName("de"))
    }

    @Test
    fun turkishSelectionUsesTurkishResources() {
        assertEquals(Locale.forLanguageTag("tr"), AppLanguage.localeFor(ReceiverSettings.LANGUAGE_TR))
        assertEquals("Türkçe", AppLanguage.nativeName(ReceiverSettings.LANGUAGE_TR))
    }

    @Test
    fun japaneseSelectionUsesJapaneseResources() {
        assertEquals(Locale.JAPANESE, AppLanguage.localeFor(ReceiverSettings.LANGUAGE_JA))
        assertEquals("日本語", AppLanguage.nativeName(ReceiverSettings.LANGUAGE_JA))
    }
}
