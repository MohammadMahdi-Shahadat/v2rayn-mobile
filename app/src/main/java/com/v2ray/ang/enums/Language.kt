package com.v2ray.ang.enums

import androidx.core.os.LocaleListCompat
import java.util.Locale

enum class Language(
    val code: String,
    val languageTag: String,
    val nativeName: String,
) {
    AUTO("auto", "", "خودکار / Auto"),
    PERSIAN("fa", "fa", "فارسی"),
    ENGLISH("en", "en", "English");

    val locale: Locale?
        get() = languageTag.takeIf { it.isNotEmpty() }?.let(Locale::forLanguageTag)

    fun toLocaleList(): LocaleListCompat =
        if (languageTag.isEmpty()) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(languageTag)
        }

    companion object {
        val languageEntries: List<String>
            get() = entries.map { it.nativeName }

        val languageValues: List<String>
            get() = entries.map { it.code }

        fun fromCode(code: String): Language {
            return entries.find { it.code == code } ?: AUTO
        }

        fun fromLanguageTag(languageTag: String?): Language {
            if (languageTag.isNullOrBlank()) return AUTO

            entries.find {
                it.languageTag.equals(languageTag, ignoreCase = true) ||
                    it.code.equals(languageTag, ignoreCase = true)
            }?.let { return it }

            val locale = Locale.forLanguageTag(languageTag)
            return entries.find { lang ->
                val l = lang.locale ?: return@find false
                l.language == locale.language && (l.country.isEmpty() || l.country == locale.country)
            } ?: entries.find { lang ->
                lang.locale?.language == locale.language
            } ?: AUTO
        }
    }
}
