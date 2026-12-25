package com.myclinic.app.ui.home

import com.myclinic.domain.appointment.Diary
import com.myclinic.domain.record.Dates
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myclinic.app.data.doctor.DoctorRepository
import com.myclinic.app.data.notifications.NotificationRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.myclinic.app.data.records.PatientRepository
import com.myclinic.domain.consult.NotificationKind
import com.myclinic.domain.record.Admissions
import com.myclinic.domain.record.Dashboard
import com.myclinic.domain.record.InHospital
import com.myclinic.domain.record.InvestigationCounts
import com.myclinic.domain.record.InvestigationDashboard
import com.myclinic.domain.record.ResultToReview
import com.myclinic.domain.record.PatientSummaries
import com.myclinic.domain.record.UpcomingOperation
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeUiState(
    val loading: Boolean = true,
    val todaysPatients: Int = 0,
    val todaysAppointments: Int = 0,
    val totalPatients: Int = 0,
    val upcomingOperations: List<UpcomingOperation> = emptyList(),
    val inHospital: List<InHospital> = emptyList(),
    val investigations: InvestigationCounts = InvestigationCounts(0, 0),
    val resultsToReview: List<ResultToReview> = emptyList(),
    val pendingChanges: Int = 0,
    val failedChanges: Int = 0,
    val offline: Boolean = false,
    val unreadNotifications: Int = 0,
    val unreadConsults: Int = 0,
    val unreadReferrals: Int = 0,
)

class HomeViewModel(
    private val repository: PatientRepository,
    private val notifications: NotificationRepository,
    private val doctors: DoctorRepository,
) : ViewModel() {

    private val _pendingApprovals = MutableStateFlow(0)
    /** Admins: accounts and grade changes waiting for approval (badge on the shield icon). */
    val pendingApprovals: StateFlow<Int> = _pendingApprovals.asStateFlow()

    init {
        // Only admins receive this kind: bring the number on the shield up to date while Home is open.
        viewModelScope.launch {
            notifications.pushReceived.collect { if (it == NotificationKind.ACCOUNT_REVIEW) refreshApprovals() }
        }
    }

    /** Called when Home is shown. The approvals count is only asked for by admins (the server refuses others). */
    fun refresh(isAdmin: Boolean) {
        refreshNotifications()
        if (isAdmin) refreshApprovals()
    }

    private fun refreshApprovals() {
        viewModelScope.launch {
            doctors.doctorsAwaitingVerification().onSuccess { _pendingApprovals.value = it.size }
        }
    }

    val state: StateFlow<HomeUiState> = combine(
        repository.records,
        repository.pendingChanges,
        repository.failedChanges,
        repository.syncStatus,
        notifications.notifications,
    ) { records, pending, failed, sync, alerts ->
        val unread = alerts.filterNot { it.isRead }
        val today = Dates.today()
        val live = records.filterNot { it.patient.isDeleted }
        HomeUiState(
            loading = false,
            todaysPatients = Dashboard.todaysPatients(live.map { PatientSummaries.from(it, today) }, today).size,
            todaysAppointments = Diary.onDay(Diary.all(live, doctors.myProfile.value?.id), today).count { it.appointment.takesTime },
            totalPatients = live.size,
            upcomingOperations = Dashboard.upcomingOperations(live, today),
            inHospital = Admissions.inHospitalNow(live),
            investigations = InvestigationDashboard.counts(live),
            resultsToReview = InvestigationDashboard.toReview(live),
            pendingChanges = pending,
            failedChanges = failed,
            offline = sync.offline,
            unreadNotifications = unread.size,
            unreadConsults = unread.count { NotificationKind.isConsult(it.kind) },
            unreadReferrals = unread.count { NotificationKind.isReferral(it.kind) },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    /** Called when Home is shown: new notifications may have arrived. */
    fun refreshNotifications() {
        viewModelScope.launch { notifications.refresh() }
    }

    fun retryFailedChanges() {
        viewModelScope.launch { repository.retryFailedChanges() }
    }

    fun discardFailedChanges() {
        viewModelScope.launch { repository.discardFailedChanges() }
    }
}
