package com.myclinic.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.myclinic.app.data.auth.LinkMessage
import com.myclinic.app.ui.admin.AdminApprovalsScreen
import com.myclinic.app.ui.appointments.BookAppointmentScreen
import com.myclinic.app.ui.appointments.DiaryScreen
import com.myclinic.app.ui.appointments.RemindersScreen
import com.myclinic.app.ui.auth.CheckEmailScreen
import com.myclinic.app.ui.auth.ForgotPasswordScreen
import com.myclinic.app.ui.auth.LoginScreen
import com.myclinic.app.ui.auth.SignUpScreen
import com.myclinic.app.ui.home.HomeScreen
import com.myclinic.app.ui.consults.ConsultDetailScreen
import com.myclinic.app.ui.consults.ConsultsScreen
import com.myclinic.app.ui.consults.NewConsultScreen
import com.myclinic.app.ui.consults.NewReferralScreen
import com.myclinic.app.ui.consults.NotificationsScreen
import com.myclinic.app.ui.consults.ReferralsScreen
import com.myclinic.app.ui.files.FileViewerScreen
import com.myclinic.app.ui.audit.AccessLogScreen
import com.myclinic.domain.consult.NotificationKind
import com.myclinic.app.ui.patients.EntryFormScreen
import com.myclinic.app.ui.patients.InvestigationScreen
import com.myclinic.app.ui.secretary.AskDoctorScreen
import com.myclinic.app.ui.secretary.SecretariesScreen
import com.myclinic.app.ui.secretary.SecretaryBookScreen
import com.myclinic.app.ui.secretary.SecretaryDiaryScreen
import com.myclinic.app.ui.secretary.SecretaryHomeScreen
import com.myclinic.app.ui.staff.StaffHomeScreen
import com.myclinic.app.ui.staff.StaffRequestScreen
import com.myclinic.domain.record.Attachment
import com.myclinic.app.ui.patients.PatientDetailScreen
import com.myclinic.app.ui.patients.PatientListScreen
import com.myclinic.app.ui.prescriptions.PrescriptionEditorScreen
import com.myclinic.app.ui.about.AboutScreen
import com.myclinic.app.ui.fees.FeeActions
import com.myclinic.app.ui.fees.FeeSettingsScreen
import com.myclinic.app.ui.fees.FeesScreen
import com.myclinic.app.ui.fees.PatientFeesScreen
import com.myclinic.app.ui.fees.PaymentScreen
import com.myclinic.app.ui.fees.ReceiptScreen
import com.myclinic.app.ui.reports.ReportEditorScreen
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import com.myclinic.app.ui.prescriptions.PrescriptionScreen
import com.myclinic.app.ui.prescriptions.PrescriptionSetupScreen
import com.myclinic.domain.record.DateFilter
import com.myclinic.domain.record.RecordTable
import com.myclinic.app.ui.profile.ChangePasswordScreen
import com.myclinic.app.ui.profile.DeleteAccountScreen
import com.myclinic.app.ui.profile.ProfileScreen
import com.myclinic.domain.model.Doctor
import kotlinx.serialization.Serializable

/** Screens for signed-out users. [linkMessage] explains an email link that couldn't sign in. */
@Composable
fun AuthNavHost(linkMessage: LinkMessage?, onDismissLinkMessage: () -> Unit) {
    val nav = rememberNavController()
    // A link message belongs on the sign-in screen, wherever the user was.
    LaunchedEffect(linkMessage) {
        if (linkMessage != null) nav.popBackStack(LoginRoute, inclusive = false)
    }
    NavHost(navController = nav, startDestination = LoginRoute) {
        composable<LoginRoute> {
            LoginScreen(
                onCreateAccount = { nav.navigate(SignUpRoute) },
                onForgotPassword = { nav.navigate(ForgotPasswordRoute) },
                linkMessage = linkMessage,
                onDismissLinkMessage = onDismissLinkMessage,
            )
        }
        composable<SignUpRoute> {
            SignUpScreen(
                onBack = { nav.popBackStack() },
                onRegistered = { email ->
                    nav.navigate(CheckEmailRoute(email)) { popUpTo(LoginRoute) }
                },
            )
        }
        composable<CheckEmailRoute> { entry ->
            CheckEmailScreen(
                email = entry.toRoute<CheckEmailRoute>().email,
                onBackToSignIn = { nav.popBackStack(LoginRoute, inclusive = false) },
            )
        }
        composable<ForgotPasswordRoute> {
            ForgotPasswordScreen(onBack = { nav.popBackStack() })
        }
    }
}

