package com.myclinic.app

import com.myclinic.app.data.auth.LinkMessage
import com.myclinic.app.data.doctor.DeletionStatus
import com.myclinic.app.ui.profile.ChangePasswordViewModel
import com.myclinic.app.ui.profile.DeleteAccountViewModel
import com.myclinic.domain.error.AuthError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Change password and delete profile. Demo accounts only. */
class AccountViewModelsTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val auth = FakeAuthRepository()
    private val doctors = FakeDoctorRepository(demoDoctor()).apply { runBlocking { refreshMyProfile() } }
    private val patients = FakePatientRepository()

    private fun passwordForm(current: String, new: String, confirm: String = new) =
        ChangePasswordViewModel(auth, doctors).apply { onCurrent(current); onPassword(new); onConfirm(confirm); submit() }

    @Test
    fun `the password changes only after the current one is confirmed`() {
        val vm = passwordForm("OldDemo12345", "NewDemo12345")
        assertTrue(vm.state.value.done)
        assertEquals(listOf("dr.demo@example.test" to "OldDemo12345"), auth.signInCalls)
        assertEquals(listOf("NewDemo12345"), auth.newPasswords)
        assertEquals("nothing typed is kept", "", vm.state.value.current + vm.state.value.password)
    }

    @Test
    fun `a wrong current password changes nothing`() {
        auth.signInError = AuthError.INVALID_CREDENTIALS
        val vm = passwordForm("Wrong1234567", "NewDemo12345")
        assertTrue(vm.state.value.wrongCurrent)
        assertTrue(auth.newPasswords.isEmpty())
    }

    @Test
    fun `weak, different or unchanged new passwords are refused before asking the server`() {
        passwordForm("OldDemo12345", "short1")
        passwordForm("OldDemo12345", "NewDemo12345", "NewDemo54321")
        passwordForm("OldDemo12345", "OldDemo12345")
        assertTrue(auth.signInCalls.isEmpty())
    }

    private fun deleteForm(password: String = "OldDemo12345") =
        DeleteAccountViewModel(auth, doctors, patients).apply { refresh(); onPassword(password); onUnderstood(true) }

    @Test
    fun `deleting needs no active patients, another admin and everything uploaded`() {
        for (blocked in listOf(DeletionStatus(activePatients = 1), DeletionStatus(onlyAdmin = true))) {
            doctors.deletion = blocked
            deleteForm().delete()
        }
        doctors.deletion = DeletionStatus()
        patients.unsynced = 2
        deleteForm().delete()
        assertEquals(0, doctors.deleted)
        assertTrue(auth.signInCalls.isEmpty())
    }

    @Test
    fun `deleting needs the password and the tick`() {
        val vm = deleteForm()
        vm.onUnderstood(false)
        assertFalse(vm.state.value.canDelete)
        auth.signInError = AuthError.INVALID_CREDENTIALS
        vm.onUnderstood(true)
        vm.delete()
        assertTrue(vm.state.value.wrongPassword)
        assertEquals(0, doctors.deleted)
    }

    @Test
    fun `after deleting, the user is signed out and told so`() {
        doctors.deletion = DeletionStatus(lockedPatients = 3)
        deleteForm().delete()
        assertEquals(1, doctors.deleted)
        assertEquals(LinkMessage.ACCOUNT_DELETED, auth.linkMessage.value)
    }
}
