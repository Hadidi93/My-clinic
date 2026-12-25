package com.myclinic.app.ui.home

import com.myclinic.app.ui.components.SecureScreen
import com.myclinic.shared.resources.*
import org.koin.compose.viewmodel.koinViewModel
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.EventNote
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myclinic.app.ui.components.SecondaryButton
import com.myclinic.app.ui.patients.SyncBanner
import com.myclinic.app.ui.patients.formatDate
import com.myclinic.app.ui.patients.formatDateTime
import com.myclinic.app.ui.components.RequestNotificationPermission
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.lifecycle.compose.LifecycleResumeEffect
import org.jetbrains.compose.resources.pluralStringResource
import com.myclinic.app.ui.profile.VerificationStatusCard
import com.myclinic.app.ui.theme.DashboardNumberStyle
import com.myclinic.domain.model.Doctor
import com.myclinic.domain.record.DateFilter

/** Home dashboard: big cards reachable with one thumb. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    doctor: Doctor,
    onOpenProfile: () -> Unit,
    onOpenAdmin: () -> Unit,
    onOpenPatients: (DateFilter) -> Unit,
    onQuickAdd: () -> Unit,
    onOpenPatient: (String) -> Unit,
    onOpenInvestigation: (patientId: String, requestId: String) -> Unit,
    onOpenConsults: () -> Unit,
    onOpenReferrals: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenActivityLog: () -> Unit,
    onOpenDiary: () -> Unit,
    onOpenPayments: () -> Unit,
    viewModel: HomeViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val pendingApprovals by viewModel.pendingApprovals.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        viewModel.refresh(doctor.isAdmin)
        onPauseOrDispose { }
    }
    RequestNotificationPermission()
    SecureScreen {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(Res.string.app_name)) },
                    actions = {
                        if (doctor.isAdmin) {
                            IconButton(onClick = onOpenAdmin) {
                                BadgedBox(badge = { if (pendingApprovals > 0) Badge { Text(pendingApprovals.toString()) } }) {
                                    Icon(Icons.Filled.AdminPanelSettings, contentDescription = stringResource(Res.string.admin_approvals))
                                }
                            }
                            IconButton(onClick = onOpenActivityLog) {
                                Icon(Icons.Filled.History, contentDescription = stringResource(Res.string.activity_log_title))
                            }
                        }
                        IconButton(onClick = onOpenNotifications) {
                            BadgedBox(badge = { if (state.unreadNotifications > 0) Badge { Text(state.unreadNotifications.toString()) } }) {
                                Icon(Icons.Filled.Notifications, contentDescription = stringResource(Res.string.notifications_title))
                            }
                        }
                        IconButton(onClick = onOpenProfile) {
                            Icon(Icons.Filled.AccountCircle, contentDescription = stringResource(Res.string.open_profile))
                        }
                    },
                )
            },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = onQuickAdd,
                    icon = { Icon(Icons.Filled.PersonAdd, contentDescription = null) },
                    text = { Text(stringResource(Res.string.add_patient)) },
                )
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                SyncBanner(state.pendingChanges, state.failedChanges, state.offline, viewModel::retryFailedChanges, viewModel::discardFailedChanges)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 160.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            text = stringResource(Res.string.home_greeting_doctor, doctor.nameWithoutTitle),
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    if (!doctor.isVerified) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            VerificationStatusCard(doctor.verificationStatus, doctor.verificationNote)
                        }
                    }
                    item {
                        DashboardCard(Icons.Filled.CalendarMonth, stringResource(Res.string.ap_title),
                            value = state.todaysAppointments.toString(), subtitle = stringResource(Res.string.ap_today), onClick = onOpenDiary)
                    }
                    item {
                        DashboardCard(Icons.Filled.People, stringResource(Res.string.home_today_patients),
                            value = state.todaysPatients.toString(), onClick = { onOpenPatients(DateFilter.TODAY) })
                    }
                    item {
                        DashboardCard(Icons.AutoMirrored.Filled.EventNote, stringResource(Res.string.home_upcoming_operations),
                            value = state.upcomingOperations.size.toString(), onClick = null)
                    }
                    item {
                        DashboardCard(Icons.Filled.Forum, stringResource(Res.string.home_consults),
                            value = state.unreadConsults.toString(), subtitle = stringResource(Res.string.home_new_messages),
                            onClick = onOpenConsults)
                    }
                    item {
                        DashboardCard(Icons.Filled.SwapHoriz, stringResource(Res.string.referrals_title),
                            value = state.unreadReferrals.toString(), subtitle = stringResource(Res.string.home_new_messages),
                            onClick = onOpenReferrals)
                    }
                    item {
                        DashboardCard(
                            Icons.Filled.Science, stringResource(Res.string.home_results_to_review),
                            value = state.investigations.awaitingReview.toString(),
                            subtitle = pluralStringResource(Res.plurals.home_awaiting_results,
                                state.investigations.awaitingResult, state.investigations.awaitingResult),
                        )
                    }

                    item(span = { GridItemSpan(maxLineSpan) }) {
                        SecondaryButton(
                            text = "${stringResource(Res.string.view_all_patients)} (${state.totalPatients})",
                            onClick = { onOpenPatients(DateFilter.ALL) },
                        )
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) { SecondaryButton(stringResource(Res.string.fee_title), onOpenPayments) }
                    if (state.resultsToReview.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(stringResource(Res.string.home_results_to_review), style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = 8.dp).semantics { heading() })
                        }
                        items(state.resultsToReview, key = { it.request.id }, span = { GridItemSpan(maxLineSpan) }) { item ->
                            Card(Modifier.fillMaxWidth().clickable { onOpenInvestigation(item.patient.id, item.request.id) }) {
                                Column(Modifier.padding(16.dp).heightIn(min = 40.dp)) {
                                    Text(item.request.tests.joinToString(", "), style = MaterialTheme.typography.titleMedium)
                                    Text(item.patient.fullName, style = MaterialTheme.typography.bodyMedium)
                                    formatDateTime(item.request.resultedAt)?.let {
                                        Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                    if (state.inHospital.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text("${stringResource(Res.string.adm_now)} (${state.inHospital.size})", style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = 8.dp).semantics { heading() })
                        }
                        items(state.inHospital, key = { it.admission.id }, span = { GridItemSpan(maxLineSpan) }) { stay ->
                            Card(Modifier.fillMaxWidth().clickable { onOpenPatient(stay.patient.id) }) {
                                Column(Modifier.padding(16.dp).heightIn(min = 40.dp)) {
                                    Text(stringResource(Res.string.adm_since, formatDate(stay.admission.admittedOn).orEmpty()),
                                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    Text(stay.patient.fullName, style = MaterialTheme.typography.titleMedium)
                                    Text(listOfNotNull(stay.admission.hospital, stay.admission.reason?.takeIf { it.isNotBlank() }).joinToString(" · "),
                                        style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(Res.string.home_upcoming_operations), style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(top = 8.dp).semantics { heading() })
                    }
                    if (!state.loading && state.upcomingOperations.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(stringResource(Res.string.home_no_operations), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    items(state.upcomingOperations, key = { it.case.id }, span = { GridItemSpan(maxLineSpan) }) { op ->
                        Card(Modifier.fillMaxWidth().clickable { onOpenPatient(op.patient.id) }) {
                            Column(Modifier.padding(16.dp).heightIn(min = 40.dp)) {
                                Text(formatDate(op.date.toString()).orEmpty(), style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary)
                                Text(op.case.plannedOperation ?: op.case.diagnosis, style = MaterialTheme.typography.titleMedium)
                                Text(op.patient.fullName, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardCard(
    icon: ImageVector,
    title: String,
    value: String? = null,
    subtitle: String? = null,
    phase: Int? = null,
    onClick: (() -> Unit)? = null,
) {
    Card(
        modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(value ?: "—", style = DashboardNumberStyle)
            Text(title, style = MaterialTheme.typography.titleSmall)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            phase?.let {
                Text(stringResource(Res.string.coming_in_phase, it), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