/**
 * Screens for signed-in doctors with a complete profile. [openRequest] is the
 * kind of a notification the user tapped to open the app.
 */
@Composable
fun MainNavHost(doctor: Doctor, onSignOut: () -> Unit, openRequest: String?, onOpenHandled: () -> Unit) {
    val nav = rememberNavController()
    LaunchedEffect(openRequest) {
        when {
            openRequest == null -> return@LaunchedEffect
            NotificationKind.isConsult(openRequest) -> nav.navigate(ConsultsRoute) { launchSingleTop = true }
            NotificationKind.isReferral(openRequest) -> nav.navigate(ReferralsRoute) { launchSingleTop = true }
            openRequest == NotificationKind.ACCOUNT_REVIEW && doctor.isAdmin ->
                nav.navigate(AdminApprovalsRoute) { launchSingleTop = true }
            openRequest == NotificationKind.APPOINTMENTS_CHANGED -> nav.navigate(DiaryRoute) { launchSingleTop = true }
            openRequest == NotificationKind.SECRETARY_REQUEST -> nav.navigate(SecretariesRoute) { launchSingleTop = true }
            else -> nav.navigate(NotificationsRoute) { launchSingleTop = true }
        }
        onOpenHandled()
    }
    NavHost(navController = nav, startDestination = HomeRoute) {
        composable<HomeRoute> {
            HomeScreen(
                doctor = doctor,
                onOpenProfile = { nav.navigate(ProfileRoute) },
                onOpenAdmin = { nav.navigate(AdminApprovalsRoute) },
                onOpenPatients = { filter -> nav.navigate(PatientListRoute(dateFilter = filter.name)) },
                onQuickAdd = { nav.navigate(PatientListRoute(quickAdd = true)) },
                onOpenPatient = { id -> nav.navigate(PatientDetailRoute(id)) },
                onOpenInvestigation = { patientId, requestId -> nav.navigate(InvestigationRoute(patientId, requestId)) },
                onOpenConsults = { nav.navigate(ConsultsRoute) },
                onOpenReferrals = { nav.navigate(ReferralsRoute) },
                onOpenNotifications = { nav.navigate(NotificationsRoute) },
                onOpenActivityLog = { nav.navigate(AccessLogRoute(null)) },
                onOpenDiary = { nav.navigate(DiaryRoute) },
                onOpenPayments = { nav.navigate(FeesRoute(doctor.id)) },
            )
        }
        composable<ConsultsRoute> {
            ConsultsScreen(onBack = { nav.popBackStack() }, onOpen = { nav.navigate(ConsultRoute(it)) })
        }
        composable<ConsultRoute> {
            ConsultDetailScreen(
                onBack = { nav.popBackStack() },
                onOpenConsultFile = { path, mime -> nav.navigate(FileViewerRoute(path, mime, consultFile = true)) },
                onOpenRecordFile = { nav.navigate(it.viewerRoute()) },
            )
        }
        composable<NewConsultRoute> {
            NewConsultScreen(
                onClose = { nav.popBackStack() },
                onCreated = { id -> nav.navigate(ConsultRoute(id)) { popUpTo<NewConsultRoute> { inclusive = true } } },
            )
        }
        composable<ReferralsRoute> {
            ReferralsScreen(onBack = { nav.popBackStack() }, onOpenPatient = { nav.navigate(PatientDetailRoute(it)) })
        }
        composable<NewReferralRoute> {
            NewReferralScreen(
                onClose = { nav.popBackStack() },
                onSent = { nav.navigate(ReferralsRoute) { popUpTo<NewReferralRoute> { inclusive = true } } },
            )
        }
        composable<NotificationsRoute> {
            NotificationsScreen(
                onBack = { nav.popBackStack() },
                onOpen = { n ->
                    val consultId = n.refId
                    when {
                        NotificationKind.isConsult(n.kind) && consultId != null -> nav.navigate(ConsultRoute(consultId))
                        NotificationKind.isReferral(n.kind) -> nav.navigate(ReferralsRoute)
                        n.kind == NotificationKind.ACCOUNT_REVIEW && doctor.isAdmin -> nav.navigate(AdminApprovalsRoute)
                        n.kind == NotificationKind.APPOINTMENTS_CHANGED -> nav.navigate(DiaryRoute)
                        n.kind == NotificationKind.SECRETARY_REQUEST -> nav.navigate(SecretariesRoute)
                        else -> Unit
                    }
                },
            )
        }
        composable<PatientListRoute> { entry ->
            val route = entry.toRoute<PatientListRoute>()
            PatientListScreen(
                initialDateFilter = runCatching { DateFilter.valueOf(route.dateFilter) }.getOrDefault(DateFilter.ALL),
                startWithQuickAdd = route.quickAdd,
                onBack = { nav.popBackStack() },
                onOpenPatient = { id -> nav.navigate(PatientDetailRoute(id)) },
                onResearchExport = { nav.navigate(ResearchExportRoute) },
            )
        }
        composable<ResearchExportRoute> {
            com.myclinic.app.ui.research.ResearchExportScreen(onBack = { nav.popBackStack() })
        }
        composable<PatientDetailRoute> {
            PatientDetailScreen(
                onBack = { nav.popBackStack() },
                onEdit = { patientId, table, entryId ->
                    nav.navigate(
                        when {
                            table == RecordTable.APPOINTMENTS -> BookAppointmentRoute(patientId, entryId)
                            table == RecordTable.MEDICAL_REPORTS && entryId == null -> NewReportRoute(patientId)
                            table != RecordTable.PRESCRIPTIONS && table != RecordTable.MEDICAL_REPORTS -> EntryFormRoute(patientId, table.tableName, entryId)
                            entryId == null -> NewPrescriptionRoute(patientId)
                            else -> PrescriptionRoute(patientId, entryId)
                        },
                    )
                },
                onOpenInvestigation = { patientId, requestId -> nav.navigate(InvestigationRoute(patientId, requestId)) },
                onConsult = { nav.navigate(NewConsultRoute(it)) },
                onRefer = { nav.navigate(NewReferralRoute(it)) },
                onOpenReferrals = { nav.navigate(ReferralsRoute) },
                onOpenAccessLog = { nav.navigate(AccessLogRoute(it)) },
                onOpenFile = { nav.navigate(it.viewerRoute()) },
                onPayments = { nav.navigate(PatientFeesRoute(doctor.id, it)) },
            )
        }
        composable<DiaryRoute> {
            DiaryScreen(
                onBack = { nav.popBackStack() },
                onBook = { day -> nav.navigate(BookAppointmentRoute(day = day.toString())) },
                onChange = { nav.navigate(BookAppointmentRoute(it.patientId, it.id)) },
                onOpenPatient = { nav.navigate(PatientDetailRoute(it)) },
                onRemind = { day, id -> nav.navigate(RemindersRoute(day = day?.toString(), appointmentId = id)) },
                onPay = { nav.navigate(PaymentRoute(doctor.id, it.patientId, it.visitType, it.id)) },
            )
        }
        composable<RemindersRoute> { RemindersScreen(onBack = { nav.popBackStack() }) }
        composable<BookAppointmentRoute> {
            BookAppointmentScreen(onClose = { nav.popBackStack() }, onAddPatient = { nav.navigate(PatientListRoute(quickAdd = true)) })
        }
        composable<NewPrescriptionRoute> { entry ->
            val patientId = entry.toRoute<NewPrescriptionRoute>().patientId
            PrescriptionEditorScreen(
                onClose = { nav.popBackStack() },
                onSetup = { nav.navigate(PrescriptionSetupRoute) },
                onIssued = { id ->
                    nav.navigate(PrescriptionRoute(patientId, id)) { popUpTo<NewPrescriptionRoute> { inclusive = true } }
                },
            )
        }
        composable<PrescriptionRoute> {
            PrescriptionScreen(
                onBack = { nav.popBackStack() },
                onReplace = { nav.navigate(NewReportRoute(it.patientId, it.id)) { popUpTo<PrescriptionRoute> { inclusive = true } } },
            )
        }
        composable<NewReportRoute> { entry ->
            val patientId = entry.toRoute<NewReportRoute>().patientId
            ReportEditorScreen(
                onClose = { nav.popBackStack() },
                onSetup = { nav.navigate(PrescriptionSetupRoute) },
                onIssued = { id -> nav.navigate(PrescriptionRoute(patientId, id)) { popUpTo<NewReportRoute> { inclusive = true } } },
            )
        }
        composable<PrescriptionSetupRoute> { PrescriptionSetupScreen(onBack = { nav.popBackStack() }) }
        composable<AccessLogRoute> {
            AccessLogScreen(onBack = { nav.popBackStack() })
        }
        composable<EntryFormRoute> {
            EntryFormScreen(onClose = { nav.popBackStack() }, onOpenFile = { nav.navigate(it.viewerRoute()) })
        }
        composable<InvestigationRoute> { entry ->
            val route = entry.toRoute<InvestigationRoute>()
            InvestigationScreen(
                onBack = { nav.popBackStack() },
                onEdit = { table, entryId, requestId ->
                    nav.navigate(EntryFormRoute(route.patientId, table.tableName, entryId, requestId))
                },
                onOpenFile = { nav.navigate(it.viewerRoute()) },
            )
        }
        composable<FileViewerRoute> {
            FileViewerScreen(onBack = { nav.popBackStack() })
        }
        composable<ProfileRoute> {
            ProfileScreen(
                setupMode = false, onBack = { nav.popBackStack() }, onSignOut = onSignOut,
                onChangePassword = { nav.navigate(ChangePasswordRoute) },
                onAbout = { nav.navigate(AboutRoute) },
                onDeleteProfile = { nav.navigate(DeleteAccountRoute) },
                onPrescriptionSetup = { nav.navigate(PrescriptionSetupRoute) },
                onSecretaries = { nav.navigate(SecretariesRoute) },
            )
        }
        paymentScreens(nav)
        composable<PatientFeesRoute> { entry ->
            PatientFeesScreen(onBack = { nav.popBackStack() }, feeActions(nav, entry.toRoute<PatientFeesRoute>().doctorId))
        }
        composable<FeeSettingsRoute> { FeeSettingsScreen(onBack = { nav.popBackStack() }) }
        composable<SecretariesRoute> { SecretariesScreen(onBack = { nav.popBackStack() }) }
        composable<AboutRoute> { AboutScreen(onBack = { nav.popBackStack() }) }
        composable<ChangePasswordRoute> { ChangePasswordScreen(onBack = { nav.popBackStack() }) }
        composable<DeleteAccountRoute> { DeleteAccountScreen(onBack = { nav.popBackStack() }) }
        composable<AdminApprovalsRoute> {
            // Also enforced on the server: non-admins get nothing back.
            if (doctor.isAdmin) {
                AdminApprovalsScreen(onBack = { nav.popBackStack() })
            } else {
                LaunchedEffect(Unit) { nav.popBackStack() }
            }
        }
    }
}

