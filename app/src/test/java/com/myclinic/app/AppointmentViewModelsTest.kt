package com.myclinic.app

import androidx.lifecycle.SavedStateHandle
import com.myclinic.app.ui.appointments.BookAppointmentViewModel
import com.myclinic.app.ui.appointments.DiaryViewModel
import com.myclinic.domain.appointment.Appointment
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.RecordTable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Booking and changing appointments. Demo patients only. */
class AppointmentViewModelsTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val start = "2030-01-10T10:00:00Z"
    private val mine = Appointment("a1", "p1", "demo-id", start, 20)
    private val colleagues = Appointment("a2", "p1", "other", "2030-01-10T11:00:00Z", 20)
    private val patients = FakePatientRepository().apply {
        records.value = listOf(
            PatientRecord(Patient("p1", "demo-id", "Demo Ahmed", phone = "0100"), appointments = listOf(mine, colleagues)),
            PatientRecord(Patient("p2", "demo-id", "Demo Mona", fileNumber = "77")),
        )
    }
    private val doctors = FakeDoctorRepository(demoDoctor().copy(appointmentMinutes = 30)).apply { runBlocking { refreshMyProfile() } }

    private fun booking(patientId: String? = null, appointmentId: String? = null) = BookAppointmentViewModel(
        SavedStateHandle(mapOf("patientId" to patientId, "appointmentId" to appointmentId, "day" to "2030-01-10")), patients, doctors,
    )

    private fun saved(i: Int = 0) = patients.changes[i].third

    @Test
    fun `a new booking uses my usual length and needs a patient`() {
        val vm = booking()
        assertEquals(30, vm.state.value.minutes)
        vm.save()
        assertTrue(vm.state.value.showErrors)
        assertTrue(patients.changes.isEmpty())
        vm.onQuery("mona")
        vm.onPatient(vm.state.value.matches.single())
        vm.onStart("2030-01-10T14:00:00Z")
        vm.save(); vm.save()
        assertTrue(vm.state.value.saved)
        assertEquals("saved once", 1, patients.changes.size)
        assertEquals(RecordTable.APPOINTMENTS, patients.changes.single().first)
        assertEquals("demo-id", saved().getValue("doctor_id").jsonPrimitive.content)
        assertEquals("booked", saved().getValue("status").jsonPrimitive.content)
    }

    @Test
    fun `patients are found by phone and file number too`() {
        val vm = booking()
        vm.onQuery("٠١٠٠")
        assertEquals("p1", vm.state.value.matches.single().id)
        vm.onQuery("77")
        assertEquals("p2", vm.state.value.matches.single().id)
    }

    @Test
    fun `an overlap asks first, a colleague's visit does not count`() {
        val vm = booking("p2")
        vm.onStart("2030-01-10T10:10:00Z")
        vm.save()
        assertTrue(vm.state.value.askClash)
        assertTrue(patients.changes.isEmpty())
        vm.save(confirmed = true)
        assertTrue(vm.state.value.saved)
        val other = booking("p2")
        other.onStart("2030-01-10T11:00:00Z")
        assertTrue(other.state.value.clashes.isEmpty())
    }

    @Test
    fun `moving keeps the patient, doctor and status, and a cancelled visit is booked again`() {
        val vm = booking("p1", "a1")
        assertTrue(vm.state.value.editing)
        assertEquals(20, vm.state.value.minutes)
        vm.onStart("2030-01-10T10:05:00Z")
        assertTrue("it doesn't clash with itself", vm.state.value.clashes.isEmpty())
        vm.save()
        assertEquals("a1", patients.changes.single().second)
        assertEquals(setOf("starts_at", "duration_minutes", "visit_type"), saved().keys)

        patients.records.value = listOf(PatientRecord(Patient("p1", "demo-id", "Demo"), appointments = listOf(mine.copy(status = "cancelled"))))
        booking("p1", "a1").apply { onStart("2030-01-12T10:00:00Z"); save() }
        assertEquals("booked", saved(1).getValue("status").jsonPrimitive.content)
    }

    @Test
    fun `a colleague's appointment can't be changed`() {
        assertTrue(booking("p1", "a2").state.value.notFound)
    }

    @Test
    fun `the diary shows my day and changes the status`() {
        val vm = DiaryViewModel(patients, doctors, FakeNotificationRepository())
        val scope = CoroutineScope(Dispatchers.Main)
        scope.launch { vm.state.collect {} }
        vm.onDay(kotlinx.datetime.LocalDate(2030, 1, 10))
        val item = vm.state.value.items.single()
        vm.setStatus(item, "booked")
        assertTrue("no change, nothing saved", patients.changes.isEmpty())
        vm.setStatus(item, "arrived")
        assertEquals("arrived", saved().getValue("status").jsonPrimitive.content)
        vm.setUsualLength(15)
        assertEquals(15, vm.state.value.usualMinutes)
        vm.move(1)
        assertTrue(vm.state.value.items.isEmpty())
        assertFalse(vm.state.value.loading)
    }
}
