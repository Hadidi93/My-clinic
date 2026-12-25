package com.myclinic.domain.appointment

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class ReminderTest {
    private val start = Instant.parse("2030-01-10T15:05:00Z") // a Thursday
    private val cairo = TimeZone.of("Africa/Cairo")

    private fun text(lang: String, wording: ReminderWording = ReminderWording(), at: Instant = start) =
        Reminder.text(wording, lang, "Dr. Demo Ahmed", "Demo Clinic", at, cairo)

    @Test
    fun `the standard message says who, where and when`() {
        assertEquals(
            "Hello, this is a reminder of your appointment with Dr. Demo Ahmed at Demo Clinic on Thursday 10 January 2030 at 5:05 PM. " +
                "To change or cancel it, please reply to this message.",
            text("en"),
        )
        val ar = text("ar")
        assertTrue(ar, "د. Demo Ahmed في Demo Clinic يوم الخميس 10 يناير 2030 الساعة 5:05 مساءً" in ar)
        assertFalse("{" in ar)
    }

    @Test
    fun `midnight and noon are written the usual way`() {
        assertTrue("12:00 AM" in text("en", at = Instant.parse("2030-01-09T22:00:00Z")))
        assertTrue("12:00 PM" in text("en", at = Instant.parse("2030-01-10T10:00:00Z")))
    }

    @Test
    fun `own wording is used only if it says when`() {
        assertEquals("Come Thursday 10 January 2030, 5:05 PM", text("en", ReminderWording(en = "Come {date}, {time}")))
        assertFalse(Reminder.isUsable("Come {date}"))
        assertTrue("falls back to the standard one", "Demo Clinic" in text("en", ReminderWording(en = "Come soon")))
    }

    @Test
    fun `phone numbers get their country`() {
        for (p in listOf("01012345678", "٠١٠١٢٣٤٥٦٧٨", "+201012345678", "00201012345678", "201012345678", "010 1234-5678", "+2001012345678", "1012345678")) {
            assertEquals(p, "201012345678", Reminder.whatsAppNumber(p))
        }
        assertEquals("966501234567", Reminder.whatsAppNumber("+966 50 123 4567"))
        for (p in listOf(null, "", "0223456789", "12345", "+20223456789", "0101234567")) assertNull(p, Reminder.whatsAppNumber(p))
    }

    @Test
    fun `the link carries the whole text safely`() {
        val message = "موعد & 5:05 #1+2%\nنعم"
        val link = Reminder.whatsAppLink("201012345678", message)
        assertTrue(link.startsWith("whatsapp://send?phone=201012345678&text="))
        val encoded = link.substringAfter("&text=")
        assertTrue(encoded.all { it.code < 128 } && encoded.none { it in "&# +" })
        assertEquals(message, URLDecoder.decode(encoded, "UTF-8"))
    }
}
