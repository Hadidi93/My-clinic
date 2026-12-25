package com.myclinic.app

import androidx.lifecycle.SavedStateHandle
import com.myclinic.app.data.DataError
import com.myclinic.app.data.secretary.NewSecretaryPatient
import com.myclinic.app.data.secretary.SecretaryRepository
import com.myclinic.app.data.secretary.VisitTime
import com.myclinic.app.ui.secretary.SecretaryBookViewModel
import com.myclinic.app.ui.secretary.SecretaryDiaryViewModel
import com.myclinic.domain.appointment.Appointment
import com.myclinic.domain.appointment.DiaryItem
import com.myclinic.domain.consult.DoctorCard
import com.myclinic.domain.record.Patient
import com.myclinic.domain.secretary.SecretaryLink
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

internal class FakeSecretaryRepository : SecretaryRepository {
    var offline = false
    val visits = mutableListOf<DiaryItem>()
    val patients = mutableListOf<Patient>()
    val booked = mutableListOf<Pair<String, VisitTime>>()
    val added = mutableListOf<NewSecretaryPatient>()
    val changes = mutableListOf<Pair<VisitTime?, String?>>()
    /** The server did it, but the answer got lost. */
    var loseAnswer = false

    private fun <T> reply(value: () -> T): Result<T> {
        if (offline) return Result.failure(IOException("offline"))
        val v = value()
        return if (loseAnswer) Result.failure(IOException("lost")) else Result.success(v)
    }

    override suspend fun links() = reply { listOf(SecretaryLink("l1", "accepted", DoctorCard("d1", "Dr Demo"), appointmentMinutes = 30)) }
    override suspend fun respond(linkId: String, accept: Boolean) = reply { }
    override suspend fun end(linkId: String) = reply { }
    override suspend fun findDoctors(query: String) = reply { emptyList<DoctorCard>() }
    override suspend fun requestDoctor(doctorId: String) = reply { }
    override suspend fun diary(doctorId: String, from: Instant, to: Instant): Result<List<DiaryItem>> =
        if (offline) Result.failure(IOException("offline")) else Result.success(visits.filter { it.appointment.start!! in from..to })
    override suspend fun findPatients(doctorId: String, query: String): Result<List<Patient>> =
        if (offline) Result.failure(IOException("offline")) else Result.success(patients.filter { query in it.fullName || query == it.phone })
    override suspend fun addPatient(doctorId: String, patient: NewSecretaryPatient) = reply {
        added += patient
        Patient(patient.id, doctorId, patient.fullName, phone = patient.phone).also { p -> if (patients.none { it.id == p.id }) patients += p }
    }
    override suspend fun correctPatient(doctorId: String, patientId: String, fullName: String, phone: String) = reply {
        val i = patients.indexOfFirst { it.id == patientId }
        patients[i].copy(fullName = fullName, phone = phone).also { patients[i] = it }
    }
    override suspend fun book(doctorId: String, appointmentId: String, patientId: String, time: VisitTime) = reply { booked += appointmentId to time; Unit }
    val reminded = mutableListOf<String>()
    override suspend fun markReminded(doctorId: String, appointmentId: String) = reply { reminded += appointmentId; Unit }
    override suspend fun change(doctorId: String, appointmentId: String, time: VisitTime?, status: String?) = reply { changes += time to status; Unit }
}

