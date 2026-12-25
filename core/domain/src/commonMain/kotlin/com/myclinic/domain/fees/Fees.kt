package com.myclinic.domain.fees

import com.myclinic.domain.appointment.VisitType
import com.myclinic.domain.forms.Localized
import com.myclinic.domain.prescription.Letterhead
import com.myclinic.domain.prescription.PaperDoc
import com.myclinic.domain.record.CsvFile
import com.myclinic.domain.record.Dates
import com.myclinic.domain.record.ResearchExport
import com.myclinic.domain.validation.normalizeDigits
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.serialization.Serializable

/** One line of a doctor's payments: what a visit cost and what was paid. Whole pounds. Never changed, only replaced or cancelled. */
@Serializable
data class FeeEntry(
    val id: String,
    val patientId: String,
    val patientName: String = "",
    val appointmentId: String? = null,
    /** The day in Egypt, decided by the server. */
    val paidOn: String,
    val kind: String,
    val price: Int,
    val discount: Int = 0,
    val paid: Int,
    val method: String? = null,
    val replacesId: String? = null,
    val createdAt: String? = null,
    /** Written by the doctor, not by a secretary. */
    val byDoctor: Boolean = false,
    val recordedBy: String = "",
    val voidedAt: String? = null,
    val voidReason: String? = null,
) {
    val isVoided: Boolean get() = voidedAt != null
    val isBalance: Boolean get() = kind == FeeKind.BALANCE

    /** What this line adds to what the patient owes. */
    val effect: Int get() = price - discount - paid

    /** Still owed for this visit; below zero if too much was paid. */
    val rest: Int get() = if (isBalance) 0 else effect
}

object FeeKind {
    /** Paying what was owed from before. */
    const val BALANCE = "balance"
    val LABELS: Map<String, Localized> = VisitType.LABELS + (BALANCE to Localized("Amount owed from before", "مبلغ مستحق سابق"))

    /** Kinds that can have a usual price. */
    val PRICED: List<String> = VisitType.LABELS.keys.toList()
}

object FeeMethod {
    const val CASH = "cash"
    val LABELS: Map<String, Localized> = linkedMapOf(
        CASH to Localized("Cash", "نقدًا"),
        "card" to Localized("Card", "بطاقة"),
        "instapay" to Localized("InstaPay", "إنستاباي"),
        "wallet" to Localized("Mobile wallet", "محفظة إلكترونية"),
    )
}

/** What the server says about one patient's payments with one doctor (function fee_patient). */
@Serializable
data class PatientFees(
    val patientName: String = "",
    val today: String,
    /** This patient's prices: their own ones, otherwise the usual ones. */
    val prices: Map<String, Int> = emptyMap(),
    val specialPrices: Map<String, Int> = emptyMap(),
    /** May change a usual price and give a discount. */
    val freePrices: Boolean = false,
    val owed: Long = 0,
    /** Newest first; a secretary only gets today's. */
    val entries: List<FeeEntry> = emptyList(),
)

@Serializable
data class FeeSettings(val prices: Map<String, Int> = emptyMap(), val secretaryDiscounts: Boolean = false)

/** A patient who owes money (or, below zero, paid too much). */
@Serializable
data class FeeBalance(val patientId: String, val patientName: String, val owed: Long)

/** The heading of a receipt, without the signature. */
@Serializable
data class FeeLetterhead(val doctorName: String = "", val letterhead: Letterhead = Letterhead(), val logoPhoto: String? = null) {
    val ready: Letterhead
        get() = when {
            letterhead.isReady -> letterhead
            doctorName.any { it in 'ء'..'ي' } -> letterhead.copy(nameAr = doctorName)
            else -> letterhead.copy(nameEn = doctorName)
        }
}

data class FeeTotals(
    /** Money received, also for older visits. */
    val collected: Long,
    val byMethod: Map<String, Long>,
    /** Prices of the visits, before discounts. */
    val charged: Long,
    val discounts: Long,
    /** Of these visits, not paid at the time. */
    val unpaid: Long,
    val visits: Int,
)

object Fees {
    const val MAX = 10_000_000

    /** Everyone sees the same day as the server, wherever the phone is. */
    fun today(): LocalDate = Dates.today(TimeZone.of("Africa/Cairo"))

    fun month(day: LocalDate): Pair<LocalDate, LocalDate> {
        val first = LocalDate(day.year, day.monthNumber, 1)
        return first to first.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
    }

