package com.myclinic.app.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myclinic.app.data.DataError
import com.myclinic.app.data.auth.AuthFailure
import com.myclinic.app.data.auth.AuthRepository
import com.myclinic.app.data.doctor.DeletionStatus
import com.myclinic.app.data.doctor.DoctorRepository
import com.myclinic.app.data.records.PatientRepository
import com.myclinic.app.data.toDataError
import com.myclinic.domain.error.AuthError
import com.myclinic.domain.validation.PasswordError
import com.myclinic.domain.validation.PasswordPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private fun Result<*>.authError(): AuthError? = exceptionOrNull()?.let { (it as? AuthFailure)?.error ?: AuthError.UNKNOWN }

data class ChangePasswordUiState(
    val current: String = "",
    val password: String = "",
    val confirmPassword: String = "",
    val showErrors: Boolean = false,
    val saving: Boolean = false,
    /** The current password was wrong. */
    val wrongCurrent: Boolean = false,
    val error: AuthError? = null,
    val done: Boolean = false,
) {
    val passwordErrors: List<PasswordError> get() = PasswordPolicy.validate(password, confirmPassword)
    val sameAsCurrent: Boolean get() = password.isNotEmpty() && password == current
    val valid: Boolean get() = current.isNotEmpty() && passwordErrors.isEmpty() && !sameAsCurrent
}

/** Change password while signed in: the current password is checked first, no email needed. */
class ChangePasswordViewModel(
    private val auth: AuthRepository,
    private val doctors: DoctorRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(ChangePasswordUiState())
    val state: StateFlow<ChangePasswordUiState> = _state.asStateFlow()

    fun onCurrent(v: String) = _state.update { it.copy(current = v, wrongCurrent = false, error = null) }
    fun onPassword(v: String) = _state.update { it.copy(password = v, error = null) }
    fun onConfirm(v: String) = _state.update { it.copy(confirmPassword = v, error = null) }

    fun submit() {
        val s = _state.value
        val email = doctors.myProfile.value?.email.orEmpty()
        if (s.saving) return
        if (!s.valid || email.isEmpty()) {
            _state.update { it.copy(showErrors = true) }
            return
        }
        _state.update { it.copy(saving = true, error = null, wrongCurrent = false) }
        viewModelScope.launch {
            // Signing in again proves it is really the owner holding the phone.
            when (val e = auth.signIn(email, s.current).authError()) {
                null -> Unit
                AuthError.INVALID_CREDENTIALS -> {
                    _state.update { it.copy(saving = false, wrongCurrent = true) }
                    return@launch
                }
                else -> {
                    _state.update { it.copy(saving = false, error = e) }
                    return@launch
                }
            }
            val e = auth.updatePassword(s.password).authError()
            _state.update { if (e == null) ChangePasswordUiState(done = true) else it.copy(saving = false, error = e) }
        }
    }
}

data class DeleteAccountUiState(
    val loading: Boolean = true,
    val status: DeletionStatus? = null,
    /** Changes on this phone that haven't been uploaded: they would be lost. */
    val unsynced: Int = 0,
    val password: String = "",
    val understood: Boolean = false,
    val deleting: Boolean = false,
    val wrongPassword: Boolean = false,
    val authError: AuthError? = null,
    val error: DataError? = null,
) {
    val allowed: Boolean get() = status != null && status.activePatients == 0 && !status.onlyAdmin && unsynced == 0
    val canDelete: Boolean get() = allowed && understood && password.isNotEmpty() && !deleting
}

/** "Delete my profile". The server repeats every check (see delete_my_account). */
class DeleteAccountViewModel(
    private val auth: AuthRepository,
    private val doctors: DoctorRepository,
    private val patients: PatientRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(DeleteAccountUiState())
    val state: StateFlow<DeleteAccountUiState> = _state.asStateFlow()

    /** Called whenever the screen is shown, e.g. after discharging a patient. */
    fun refresh() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            val unsynced = patients.unsyncedChangeCount()
            if (unsynced > 0) patients.startSync()
            doctors.deletionStatus()
                .onSuccess { s -> _state.update { it.copy(loading = false, status = s, unsynced = unsynced) } }
                .onFailure { e -> _state.update { it.copy(loading = false, status = null, error = e.toDataError()) } }
        }
    }

    fun onPassword(v: String) = _state.update { it.copy(password = v, wrongPassword = false, authError = null, error = null) }
    fun onUnderstood(v: Boolean) = _state.update { it.copy(understood = v) }

    fun delete() {
        val s = _state.value
        val email = doctors.myProfile.value?.email.orEmpty()
        if (!s.canDelete || email.isEmpty()) return
        _state.update { it.copy(deleting = true, wrongPassword = false, authError = null, error = null) }
        viewModelScope.launch {
            val e = auth.signIn(email, s.password).authError()
            if (e != null) {
                _state.update {
                    it.copy(deleting = false, wrongPassword = e == AuthError.INVALID_CREDENTIALS,
                        authError = e.takeIf { it != AuthError.INVALID_CREDENTIALS })
                }
                return@launch
            }
            doctors.deleteMyAccount()
                // Signed out: the offline copy is wiped and the sign-in screen confirms the deletion.
                .onSuccess { auth.onAccountDeleted() }
                .onFailure { f -> _state.update { it.copy(deleting = false, error = f.toDataError()) } }
        }
    }
}
