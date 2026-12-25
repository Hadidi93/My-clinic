package com.myclinic.domain.prescription

/** Anything issued on the doctor's paper: a prescription or a report. Locked once issued. */
interface PaperDoc {
    val id: String
    val patientId: String
    val issuedAt: String?
    val createdAt: String?
    val createdBy: String?
    val language: String
    val patientAge: Int?
    val letterhead: Letterhead
    val signed: Boolean
    val cancelledAt: String?
    val cancelReason: String?
    val isCancelled: Boolean get() = cancelledAt != null

    /** The same paper without the times the server changes after an upload. */
    fun settled(): PaperDoc
}
