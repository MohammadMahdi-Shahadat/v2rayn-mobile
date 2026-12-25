package com.v2ray.ang.enums

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LanguageTest {
    @Test
    fun codesAndTagsFindTheirLanguage() {
        assertEquals(Language.PERSIAN, Language.fromCode("fa"))
        assertEquals(Language.ENGLISH, Language.fromCode("en"))
        assertEquals(Language.AUTO, Language.fromCode("auto"))
        assertEquals(Language.PERSIAN, Language.fromLanguageTag("fa-IR"))
        assertEquals(Language.ENGLISH, Language.fromLanguageTag("en-US"))
    }

    @Test
    fun languagesOfOldBackupsFallBackToTheSystemLanguage() {
        assertEquals(Language.AUTO, Language.fromCode("zh-rCN"))
        assertEquals(Language.AUTO, Language.fromLanguageTag("ru"))
        assertEquals(Language.AUTO, Language.fromLanguageTag(null))
        assertEquals(Language.AUTO, Language.fromLanguageTag(""))
    }
}
