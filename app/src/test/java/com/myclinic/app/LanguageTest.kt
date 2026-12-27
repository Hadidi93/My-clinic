package com.myclinic.app

import com.myclinic.app.ui.components.languageOf
import org.junit.Assert.assertEquals
import org.junit.Test

class LanguageTest {
    @Test
    fun `an Arabic phone gets Arabic words without choosing it in the app`() = assertEquals("ar", languageOf("", "ar"))

    @Test
    fun `the choice in the app comes before the phone's language`() {
        assertEquals("en", languageOf("en", "ar"))
        assertEquals("ar", languageOf("ar-EG", "en"))
    }

    @Test
    fun `other languages get English, like the rest of the app`() = assertEquals("en", languageOf("", "fr"))
}
