package com.myclinic.domain.prescription

import com.myclinic.domain.forms.Localized
import com.myclinic.domain.record.Allergy
import com.myclinic.domain.record.PatientSearch
import com.myclinic.domain.record.RecordEntry
import com.myclinic.domain.report.ReportTemplate
import com.myclinic.domain.validation.normalizeDigits
import kotlinx.serialization.Serializable

/**
 * One medicine on a prescription. [frequency], [timing] and [durationUnit]
 * are codes (see [RxText]); [instructions] is the finished sentence for the
 * patient, fixed when the prescription is issued.
 */
@Serializable
data class RxItem(
    val name: String,
    val dose: String? = null,
    val frequency: String? = null,
    val timing: String? = null,
    val duration: Int? = null,
    val durationUnit: String? = null,
    val note: String? = null,
    val instructions: String = "",
    /** The doctor saw the allergy warning for this medicine and confirmed it. */
    val allergyConfirmed: Boolean = false,
)

/** An issued prescription. It can only be cancelled, never changed. */
@Serializable
data class Prescription(
    override val id: String,
    override val patientId: String,
    override val issuedAt: String? = null,
    /** Language of the paper and the instructions: "ar" or "en". */
    override val language: String = "ar",
    /** The patient's age on the day it was written. */
    override val patientAge: Int? = null,
    /** Only when the doctor chose to print it. */
    val diagnosis: String? = null,
    val items: List<RxItem> = emptyList(),
    val notes: String? = null,
    val followUpOn: String? = null,
    override val letterhead: Letterhead = Letterhead(),
    /** The printed signature was switched on (the picture itself is never stored here). */
    override val signed: Boolean = false,
    override val cancelledAt: String? = null,
    override val cancelReason: String? = null,
    override val createdBy: String? = null,
    override val createdAt: String? = null,
    override val updatedAt: String? = null,
    override val deletedAt: String? = null,
) : RecordEntry, PaperDoc {
    override fun settled() = copy(issuedAt = issuedAt ?: createdAt, createdAt = null, updatedAt = null)
}

/** Who and where, printed at the top and bottom of the paper. */
@Serializable
data class Letterhead(
    val nameAr: String = "",
    val nameEn: String = "",
    val titleAr: String = "",
    val titleEn: String = "",
    val workplaceAr: String = "",
    val workplaceEn: String = "",
    val address: String = "",
    val phone: String = "",
    val hours: String = "",
    val style: String = PaperStyle.CLASSIC,
    val logo: String = LogoChoice.STITCHES,
    val initials: String = "",
    val signature: String = SignatureFormat.BLANK,
    val language: String = "ar",
    /** Tick "Print the diagnosis" by default on a new prescription. */
    val showDiagnosis: Boolean = false,
) {
    /** A paper needs at least the doctor's name. */
    val isReady: Boolean get() = nameAr.isNotBlank() || nameEn.isNotBlank()
}

object PaperStyle {
    const val CLASSIC = "classic"
    const val MODERN = "modern"
    const val SIMPLE = "simple"
    val ALL = listOf(CLASSIC, MODERN, SIMPLE)
}

object LogoChoice {
    const val STITCHES = "stitches"
    const val PULSE = "pulse"
    const val INITIALS = "initials"
    const val SHIELD = "shield"
    const val PHOTO = "photo"
    const val NONE = "none"
    val ALL = listOf(STITCHES, PULSE, INITIALS, SHIELD, PHOTO, NONE)
}

/** How the doctor's signature appears. BLANK = an empty line to sign by hand. */
object SignatureFormat {
    const val BLANK = "blank"
    const val DRAWN = "drawn"
    const val PHOTO = "photo"
    const val NAME = "name"
    val ALL = listOf(BLANK, DRAWN, PHOTO, NAME)
}

@Serializable
data class RxTemplate(val id: String, val name: String, val items: List<RxItem>)

