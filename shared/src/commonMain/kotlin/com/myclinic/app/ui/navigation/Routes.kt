package com.myclinic.app.ui.navigation

import kotlinx.serialization.Serializable

// Screen addresses ("routes"). Type-safe: the compiler checks every navigate() call.
@Serializable object LoginRoute
@Serializable object SignUpRoute
@Serializable object ForgotPasswordRoute
@Serializable data class CheckEmailRoute(val email: String)

@Serializable object HomeRoute
@Serializable object ProfileRoute
@Serializable object ChangePasswordRoute
@Serializable object AboutRoute
@Serializable object DeleteAccountRoute
@Serializable object AdminApprovalsRoute
@Serializable data class PatientListRoute(val dateFilter: String = "ALL", val quickAdd: Boolean = false)
@Serializable data class PatientDetailRoute(val patientId: String)
/**
 * Add (entryId = null) or edit one entry of [table] ("patients" = personal data).
 * [requestId]: a new result for that investigation request.
 */
@Serializable data class EntryFormRoute(
    val patientId: String,
    val table: String,
    val entryId: String? = null,
    val requestId: String? = null,
)
/** My appointments, and booking ([appointmentId] = null) or moving one. [day]: "yyyy-MM-dd" to start from. */
@Serializable object DiaryRoute
@Serializable data class BookAppointmentRoute(
    val patientId: String? = null,
    val appointmentId: String? = null,
    val day: String? = null,
)
/** Writing a new prescription, looking at an issued one, and the doctor's own paper and signature. */
@Serializable data class NewPrescriptionRoute(val patientId: String)
/** An operation report or discharge summary; [replacesId]: correcting an issued one. */
@Serializable data class NewReportRoute(val patientId: String, val replacesId: String? = null)
/** Also shows issued reports: [prescriptionId] is then the report. */
@Serializable data class PrescriptionRoute(val patientId: String, val prescriptionId: String)
@Serializable object PrescriptionSetupRoute
@Serializable data class InvestigationRoute(val patientId: String, val requestId: String)
/** [consultFile]: the file is in a consult conversation (consult-files), not the patient record. */
@Serializable data class FileViewerRoute(
    val path: String,
    val mimeType: String,
    val title: String? = null,
    val consultFile: Boolean = false,
)

// Consults, referrals, notifications
@Serializable object ConsultsRoute
@Serializable data class ConsultRoute(val consultId: String)
@Serializable data class NewConsultRoute(val patientId: String)
@Serializable object ReferralsRoute
@Serializable data class NewReferralRoute(val patientId: String)
@Serializable object NotificationsRoute
/** A patient's access log, or (patientId = null) the admin's app-wide activity log. */
@Serializable data class AccessLogRoute(val patientId: String? = null)
/** De-identified spreadsheet of the doctor's own patients, for research or audit. */
@Serializable object ResearchExportRoute

/**
 * WhatsApp reminders: for one visit ([appointmentId]) or a whole [day] (null = tomorrow).
 * [doctorId]: for a secretary, whose diary it is; null = my own.
 */
@Serializable data class RemindersRoute(val doctorId: String? = null, val day: String? = null, val appointmentId: String? = null)
/** The doctor's own secretaries and the requests waiting. */
@Serializable object SecretariesRoute

/** A doctor's payments; for their secretary only today's. */
@Serializable data class FeesRoute(val doctorId: String)
/** Recording a payment; [correctId]: the line being corrected. */
@Serializable data class PaymentRoute(
    val doctorId: String,
    val patientId: String,
    val visitType: String? = null,
    val appointmentId: String? = null,
    val correctId: String? = null,
)
@Serializable data class ReceiptRoute(val doctorId: String, val patientId: String, val entryId: String)
@Serializable data class PatientFeesRoute(val doctorId: String, val patientId: String)
@Serializable object FeeSettingsRoute

// Secretaries
@Serializable object SecretaryHomeRoute
@Serializable object AskDoctorRoute
@Serializable data class SecretaryDiaryRoute(val doctorId: String)
/** Booking ([appointmentId] = null) or moving a visit. [day]: "yyyy-MM-dd", the day it is on. */
@Serializable data class SecretaryBookRoute(val doctorId: String, val day: String, val appointmentId: String? = null)

// Lab/radiology staff
@Serializable object StaffHomeRoute
@Serializable data class StaffRequestRoute(val requestId: String)