/** Screens for lab/radiology staff: the department inbox, one request, and the profile. */
@Composable
fun StaffNavHost(staff: Doctor, onSignOut: () -> Unit, openRequest: String?, onOpenHandled: () -> Unit) {
    val nav = rememberNavController()
    // A tapped "new request" notification: the inbox is the first screen anyway.
    LaunchedEffect(openRequest) {
        if (openRequest != null) {
            nav.popBackStack(StaffHomeRoute, inclusive = false)
            onOpenHandled()
        }
    }
    NavHost(navController = nav, startDestination = StaffHomeRoute) {
        composable<StaffHomeRoute> {
            StaffHomeScreen(
                staff = staff,
                onOpenProfile = { nav.navigate(ProfileRoute) },
                onOpenRequest = { nav.navigate(StaffRequestRoute(it)) },
            )
        }
        composable<StaffRequestRoute> {
            StaffRequestScreen(onBack = { nav.popBackStack() })
        }
        composable<ProfileRoute> {
            ProfileScreen(
                setupMode = false, onBack = { nav.popBackStack() }, onSignOut = onSignOut,
                onChangePassword = { nav.navigate(ChangePasswordRoute) },
                onAbout = { nav.navigate(AboutRoute) },
                onDeleteProfile = { nav.navigate(DeleteAccountRoute) },
            )
        }
        composable<AboutRoute> { AboutScreen(onBack = { nav.popBackStack() }) }
        composable<ChangePasswordRoute> { ChangePasswordScreen(onBack = { nav.popBackStack() }) }
        composable<DeleteAccountRoute> { DeleteAccountScreen(onBack = { nav.popBackStack() }) }
    }
}