/** One doctor's private prescription settings. Pictures are Base64 JPEGs. */
@Serializable
data class PrescriptionSetup(
    val letterhead: Letterhead = Letterhead(),
    val templates: List<RxTemplate> = emptyList(),
    /** Medicines this doctor has prescribed, newest first, with their usual instructions. */
    val medicines: List<RxItem> = emptyList(),
    /** Pen strokes: x, y, x, y... each from 0 to 1 of the signing area. */
    val signatureDrawing: List<List<Float>> = emptyList(),
    val signaturePhoto: String? = null,
    val logoPhoto: String? = null,
    /** Hospital names this doctor has used, newest first. */
    val hospitals: List<String> = emptyList(),
    val reportTemplates: List<ReportTemplate> = emptyList(),
) {
    /** The chosen signature really exists, so it can be printed. */
    val canSign: Boolean
        get() = when (letterhead.signature) {
            SignatureFormat.DRAWN -> signatureDrawing.isNotEmpty()
            SignatureFormat.PHOTO -> signaturePhoto != null
            SignatureFormat.NAME -> letterhead.isReady
            else -> false
        }

    /** Adds the medicines just prescribed to the front of the list. */
    fun remember(items: List<RxItem>): PrescriptionSetup {
        val fresh = items.map { it.copy(name = it.name.trim(), note = null, instructions = "", allergyConfirmed = false) }
            .distinctBy { PatientSearch.normalize(it.name) }
        val names = fresh.map { PatientSearch.normalize(it.name) }.toSet()
        return copy(medicines = (fresh + medicines.filter { PatientSearch.normalize(it.name) !in names }).take(MAX_MEDICINES))
    }

    fun rememberHospital(name: String): PrescriptionSetup {
        val clean = name.trim()
        if (clean.isEmpty()) return this
        val key = PatientSearch.normalize(clean)
        return copy(hospitals = (listOf(clean) + hospitals.filter { PatientSearch.normalize(it) != key }).take(MAX_HOSPITALS))
    }

    /** Hospitals to offer while typing; none once the name is complete. */
    fun hospitalSuggestions(typed: String, max: Int = 6): List<String> {
        val q = PatientSearch.normalize(typed)
        return hospitals.filter { q in PatientSearch.normalize(it) && it != typed.trim() }
            .sortedBy { if (PatientSearch.normalize(it).startsWith(q)) 0 else 1 }
            .take(max)
    }

    /** My own medicines that match what is being typed; names that start with it come first. */
    fun suggestions(typed: String, max: Int = 6): List<RxItem> {
        val q = PatientSearch.normalize(typed)
        if (q.isEmpty()) return medicines.take(max)
        return medicines.filter { q in PatientSearch.normalize(it.name) }
            .sortedBy { if (PatientSearch.normalize(it.name).startsWith(q)) 0 else 1 }
            .take(max)
    }
}

private const val MAX_MEDICINES = 300
private const val MAX_HOSPITALS = 100

/** Limits, the same as (or tighter than) the checks in the database. */
object RxRules {
    const val MAX_ITEMS = 12
    const val MAX_TEMPLATES = 60
    const val MAX_NAME = 120
    const val MAX_DOSE = 80
    const val MAX_NOTE = 200
    const val MAX_NOTES = 500
    const val MAX_DURATION = 365

    /**
     * Tidies what was typed so a dose can't be misread: digits as 0-9 (the
     * Arabic zero is only a dot), "٫" as a decimal point, and ".5" as "0.5".
     */
    fun clean(text: String): String = text.normalizeDigits()
        .replace(Regex("(?<=\\d)٫(?=\\d)"), ".")
        .replace(Regex("(?<![\\d.])[.٫](?=\\d)"), "0.")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun clean(item: RxItem): RxItem = item.copy(
        name = clean(item.name),
        dose = item.dose?.let(::clean)?.ifEmpty { null },
        note = item.note?.let(::clean)?.ifEmpty { null },
        durationUnit = item.durationUnit.takeIf { item.duration != null },
    )
}

/** Finds recorded allergies whose name appears in a medicine's name (or the other way round). */
object AllergyCheck {
    /** Words that say nothing about which medicine it is. */
    private val GENERIC = setOf(
        "allergy", "allergic", "medicine", "medication", "drug", "drugs", "tablet", "tablets", "tabs", "capsule", "capsules",
        "caps", "cream", "ointment", "syrup", "injection", "ampoule", "ampoules", "vial", "drops", "spray", "solution",
        "suspension", "sachet", "suppository", "forte", "extra", "plus", "acid", "sodium", "potassium", "with", "and",
        "حساسيه", "دواء", "ادويه", "اقراص", "قرص", "كبسول", "كبسولات", "كبسوله", "شراب", "مرهم", "كريم", "حقن", "حقنه", "نقط",
    )

