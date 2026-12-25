package com.myclinic.domain.appointment

import com.myclinic.domain.forms.Localized
import com.myclinic.domain.record.Dates
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.RecordEntry
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.minutes

/** A visit in a doctor's diary. No free text on purpose: secretaries will see these. */
@Serializable
data class Appointment(
    override val id: String,
    override val patientId: String,
    val doctorId: String,
    val startsAt: String,
    val durationMinutes: Int = 20,
    val visitType: String = VisitType.NEW,
    val status: String = AppointmentStatus.BOOKED,
    /** When its reminder was last opened in WhatsApp; forgotten when the time changes. */
    val remindedAt: String? = null,
    override val createdBy: String? = null,
    override val createdAt: String? = null,
    override val updatedAt: String? = null,
    override val deletedAt: String? = null,
) : RecordEntry {
    val start: Instant? get() = Dates.instant(startsAt)
    val end: Instant? get() = start?.plus(durationMinutes.minutes)

    /** Cancelled and missed visits don't take up time. */
    val takesTime: Boolean get() = status != AppointmentStatus.CANCELLED && status != AppointmentStatus.NO_SHOW
}

object AppointmentStatus {
    const val BOOKED = "booked"
    const val ARRIVED = "arrived"
    const val DONE = "done"
    const val CANCELLED = "cancelled"
    const val NO_SHOW = "no_show"
    val LABELS: Map<String, Localized> = linkedMapOf(
        BOOKED to Localized("Booked", "محجوز"),
        ARRIVED to Localized("Arrived", "وصل"),
        DONE to Localized("Done", "تم"),
        NO_SHOW to Localized("Didn't come", "لم يحضر"),
        CANCELLED to Localized("Cancelled", "ملغى"),
    )
}

object VisitType {
    const val NEW = "new"
    const val FOLLOW_UP = "follow_up"
    val LABELS: Map<String, Localized> = linkedMapOf(
        NEW to Localized("New visit", "كشف"),
        FOLLOW_UP to Localized("Follow-up", "إعادة"),
        "procedure" to Localized("Procedure", "إجراء"),
        "other" to Localized("Other", "أخرى"),
    )
}

/** An appointment with the patient it is for. */
data class DiaryItem(val appointment: Appointment, val patient: Patient)

/** One doctor's diary, worked out from the records on this phone. */
object Diary {
    val LENGTHS = listOf(10, 15, 20, 30, 45, 60)
    const val MIN_LENGTH = 5
    const val MAX_LENGTH = 240
    private const val OPENING_HOUR = 9
    private const val STEP_MS = 5 * 60_000L

    fun all(records: List<PatientRecord>, doctorId: String?): List<DiaryItem> = records
        .filterNot { it.patient.isDeleted }
        .flatMap { r -> r.appointments.filter { it.doctorId == doctorId }.map { DiaryItem(it, r.patient) } }
        .sortedBy { Dates.sortKey(it.appointment.startsAt) }

    /** Visits that can still be reminded: booked and not yet started. */
    fun toRemind(items: List<DiaryItem>, now: Instant): List<DiaryItem> =
        items.filter { i -> i.appointment.status == AppointmentStatus.BOOKED && i.appointment.start?.let { it > now } == true }

    fun onDay(items: List<DiaryItem>, day: LocalDate, zone: TimeZone = TimeZone.currentSystemDefault()): List<DiaryItem> =
        items.filter { it.appointment.start?.toLocalDateTime(zone)?.date == day }

    /** Appointments that would run at the same time. [ignoreId]: the one being moved. */
    fun overlapping(items: List<DiaryItem>, start: Instant, minutes: Int, ignoreId: String? = null): List<DiaryItem> {
        val end = start + minutes.minutes
        return items.filter { i ->
            val a = i.appointment
            val from = a.start
            val to = a.end
            a.id != ignoreId && a.takesTime && from != null && to != null && from < end && start < to
        }
    }

    /**
     * The first free time to offer on [day]: after the last visit that day,
     * or at 9:00; today, never in the past.
     */
    fun suggestedStart(items: List<DiaryItem>, day: LocalDate, now: Instant, zone: TimeZone = TimeZone.currentSystemDefault()): Instant {
        val opening = day.atTime(LocalTime(OPENING_HOUR, 0)).toInstant(zone)
        val afterLast = onDay(items, day, zone).filter { it.appointment.takesTime }.mapNotNull { it.appointment.end }.maxOrNull() ?: opening
        val isToday = now.toLocalDateTime(zone).date == day
        val earliest = if (isToday) maxOf(afterLast, now) else afterLast
        // Up to the next five minutes.
        val rounded = Instant.fromEpochMilliseconds((earliest.toEpochMilliseconds() + STEP_MS - 1) / STEP_MS * STEP_MS)
        return if (rounded.toLocalDateTime(zone).date == day) rounded else opening
    }
}