/** Screens for secretaries: their doctors, and each doctor's appointments. No medical record is reachable from here. */
@Composable
fun SecretaryNavHost(secretary: Doctor, onSignOut: () -> Unit, openRequest: String?, onOpenHandled: () -> Unit) {
    val nav = rememberNavController()
    // A tapped "a doctor answered" notification: the first screen shows it.
    LaunchedEffect(openRequest) {
        if (openRequest != null) {
            nav.popBackStack(SecretaryHomeRoute, inclusive = false)
            onOpenHandled()
        }
    }
    NavHost(navController = nav, startDestination = SecretaryHomeRoute) {
        composable<SecretaryHomeRoute> {
            SecretaryHomeScreen(
                secretary = secretary,
                onOpenProfile = { nav.navigate(ProfileRoute) },
                onAskDoctor = { nav.navigate(AskDoctorRoute) },
                onOpenDiary = { nav.navigate(SecretaryDiaryRoute(it)) },
            )
        }
        composable<AskDoctorRoute> { AskDoctorScreen(onClose = { nav.popBackStack() }) }
        composable<SecretaryDiaryRoute> { entry ->
            val doctorId = entry.toRoute<SecretaryDiaryRoute>().doctorId
            SecretaryDiaryScreen(
                onBack = { nav.popBackStack() },
                onBook = { day -> nav.navigate(SecretaryBookRoute(doctorId, day.toString())) },
                onChange = { day, appointmentId -> nav.navigate(SecretaryBookRoute(doctorId, day.toString(), appointmentId)) },
                onRemind = { day, id -> nav.navigate(RemindersRoute(doctorId, day?.toString(), id)) },
                onPay = { nav.navigate(PaymentRoute(doctorId, it.patientId, it.visitType, it.id)) },
                onPayments = { nav.navigate(FeesRoute(doctorId)) },
            )
        }
        composable<RemindersRoute> { RemindersScreen(onBack = { nav.popBackStack() }) }
        paymentScreens(nav)
        composable<SecretaryBookRoute> { SecretaryBookScreen(onClose = { nav.popBackStack() }) }
        composable<ProfileRoute> {
            ProfileScreen(
                setupMode = false, onBack = { nav.popBackStack() }, onSignOut = onSignOut,
                onChangePassword = { nav.navigate(ChangePasswordRoute) },
                onAbout = { nav.navigate(AboutRoute) },
                onDeleteProfile = { nav.navigate(DeleteAccountRoute) },
            )
        }
        composable<AboutRoute> { AboutScreen(onBack = { nav.popBackStack() }) }
        composable<ChangePasswordRoute> { ChangePasswordScreen(onBack = { nav.popBackStack() }) }
        composable<DeleteAccountRoute> { DeleteAccountScreen(onBack = { nav.popBackStack() }) }
    }
}