    private fun words(text: String): List<String> = PatientSearch.normalize(text)
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { w -> w.length >= 2 && w !in GENERIC && w.any { it.isLetter() } }

    /**
     * It only compares names: it doesn't know drug families or brand names,
     * so no match does NOT mean the medicine is safe. The screens say so.
     */
    fun matches(medicine: String, allergies: List<Allergy>): List<Allergy> {
        val medicineWords = words(medicine)
        val whole = PatientSearch.normalize(medicine)
        return allergies.filter { a ->
            val allergen = PatientSearch.normalize(a.allergen)
            allergen.isNotEmpty() && (allergen == whole || words(a.allergen).any { w ->
                medicineWords.any { m ->
                    m == w || (w.length >= MIN_PART && w in m) || (m.length >= MIN_PART && m in w)
                }
            })
        }
    }

    private const val MIN_PART = 4
}

/** The patient's instructions, in Arabic or English, always with the digits 0-9. */
object RxText {
    val FREQUENCIES: Map<String, Localized> = linkedMapOf(
        "once_daily" to Localized("once a day", "مرة واحدة يوميًا"),
        "twice_daily" to Localized("twice a day", "مرتين يوميًا"),
        "three_daily" to Localized("3 times a day", "3 مرات يوميًا"),
        "every_12h" to Localized("every 12 hours", "كل 12 ساعة"),
        "every_8h" to Localized("every 8 hours", "كل 8 ساعات"),
        "every_6h" to Localized("every 6 hours", "كل 6 ساعات"),
        "when_needed" to Localized("when needed", "عند اللزوم"),
    )
    val TIMINGS: Map<String, Localized> = linkedMapOf(
        "after_food" to Localized("after food", "بعد الأكل"),
        "before_food" to Localized("before food", "قبل الأكل"),
        "bedtime" to Localized("at bedtime", "قبل النوم"),
    )
    val UNITS: Map<String, Localized> = linkedMapOf(
        "days" to Localized("days", "أيام"),
        "weeks" to Localized("weeks", "أسابيع"),
        "months" to Localized("months", "شهور"),
    )

    /** "قرص كل 8 ساعات بعد الأكل لمدة 5 أيام. <note>" */
    fun instructions(item: RxItem, language: String): String {
        val main = listOfNotNull(
            item.dose?.takeIf { it.isNotBlank() },
            FREQUENCIES[item.frequency]?.get(language),
            TIMINGS[item.timing]?.get(language),
            item.duration?.takeIf { it > 0 }?.let { duration(it, item.durationUnit ?: "days", language) },
        ).joinToString(" ")
        return listOfNotNull(main.ifEmpty { null }, item.note?.takeIf { it.isNotBlank() }).joinToString(". ")
    }

    fun duration(n: Int, unit: String, language: String): String =
        (if (language == "ar") "لمدة " else "for ") + count(n, unit, language)

    /** "5 days" / "5 أيام" */
    fun count(n: Int, unit: String, language: String): String {
        if (language != "ar") {
            val word = (UNITS[unit] ?: UNITS.getValue("days")).en
            return "$n ${if (n == 1) word.dropLast(1) else word}"
        }
        val f = ARABIC_UNITS[unit] ?: ARABIC_UNITS.getValue("days")
        val rest = n % 100
        return when {
            n == 1 -> "${f.one} واحد"
            n == 2 -> f.two
            rest in 3..10 -> "$n ${f.few}"
            rest in 11..99 -> "$n ${f.many}"
            else -> "$n ${f.one}"
        }
    }

    private class Forms(val one: String, val two: String, val few: String, val many: String)

    private val ARABIC_UNITS = mapOf(
        "days" to Forms("يوم", "يومين", "أيام", "يومًا"),
        "weeks" to Forms("أسبوع", "أسبوعين", "أسابيع", "أسبوعًا"),
        "months" to Forms("شهر", "شهرين", "أشهر", "شهرًا"),
    )
}
