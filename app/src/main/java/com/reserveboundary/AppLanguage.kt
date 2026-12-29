package com.reserveboundary

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

object AppLanguage {
    const val ENGLISH = "en"
    const val HEBREW = "iw"

    // No app-specific locale means the activity follows the system configuration.
    fun isHebrew(language: String?): Boolean = language == HEBREW || language == "he"

    fun setLanguage(languageTag: String) {
        val normalized = if (isHebrew(languageTag)) HEBREW else ENGLISH
        val current = AppCompatDelegate.getApplicationLocales()[0]?.language
        if (current == normalized || (isHebrew(current) && normalized == HEBREW)) return
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(normalized))
    }
}