private fun feeActions(nav: NavHostController, doctorId: String) = FeeActions(
    onPay = { nav.navigate(PaymentRoute(doctorId, it)) },
    onCorrect = { nav.navigate(PaymentRoute(doctorId, it.patientId, correctId = it.id)) },
    onReceipt = { nav.navigate(ReceiptRoute(doctorId, it.patientId, it.id)) },
    onPatient = { nav.navigate(PatientFeesRoute(doctorId, it)) },
    onSettings = { nav.navigate(FeeSettingsRoute) },
)

/** Payments, for doctors and secretaries alike; the server decides what each sees. */
private fun NavGraphBuilder.paymentScreens(nav: NavHostController) {
    composable<FeesRoute> { entry -> FeesScreen(onBack = { nav.popBackStack() }, feeActions(nav, entry.toRoute<FeesRoute>().doctorId)) }
    composable<PaymentRoute> { entry ->
        val doctorId = entry.toRoute<PaymentRoute>().doctorId
        PaymentScreen(onClose = { nav.popBackStack() }, onReceipt = {
            nav.navigate(ReceiptRoute(doctorId, it.patientId, it.id)) { popUpTo<PaymentRoute> { inclusive = true } }
        })
    }
    composable<ReceiptRoute> { ReceiptScreen(onBack = { nav.popBackStack() }) }
}

private fun Attachment.viewerRoute() = FileViewerRoute(storagePath, mimeType, caption ?: fileName)