/** What a secretary can do in the app. Demo patients only. */
class SecretaryViewModelsTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val start = "2030-01-10T10:00:00Z"
    private val ahmed = Patient("p1", "d1", "Demo Ahmed", phone = "01000000001")
    private val repo = FakeSecretaryRepository().apply {
        patients += ahmed
        visits += DiaryItem(Appointment("a1", "p1", "d1", start, 20), ahmed)
    }

    private fun booking(appointmentId: String? = null) =
        SecretaryBookViewModel(SavedStateHandle(mapOf("doctorId" to "d1", "day" to "2030-01-10", "appointmentId" to appointmentId)), repo)

    private val SecretaryBookViewModel.b get() = state.value.booking

    @Test
    fun `uses the doctor's usual length and asks before overlapping`() {
        val vm = booking()
        assertEquals(30, vm.b.minutes)
        vm.save()
        assertTrue(vm.b.showErrors)
        vm.onPatient(ahmed)
        vm.onStart("2030-01-10T10:10:00Z")
        vm.save()
        assertTrue(vm.b.askClash)
        assertTrue(repo.booked.isEmpty())
        vm.save(confirmed = true); vm.save(confirmed = true)
        assertTrue(vm.b.saved)
        assertEquals(1, repo.booked.size)
    }

    @Test
    fun `notices a visit booked by someone else a moment ago`() {
        val vm = booking()
        vm.onPatient(ahmed)
        vm.onStart("2030-01-10T14:00:00Z")
        assertTrue(vm.b.clashes.isEmpty())
        repo.visits += DiaryItem(Appointment("a9", "p1", "d1", "2030-01-10T14:00:00Z", 20), ahmed)
        vm.save()
        assertTrue(vm.b.askClash)
        assertTrue(repo.booked.isEmpty())
    }

    @Test
    fun `trying again after a lost answer uses the same booking`() {
        val vm = booking()
        vm.onPatient(ahmed)
        vm.onStart("2030-01-10T14:00:00Z")
        repo.loseAnswer = true
        vm.save()
        assertEquals(DataError.NETWORK, vm.b.error)
        repo.loseAnswer = false
        vm.save()
        assertTrue(vm.b.saved)
        assertEquals(1, repo.booked.map { it.first }.distinct().size)
    }

    @Test
    fun `offline nothing is pretended to be saved`() {
        val vm = booking()
        vm.onPatient(ahmed)
        vm.onStart("2030-01-10T14:00:00Z")
        repo.offline = true
        vm.save()
        assertFalse(vm.b.saved)
        assertEquals(DataError.NETWORK, vm.b.error)
    }

    @Test
    fun `a similar patient is shown before a new one is added`() {
        val vm = booking()
        vm.openNewPatient()
        vm.addPatient()
        assertTrue(vm.state.value.newPatient!!.showErrors)
        vm.onNewPatient { it.copy(name = "Demo Other", phone = "٠١٠٠٠٠٠٠٠٠١", age = "200") }
        vm.addPatient()
        assertTrue("age refused", repo.added.isEmpty() && vm.state.value.newPatient!!.similar.isEmpty())
        vm.onNewPatient { it.copy(age = "٤٠") }
        vm.addPatient()
        assertEquals(listOf(ahmed), vm.state.value.newPatient!!.similar)
        assertTrue(repo.added.isEmpty())
        vm.addPatient(confirmed = true)
        assertNull(vm.state.value.newPatient)
        assertEquals("Demo Other", vm.b.patient?.fullName)
        assertEquals("01000000001", repo.added.single().phone)
        assertEquals(40, repo.added.single().ageYears)
    }

    @Test
    fun `adding again after a lost answer keeps the same patient`() {
        val vm = booking()
        vm.openNewPatient()
        vm.onNewPatient { it.copy(name = "Demo New") }
        repo.loseAnswer = true
        vm.addPatient()
        assertNotNull(vm.state.value.newPatient!!.error)
        repo.loseAnswer = false
        vm.addPatient()
        assertEquals(1, repo.added.map { it.id }.distinct().size)
        assertEquals("Demo New", vm.b.patient?.fullName)
    }

    @Test
    fun `a missed visit given a new time is booked again`() {
        repo.visits[0] = DiaryItem(Appointment("a1", "p1", "d1", start, 20, status = "no_show"), ahmed)
        val vm = booking("a1")
        vm.onStart("2030-01-20T10:00:00Z")
        vm.save()
        assertTrue(vm.b.saved)
        assertEquals("booked", repo.changes.single().second)
    }

    @Test
    fun `corrects only the doctor's own patients and clears the diary when access ends`() {
        val vm = SecretaryDiaryViewModel(SavedStateHandle(mapOf("doctorId" to "d1")), repo)
        vm.onDay(kotlinx.datetime.LocalDate(2030, 1, 10))
        assertEquals(1, vm.state.value.items.size)
        assertTrue(vm.canCorrect(ahmed))
        assertFalse(vm.canCorrect(ahmed.copy(ownerId = "")))
        vm.startCorrection(ahmed)
        vm.onPhone("12")
        vm.saveCorrection()
        assertTrue(vm.state.value.correction!!.showErrors)
        vm.onPhone("01000000002")
        vm.saveCorrection()
        assertNull(vm.state.value.correction)
        assertEquals("01000000002", repo.patients.single().phone)
        repo.offline = true
        vm.refresh()
        assertTrue(vm.state.value.items.isEmpty())
        assertNotNull(vm.state.value.error)
    }
}