    fun totals(entries: List<FeeEntry>): FeeTotals {
        val valid = entries.filterNot { it.isVoided }
        val visits = valid.filterNot { it.isBalance }
        return FeeTotals(
            collected = valid.sumOf { it.paid.toLong() },
            byMethod = FeeMethod.LABELS.keys.associateWith { m -> valid.filter { it.method == m }.sumOf { it.paid.toLong() } }.filterValues { it > 0 },
            charged = visits.sumOf { it.price.toLong() },
            discounts = visits.sumOf { it.discount.toLong() },
            unpaid = visits.sumOf { it.rest.coerceAtLeast(0).toLong() },
            visits = visits.size,
        )
    }

    private val WHOLE = Regex("\\d+|\\d{1,3}([,٬]\\d{3})+")

    /** "1,500", "١٥٠٠" → 1500; null for anything that isn't a whole amount. */
    fun parse(text: String): Int? {
        val t = text.normalizeDigits().trim()
        if (!WHOLE.matches(t)) return null
        return t.filter { it in '0'..'9' }.toLongOrNull()?.takeIf { it <= MAX }?.toInt()
    }

    fun plain(amount: Long): String {
        val digits = (if (amount < 0) -amount else amount).toString().reversed().chunked(3).joinToString(",").reversed()
        return if (amount < 0) "-$digits" else digits
    }

    fun money(amount: Long, lang: String): String = plain(amount) + if (lang == "ar") " ج.م" else " EGP"
    fun money(amount: Int, lang: String): String = money(amount.toLong(), lang)

    /** The doctor's own list with names, for their accounts. Cancelled lines are left out, so a column can simply be added up. */
    fun sheet(entries: List<FeeEntry>, from: LocalDate, to: LocalDate, lang: String): CsvFile {
        fun t(en: String, ar: String) = if (lang == "ar") ar else en
        val csv = ResearchExport.Csv(
            t("Date", "التاريخ"), t("Patient", "المريض"), t("For", "مقابل"), t("Price", "السعر"), t("Discount", "الخصم"),
            t("Paid", "المدفوع"), t("Method", "الطريقة"), t("Not paid", "المتبقي"), t("Recorded by", "سجلها"),
        )
        entries.filterNot { it.isVoided }.forEach { e ->
            csv.row(
                e.paidOn, e.patientName, FeeKind.LABELS[e.kind]?.get(lang), e.price.toString(), e.discount.toString(), e.paid.toString(),
                e.method?.let { FeeMethod.LABELS[it]?.get(lang) }, e.rest.toString(), e.recordedBy,
            )
        }
        return CsvFile("payments-$from-$to.csv", csv.text())
    }
}

/** A receipt on the doctor's paper. It names no diagnosis, operation or other medical detail. */
data class Receipt(val entry: FeeEntry, override val language: String, override val letterhead: Letterhead) : PaperDoc {
    override val id: String get() = entry.id
    override val patientId: String get() = entry.patientId
    override val issuedAt: String get() = entry.paidOn
    override val createdAt: String? get() = entry.createdAt
    override val createdBy: String? get() = null
    override val patientAge: Int? get() = null
    override val signed: Boolean get() = false
    override val cancelledAt: String? get() = entry.voidedAt
    override val cancelReason: String? get() = null
    override fun settled(): PaperDoc = this

    val title: String get() = if (language == "ar") "إيصال استلام مبلغ" else "Payment receipt"
    val note: String get() = if (language == "ar") "هذا الإيصال ليس فاتورة ضريبية." else "This receipt is not a tax invoice."

    val lines: List<Pair<String, String>>
        get() {
            val ar = language == "ar"
            fun money(n: Int) = Fees.money(n, language)
            return buildList {
                add((if (ar) "رقم الإيصال" else "Receipt no.") to entry.id.filter { it != '-' }.take(8).uppercase())
                add((if (ar) "مقابل" else "For") to service())
                if (!entry.isBalance) {
                    add((if (ar) "السعر" else "Price") to money(entry.price))
                    if (entry.discount > 0) add((if (ar) "الخصم" else "Discount") to money(entry.discount))
                }
                add((if (ar) "المبلغ المدفوع" else "Amount paid") to money(entry.paid))
                FeeMethod.LABELS[entry.method]?.let { add((if (ar) "طريقة الدفع" else "Paid by") to it.get(language)) }
                if (entry.rest > 0) add((if (ar) "المتبقي" else "Still owed") to money(entry.rest))
            }
        }

    /** A procedure isn't named as such. */
    private fun service(): String = when (entry.kind) {
        VisitType.NEW, VisitType.FOLLOW_UP, FeeKind.BALANCE -> FeeKind.LABELS.getValue(entry.kind).get(language)
        else -> if (language == "ar") "خدمة طبية" else "Medical service"
    }
}
