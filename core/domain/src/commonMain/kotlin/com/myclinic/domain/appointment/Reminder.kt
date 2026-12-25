package com.myclinic.domain.appointment

import com.myclinic.domain.model.nameWithoutTitle
import com.myclinic.domain.validation.normalizeDigits
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable

/** The doctor's own wording of the reminder, with {date} and {time} in it. Empty = the standard one. */
@Serializable
data class ReminderWording(val ar: String = "", val en: String = "") {
    fun of(lang: String): String = if (lang == ARABIC) ar else en
    fun with(lang: String, text: String): ReminderWording = if (lang == ARABIC) copy(ar = text) else copy(en = text)

    companion object {
        const val ARABIC = "ar"
        const val ENGLISH = "en"
    }
}

/**
 * The WhatsApp reminder for a visit. It says who, where and when, never why:
 * others may see the patient's phone.
 */
object Reminder {
    const val DATE = "{date}"
    const val TIME = "{time}"
    const val MAX_LENGTH = 600

    /** The wording before the date is filled in. */
    fun standard(lang: String, doctorName: String, clinic: String): String {
        val name = nameWithoutTitle(doctorName)
        val place = clinic.trim()
        return if (lang == ReminderWording.ARABIC) {
            "السلام عليكم، نذكّركم بموعدكم مع د. $name" + (if (place.isEmpty()) "" else " في $place") +
                " يوم $DATE الساعة $TIME. لتغيير الموعد أو إلغائه يرجى الرد على هذه الرسالة."
        } else {
            "Hello, this is a reminder of your appointment with Dr. $name" + (if (place.isEmpty()) "" else " at $place") +
                " on $DATE at $TIME. To change or cancel it, please reply to this message."
        }
    }

    /** Empty is fine (the standard wording is used); otherwise it must say when. */
    fun isUsable(wording: String): Boolean =
        wording.isBlank() || (DATE in wording && TIME in wording && wording.length <= MAX_LENGTH)

    fun text(
        wording: ReminderWording, lang: String, doctorName: String, clinic: String, start: Instant,
        zone: TimeZone = TimeZone.currentSystemDefault(),
    ): String {
        val own = wording.of(lang).trim()
        val template = own.takeIf { it.isNotEmpty() && isUsable(it) } ?: standard(lang, doctorName, clinic)
        val at = start.toLocalDateTime(zone)
        val arabic = lang == ReminderWording.ARABIC
        val day = if (arabic) DAYS_AR.getValue(at.dayOfWeek) else at.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }
        val month = if (arabic) MONTHS_AR[at.monthNumber - 1] else at.month.name.lowercase().replaceFirstChar { it.uppercase() }
        val hour = (at.hour + 11) % 12 + 1
        val half = when {
            arabic -> if (at.hour < 12) "صباحًا" else "مساءً"
            else -> if (at.hour < 12) "AM" else "PM"
        }
        return template
            .replace(DATE, "$day ${at.dayOfMonth} $month ${at.year}")
            .replace(TIME, "$hour:${at.minute.toString().padStart(2, '0')} $half")
    }

    /**
     * The number as WhatsApp needs it (with the country, digits only), or null
     * if it can't be a mobile. Numbers without a country are taken as Egyptian.
     */
    fun whatsAppNumber(phone: String?): String? {
        val typed = phone.orEmpty().normalizeDigits().filter { it.isDigit() || it == '+' }
        val digits = typed.filter { it.isDigit() }
        val full = when {
            typed.startsWith("+") -> digits
            digits.startsWith("00") -> digits.drop(2)
            digits.length == 11 && digits.startsWith("01") -> "2$digits"
            digits.length == 10 && digits.startsWith("1") -> "20$digits"
            digits.length == 12 && digits.startsWith("201") -> digits
            else -> return null
        }
        // "+20 01..." is a common slip: the 0 goes.
        val number = if (full.startsWith("2001")) "20" + full.drop(3) else full
        return number.takeIf { it.length in 9..15 && !it.startsWith("0") && (!it.startsWith("20") || (it.length == 12 && it[2] == '1')) }
    }

    /** Opens WhatsApp itself (not a web page), so the number and text go nowhere else. */
    fun whatsAppLink(number: String, text: String): String = "whatsapp://send?phone=$number&text=${encode(text)}"

    private fun encode(text: String): String = buildString {
        for (b in text.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (c < 128 && (ch.isLetterOrDigit() || ch in "-_.~")) append(ch)
            else append('%').append(HEX[c shr 4]).append(HEX[c and 15])
        }
    }

    private const val HEX = "0123456789ABCDEF"
    private val DAYS_AR = mapOf(
        DayOfWeek.SATURDAY to "السبت", DayOfWeek.SUNDAY to "الأحد", DayOfWeek.MONDAY to "الاثنين", DayOfWeek.TUESDAY to "الثلاثاء",
        DayOfWeek.WEDNESDAY to "الأربعاء", DayOfWeek.THURSDAY to "الخميس", DayOfWeek.FRIDAY to "الجمعة",
    )
    private val MONTHS_AR = listOf("يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو", "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر")
}
