package com.myclinic.domain.appointment

import com.myclinic.domain.consult.ConsultRules
import com.myclinic.domain.model.RecordSection
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.RecordTable
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Demo data only. */
class DiaryTest {
    private val zone = TimeZone.of("Africa/Cairo") // UTC+2 in winter
    private val day = LocalDate(2026, 12, 28)
    private fun at(time: String) = Instant.parse("2026-12-28T$time:00Z")
    private fun ap(id: String, time: String, minutes: Int = 20, status: String = "booked", doctor: String = "me") =
        Appointment(id, "p", doctor, at(time).toString(), minutes, status = status)
    private fun diary(vararg a: Appointment, deletedAt: String? = null) =
        Diary.all(listOf(PatientRecord(Patient("p", "me", "Demo", deletedAt = deletedAt), appointments = a.toList())), "me")

    @Test
    fun `my diary is in time order, without colleagues' visits or deleted patients`() {
        assertEquals(listOf("a", "b"), diary(ap("b", "09:00"), ap("a", "08:00"), ap("x", "08:30", doctor = "other")).map { it.appointment.id })
        assertTrue(diary(ap("a", "08:00"), deletedAt = "2026-12-01T00:00:00Z").isEmpty())
    }

    @Test
    fun `a day follows the local calendar`() {
        val late = diary(Appointment("a", "p", "me", "2026-12-27T22:30:00Z")) // 00:30 on the 28th in Cairo
        assertEquals(1, Diary.onDay(late, day, zone).size)
        assertEquals(0, Diary.onDay(late, LocalDate(2026, 12, 27), zone).size)
    }

    @Test
    fun `overlaps are found, visits back to back are fine`() {
        val d = diary(ap("a", "08:00"), ap("gone", "09:00", status = "cancelled"), ap("missed", "10:00", status = "no_show"))
        fun hit(time: String, minutes: Int = 20, ignore: String? = null) = Diary.overlapping(d, at(time), minutes, ignore).map { it.appointment.id }
        assertEquals(listOf("a"), hit("08:10"))
        assertEquals(listOf("a"), hit("07:50"))
        assertEquals(listOf("a"), hit("07:00", 240))
        assertTrue(hit("08:20").isEmpty())
        assertTrue(hit("07:40").isEmpty())
        assertTrue(hit("09:00").isEmpty() && hit("10:00").isEmpty())
        assertTrue("moving a visit doesn't clash with itself", hit("08:10", ignore = "a").isEmpty())
    }

    @Test
    fun `the suggested time follows the last visit and is never in the past`() {
        val before = Instant.parse("2026-12-20T08:00:00Z")
        assertEquals("9:00 in Cairo", at("07:00"), Diary.suggestedStart(emptyList(), day, before, zone))
        assertEquals(at("08:20"), Diary.suggestedStart(diary(ap("a", "08:00")), day, before, zone))
        assertEquals("rounded up to five minutes", at("10:05"), Diary.suggestedStart(diary(ap("a", "08:00")), day, Instant.parse("2026-12-28T10:01:30Z"), zone))
        assertEquals("late at night it stays on that day", day,
            Diary.suggestedStart(emptyList(), day, Instant.parse("2026-12-28T21:59:00Z"), zone).let { com.myclinic.domain.record.Dates.localDate(it.toString(), zone) })
    }

    @Test
    fun `appointments are never part of a consult`() {
        assertFalse(RecordTable.APPOINTMENTS in ConsultRules.tablesFor(RecordSection.entries.toSet()))
    }
}
