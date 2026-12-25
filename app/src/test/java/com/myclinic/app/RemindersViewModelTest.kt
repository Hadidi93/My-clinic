package com.myclinic.app

import androidx.lifecycle.SavedStateHandle
import com.myclinic.app.ui.appointments.RemindersViewModel
import com.myclinic.domain.appointment.Appointment
import com.myclinic.domain.appointment.DiaryItem
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientRecord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** WhatsApp reminders. Demo patients only. */
class RemindersViewModelTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val mona = Patient("p1", "demo-id", "Demo Mona", phone = "01000000001", primaryDiagnosis = "SECRET-DIAGNOSIS")
    private fun visit(id: String, hour: Int, status: String = "booked", doctor: String = "demo-id") =
        Appointment(id, "p1", doctor, "2030-01-10T$hour:00:00Z", 20, visitType = "procedure", status = status)

    private val patients = FakePatientRepository().apply {
        records.value = listOf(PatientRecord(mona, appointments = listOf(
            visit("a1", 10), visit("a2", 11, "cancelled"), visit("a3", 12, "arrived"), visit("a4", 13), visit("a5", 10, doctor = "other"),
            visit("old", 10).copy(startsAt = "2020-01-10T10:00:00Z"),
        )))
    }
    private val doctors = FakeDoctorRepository(demoDoctor()).apply { runBlocking { refreshMyProfile() } }
    private val secretary = FakeSecretaryRepository()

    private fun vm(day: String = "2030-01-10", appointmentId: String? = null, doctorId: String? = null) = RemindersViewModel(
        SavedStateHandle(mapOf("doctorId" to doctorId, "day" to day, "appointmentId" to appointmentId)), patients, doctors, secretary,
    )

    @Test
    fun `lists only my booked visits that are still to come`() {
        val vm = vm()
        assertEquals(listOf("a1", "a4"), vm.state.value.items.map { it.appointment.id })
        assertEquals(listOf("a4"), vm(appointmentId = "a4").state.value.items.map { it.appointment.id })
        assertTrue(vm("2020-01-10").state.value.items.isEmpty())
        val text = vm.state.value.text(vm.state.value.items.first())!!
        assertTrue("Arabic first", "نذكّركم" in text)
        vm.onLanguage("en")
        val english = vm.state.value.text(vm.state.value.items.first())!!
        for (secret in listOf("SECRET", "rocedure", "Surgery", "Mona")) assertFalse(secret, secret in english)
    }

    @Test
    fun `remembers that the message was opened`() {
        val vm = vm()
        vm.onOpened(vm.state.value.items.first())
        assertEquals("a1", patients.changes.single().second)
        assertEquals(setOf("reminded_at"), patients.changes.single().third.keys)
    }

    @Test
    fun `own wording needs the date and time`() {
        val vm = vm()
        vm.onLanguage("en")
        vm.startEdit()
        vm.onDraft("See you soon")
        vm.saveDraft()
        assertEquals("", doctors.stored!!.reminder.en)
        vm.onDraft("See you {date} {time}")
        vm.saveDraft()
        assertNull(vm.state.value.draft)
        assertTrue(vm.state.value.text(vm.state.value.items.first())!!.startsWith("See you Thursday 10 January"))
        vm.startEdit()
        vm.saveDraft(standard = true)
        assertEquals("", doctors.stored!!.reminder.en)
    }

    @Test
    fun `a secretary reminds for the doctor but cannot change the wording`() {
        secretary.visits += DiaryItem(visit("s1", 10, doctor = "d1"), mona)
        val vm = vm(doctorId = "d1")
        vm.refresh()
        val item = vm.state.value.items.single()
        assertFalse(vm.state.value.canEdit)
        assertTrue("د. Demo" in vm.state.value.text(item)!!)
        vm.onOpened(item)
        assertEquals(listOf("s1"), secretary.reminded)
        assertNotNull(vm.state.value.items.single().appointment.remindedAt)
        secretary.offline = true
        vm.refresh()
        assertTrue(vm.state.value.items.isEmpty())
        assertNotNull(vm.state.value.error)
    }
}
