package com.myclinic.app

import com.myclinic.app.ui.about.AppInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AboutTest {
    @Test
    fun `the support details are only the version and the phone`() {
        assertEquals("My Clinic 1.0.64 (test version)\nDemo X1, Android 14", AppInfo("1.0.64", true, "Demo X1, Android 14").supportDetails)
        assertEquals("My Clinic 1.0.64\nDemo X1, Android 14", AppInfo("1.0.64", false, "Demo X1, Android 14").supportDetails)
    }

    @Test
    fun `the licence texts are complete`() {
        val text = File("../shared/src/commonMain/composeResources/files/licenses.txt").readText()
        listOf("END OF TERMS AND CONDITIONS", "Jan Tennert", "QOS.ch", "ZETETIC LLC", "SQLite").forEach { assertTrue(it, it in text) }
    }
}
