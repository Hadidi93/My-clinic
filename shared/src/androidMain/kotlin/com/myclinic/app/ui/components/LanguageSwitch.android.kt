package com.myclinic.app.ui.components

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

actual fun currentAppLanguage(): String =
    languageOf(AppCompatDelegate.getApplicationLocales().toLanguageTags(), Locale.getDefault().language)

/** The language chosen in the app; if none was, the phone's, as Android does for the other texts. */
fun languageOf(chosen: String, phone: String): String = if (chosen.ifEmpty { phone }.startsWith("ar")) "ar" else "en"

// AppCompat restarts the screens in the new language (and right-to-left for Arabic).
actual fun setAppLanguage(language: String) {
    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(language))
}
