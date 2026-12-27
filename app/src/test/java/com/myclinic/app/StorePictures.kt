package com.myclinic.app

import android.app.Application
import android.content.ContentProvider
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.SavedStateHandle
import com.myclinic.app.data.export.AndroidPaperCanvas
import com.myclinic.app.data.export.ExportedFile
import com.myclinic.app.data.export.ResearchZipWriter
import com.myclinic.app.data.fees.FeeRepository
import com.myclinic.app.data.fees.NewPayment
import com.myclinic.app.data.prescription.PaperPdfWriter
import com.myclinic.app.data.prescription.PaperCanvas
import com.myclinic.app.data.prescription.PdfPrescriptionPaper
import com.myclinic.app.data.prescription.PrescriptionLayout
import com.myclinic.app.data.push.PushChannel
import com.myclinic.app.ui.appointments.DiaryScreen
import com.myclinic.app.ui.appointments.DiaryViewModel
import com.myclinic.app.ui.fees.FeeActions
import com.myclinic.app.ui.fees.FeesScreen
import com.myclinic.app.ui.fees.FeesViewModel
import com.myclinic.app.ui.files.FileRenderer
import com.myclinic.app.ui.home.HomeScreen
import com.myclinic.app.ui.home.HomeViewModel
import com.myclinic.app.ui.patients.PatientDetailScreen
import com.myclinic.app.ui.patients.PatientDetailViewModel
import com.myclinic.app.ui.patients.PatientListScreen
import com.myclinic.app.ui.patients.PatientListViewModel
import com.myclinic.app.ui.prescriptions.PrescriptionScreen
import com.myclinic.app.ui.prescriptions.PrescriptionViewModel
import com.myclinic.app.ui.theme.MyClinicTheme
import com.myclinic.domain.appointment.Appointment
import com.myclinic.domain.fees.FeeBalance
import com.myclinic.domain.fees.FeeEntry
import com.myclinic.domain.fees.FeeLetterhead
import com.myclinic.domain.fees.FeeSettings
import com.myclinic.domain.fees.PatientFees
import com.myclinic.domain.model.VerificationStatus
import com.myclinic.domain.prescription.Letterhead
import com.myclinic.domain.prescription.Prescription
import com.myclinic.domain.prescription.PrescriptionSetup
import com.myclinic.domain.prescription.RxItem
import com.myclinic.domain.prescription.RxText
import com.myclinic.domain.prescription.SignatureFormat
import com.myclinic.domain.record.Allergy
import com.myclinic.domain.record.CsvFile
import com.myclinic.domain.record.DateFilter
import com.myclinic.domain.record.Examination
import com.myclinic.domain.record.HospitalAdmission
import com.myclinic.domain.record.InvestigationRequest
import com.myclinic.domain.record.InvestigationResult
import com.myclinic.domain.record.LabValue
import com.myclinic.domain.record.Patient
import com.myclinic.domain.record.PatientRecord
import com.myclinic.domain.record.PresentingComplaint
import com.myclinic.domain.record.SurgicalCase
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.lang.reflect.Proxy
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

/**
 * Makes the Google Play pictures from the app's real screens, filled with an
 * invented clinic. Not part of the normal tests; see docs/RELEASE.md.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [32], qualifiers = "w432dp-h768dp-400dpi")
class StorePictures {
    @get:Rule val compose = createEmptyComposeRule()
    private val zone = ZoneId.of("Africa/Cairo")
    private val today get() = java.time.LocalDate.now(zone)
    private lateinit var lang: String

    private fun t(en: String, ar: String) = if (lang == "ar") ar else en
    private fun day(offset: Long) = today.plusDays(offset).toString()
    private fun at(offset: Long, h: Int, m: Int) = today.plusDays(offset).atTime(LocalTime.of(h, m)).atZone(zone).toInstant().toString()

    @Before
    fun start() {
        assumeTrue("Only with -Pstore", System.getProperty("store") != null)
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        // Lets the shared texts and pictures be found (on a phone Android starts this itself).
        @Suppress("UNCHECKED_CAST")
        Robolectric.setupContentProvider(Class.forName("org.jetbrains.compose.resources.AndroidContextProvider") as Class<ContentProvider>)
        startKoin { modules(module { single { none<PushChannel>() } }) }
    }

    @After
    fun stop() = stopKoin()

    @Test fun english() = all("en")
    @Test fun arabic() = all("ar")

    private fun all(language: String) {
        lang = language
        RuntimeEnvironment.setQualifiers(if (language == "ar") "+ar-rEG-ldrtl" else "+en-rGB-ldltr")
        Locale.setDefault(Locale(language, if (language == "ar") "EG" else "GB"))
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(language))
        val repo = FakePatientRepository().apply { records.value = clinic() }
        val me = demoDoctor().copy(fullName = t("Dr Sara Demo", "د. سارة تجريبي"), hospital = t("Demo Hospital", "مستشفى تجريبي"),
            verificationStatus = VerificationStatus.VERIFIED, grade = "consultant", preferredLanguage = language)
        val doctors = FakeDoctorRepository(me).apply { runBlocking { refreshMyProfile() } }
        val alerts = FakeNotificationRepository()
        val no = {}

        compose.mainClock.autoAdvance = false
        shot("1-home") { HomeScreen(me, no, no, {}, no, {}, { _, _ -> }, no, no, no, no, no, no, HomeViewModel(repo, alerts, doctors)) }
        shot("2-patients") { PatientListScreen(DateFilter.ALL, false, no, {}, no, PatientListViewModel(repo)) }
        val record = @Composable {
            PatientDetailScreen(no, { _, _, _ -> }, { _, _ -> }, {}, {}, no, {}, {}, {},
                PatientDetailViewModel(SavedStateHandle(mapOf("patientId" to "p1")), repo, doctors, none(), none(), none(), none()))
        }
        shot("3-record", content = record)
        shot("7-timeline", then = {
            compose.onNodeWithText(t("Timeline", "الخط الزمني")).performClick()
            settle()
            compose.onRoot().performTouchInput { swipeUp(startY = height * 0.9f, endY = height * 0.45f) }
        }, content = record)
        shot("4-appointments") { DiaryScreen(no, {}, {}, {}, { _, _ -> }, {}, DiaryViewModel(repo, doctors, alerts)) }
        val pages = Pages()
        shot("5-prescription") {
            PrescriptionScreen(no, {}, PrescriptionViewModel(SavedStateHandle(mapOf("patientId" to "p1", "prescriptionId" to "rx1")), repo, doctors,
                FakeSetups(PrescriptionSetup(letterhead())), PdfPrescriptionPaper(pages, pages)))
        }
        shot("6-payments") {
            FeesScreen(no, FeeActions({}, {}, {}),
                FeesViewModel(SavedStateHandle(mapOf("doctorId" to me.id)), Payments(), doctors, repo, FakeSecretaryRepository(), NoSheets))
        }
        featureGraphic()
        icon()
    }

    private fun settle() = repeat(40) { compose.mainClock.advanceTimeBy(100); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(25) }

    private fun shot(name: String, then: () -> Unit = {}, content: @Composable () -> Unit) {
        val screen = Robolectric.buildActivity(ComponentActivity::class.java)
        screen.get().setTheme(R.style.Theme_MyClinic)
        screen.setup()
        // View models are made once, not at each redraw.
        screen.get().setContent { MyClinicTheme(darkTheme = false) { content() } }
        // Drawing by hand: a loading circle never becomes idle.
        settle()
        then()
        settle()
        val view = screen.get().window.decorView
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture).apply { drawColor(Color.WHITE) })
        save(name, picture)
        screen.pause().stop().destroy()
    }

    /** Google wants no transparency. */
    private fun save(name: String, picture: Bitmap) {
        picture.setHasAlpha(false)
        val file = File(System.getProperty("store"), "$lang/$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun cross(canvas: Canvas, x: Float, y: Float, scale: Float) = canvas.drawPath(Path().apply {
        moveTo(14f, 0f); rLineTo(16f, 0f); rLineTo(0f, 14f); rLineTo(14f, 0f); rLineTo(0f, 16f); rLineTo(-14f, 0f)
        rLineTo(0f, 14f); rLineTo(-16f, 0f); rLineTo(0f, -14f); rLineTo(-14f, 0f); rLineTo(0f, -16f); rLineTo(14f, 0f); close()
        transform(android.graphics.Matrix().apply { setScale(scale, scale); postTranslate(x, y) })
    }, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })

    /** The phone icon; Google rounds the corners itself. */
    private fun icon() {
        val b = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val c = Canvas(b).apply { drawColor(TEAL) }
        val scale = 512 / 72f
        cross(c, 256 - 22 * scale, 256 - 22 * scale, scale)
        save("icon-512", b)
    }

    private fun featureGraphic() {
        val b = Bitmap.createBitmap(1024, 500, Bitmap.Config.ARGB_8888)
        val c = Canvas(b).apply { drawColor(TEAL) }
        val ar = lang == "ar"
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = if (ar) Paint.Align.RIGHT else Paint.Align.LEFT }
        val x = if (ar) 640f else 384f
        cross(c, if (ar) 720f else 90f, 145f, 210 / 44f)
        c.drawText(t("My Clinic", "عيادتي"), x, 245f, paint.apply { textSize = 100f; typeface = Typeface.DEFAULT_BOLD })
        c.drawText(t("Patient records for doctors", "ملفات المرضى للأطباء"), x, 320f, paint.apply { textSize = 42f; typeface = Typeface.DEFAULT })
        save("feature-graphic", b)
    }

    // ---- The invented clinic ----

    private fun patient(id: String, en: String, ar: String, age: Int, sex: String, diagnosisEn: String, diagnosisAr: String, visit: Appointment? = null) =
        PatientRecord(
            Patient(id, "demo-id", t(en, ar), ageYears = age, sex = sex, fileNumber = "D-10${id.drop(1)}", phone = "+201000000000",
                primaryDiagnosis = t(diagnosisEn, diagnosisAr), createdAt = at(if (visit?.visitType == "new") 0 else -20, 9, 0), updatedAt = at(0, 9, 0)),
            appointments = listOfNotNull(visit),
        )

    private fun visit(patient: String, h: Int, m: Int, type: String, status: String) =
        Appointment("a$patient", patient, "demo-id", at(0, h, m), 20, type, status, createdBy = "demo-id")

    private fun clinic(): List<PatientRecord> = listOf(
        patient("p1", "Mona Demo", "منى تجريبي", 42, "female", "Gallstones", "حصوات بالمرارة", visit("p1", 17, 0, "follow_up", "done")).copy(
            complaints = listOf(PresentingComplaint("c1", "p1", t("Pain under the right ribs after meals", "ألم أسفل الضلوع اليمنى بعد الأكل"),
                onsetDate = day(-30), recordedAt = at(-14, 17, 0), createdAt = at(-14, 17, 0))),
            allergies = listOf(Allergy("al1", "p1", t("Penicillin", "بنسلين"), t("Rash", "طفح جلدي"), "moderate", createdAt = at(-14, 17, 2))),
            examinations = listOf(Examination("e1", "p1", at(-14, 17, 10), t("Mild tenderness, soft abdomen", "ألم بسيط عند الضغط، والبطن لينة"),
                pulseBpm = 78, systolicMmhg = 125, diastolicMmhg = 80, temperatureC = 36.9, spo2Percent = 98, createdAt = at(-14, 17, 10))),
            investigationRequests = listOf(InvestigationRequest("i1", "p1", "lab", listOf("CBC", "LFT"), status = "reviewed",
                requestedAt = at(-14, 17, 20), resultedAt = at(-12, 11, 0), reviewedAt = at(-12, 18, 0), createdAt = at(-14, 17, 20))),
            investigationResults = listOf(InvestigationResult("r1", "p1", "i1", "lab", t("Blood count", "صورة دم"), day(-12),
                labValues = listOf(LabValue("Hb", 12.8, unit = "g/dL", low = 12.0, high = 15.5), LabValue("WBC", 11.9, unit = "10⁹/L", low = 4.0, high = 11.0)),
                createdAt = at(-12, 11, 0))),
            surgicalCases = listOf(SurgicalCase("s1", "p1", t("Gallstones", "حصوات بالمرارة"), t("Laparoscopic cholecystectomy", "استئصال المرارة بالمنظار"),
                day(3), "scheduled", createdAt = at(-7, 17, 0))),
            prescriptions = listOf(prescription()),
        ),
        patient("p2", "Karim Demo", "كريم تجريبي", 35, "male", "Inguinal hernia", "فتق إربي", visit("p2", 17, 20, "follow_up", "done")).copy(
            surgicalCases = listOf(SurgicalCase("s2", "p2", t("Inguinal hernia", "فتق إربي"), t("Hernia repair", "إصلاح الفتق"), day(5), "planned")),
        ),
        patient("p3", "Layla Demo", "ليلى تجريبي", 58, "female", "Thyroid nodule", "عقدة بالغدة الدرقية", visit("p3", 17, 40, "new", "arrived")).copy(
            investigationRequests = listOf(InvestigationRequest("i3", "p3", "imaging", listOf(t("Neck ultrasound", "موجات صوتية على الرقبة")),
                status = "result_uploaded", requestedAt = at(-3, 18, 0), resultedAt = at(-1, 13, 0))),
        ),
        patient("p4", "Omar Demo", "عمر تجريبي", 27, "male", "Appendicitis", "التهاب الزائدة الدودية").copy(
            admissions = listOf(HospitalAdmission("h4", "p4", t("Demo Hospital", "مستشفى تجريبي"), day(-1), reason = t("Appendicectomy", "استئصال الزائدة"))),
        ),
        patient("p5", "Nadia Demo", "نادية تجريبي", 49, "female", "Breast lump", "كتلة بالثدي", visit("p5", 18, 0, "new", "booked")),
        patient("p6", "Hassan Demo", "حسن تجريبي", 63, "male", "Diabetic foot", "قدم سكري", visit("p6", 18, 20, "procedure", "booked")),
        patient("p7", "Youssef Demo", "يوسف تجريبي", 31, "male", "Lipoma", "ورم دهني", visit("p7", 18, 40, "other", "booked")),
    )

    private fun letterhead() = Letterhead(
        nameAr = "د. سارة تجريبي", nameEn = "Dr Sara Demo", titleAr = "استشاري الجراحة العامة", titleEn = "Consultant General Surgeon",
        workplaceAr = "عيادة تجريبية", workplaceEn = "Demo Clinic", address = t("12 Demo Street", "12 شارع تجريبي"), phone = "0100 000 0000",
        hours = "5–9", signature = SignatureFormat.NAME, language = lang,
    )

    private fun prescription() = Prescription(
        "rx1", "p1", issuedAt = at(0, 17, 10), language = lang, patientAge = 42, signed = true, letterhead = letterhead(), followUpOn = day(14),
        items = listOf(
            RxItem("Paracetamol 500 mg", t("1 tablet", "قرص"), "every_8h", "after_food", 5),
            RxItem("Omeprazole 20 mg", t("1 capsule", "كبسولة"), "once_daily", "before_food", 14),
        ).map { it.copy(instructions = RxText.instructions(it, lang)) },
        createdBy = "demo-id", createdAt = at(0, 17, 10),
    )

    private inner class Payments : FeeRepository {
        private fun line(id: String, en: String, ar: String, kind: String, price: Int, paid: Int, method: String, h: Int, m: Int) =
            FeeEntry(id, id, t(en, ar), paidOn = day(0), kind = kind, price = price, paid = paid, method = method, createdAt = at(0, h, m), recordedBy = t("Dr Sara Demo", "د. سارة تجريبي"), byDoctor = true)
        override suspend fun entries(doctorId: String, from: LocalDate, to: LocalDate) = Result.success(listOf(
            line("p3", "Layla Demo", "ليلى تجريبي", "new", 400, 400, "instapay", 17, 40),
            line("p2", "Karim Demo", "كريم تجريبي", "follow_up", 200, 100, "cash", 17, 20),
            line("p1", "Mona Demo", "منى تجريبي", "follow_up", 200, 200, "card", 17, 0),
        ))
        override suspend fun patient(doctorId: String, patientId: String) = Result.success(PatientFees(today = day(0)))
        override suspend fun record(doctorId: String, payment: NewPayment) = Result.success(Unit)
        override suspend fun void(doctorId: String, id: String, reason: String) = Result.success(Unit)
        override suspend fun letterhead(doctorId: String) = Result.success(FeeLetterhead())
        override suspend fun balances() = Result.success(emptyList<FeeBalance>())
        override suspend fun settings() = Result.success(FeeSettings())
        override suspend fun saveSettings(settings: FeeSettings) = Result.success(Unit)
        override suspend fun savePatientPrices(patientId: String, prices: Map<String, Int>) = Result.success(Unit)
        override suspend fun logExport(from: LocalDate, to: LocalDate) = Result.success(Unit)
    }

    private object NoSheets : ResearchZipWriter {
        override suspend fun write(files: List<CsvFile>, today: LocalDate, title: String) = ExportedFile("/z", "application/zip", title)
        override suspend fun sheet(file: CsvFile, title: String) = ExportedFile("/z", "text/csv", title)
    }

    /** The app's own paper drawing, straight to pictures instead of a PDF. */
    private class Pages : PaperPdfWriter, FileRenderer {
        private val drawn = mutableListOf<Bitmap>()
        override suspend fun render(draw: (PaperCanvas) -> Unit): ByteArray {
            drawn.clear()
            val scale = 1080 / PrescriptionLayout.PAGE_W
            draw(AndroidPaperCanvas {
                val page = Bitmap.createBitmap(1080, (PrescriptionLayout.PAGE_H * scale).toInt(), Bitmap.Config.ARGB_8888)
                drawn += page
                Canvas(page).apply { drawColor(Color.WHITE); scale(scale, scale) }
            })
            return ByteArray(0)
        }
        override suspend fun save(bytes: ByteArray, title: String) = ExportedFile("/z", "application/pdf", title)
        override suspend fun image(bytes: ByteArray, maxPx: Int): ImageBitmap = error("no photos here")
        override suspend fun pdfPages(bytes: ByteArray, widthPx: Int, maxPages: Int) = drawn.map { it.asImageBitmap() } to false
    }

    /** Stands in for parts these screens don't use; yes/no questions get "no". */
    private inline fun <reified T> none(): T = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ ->
        if (m.returnType == Boolean::class.javaPrimitiveType) false else error("${m.name} is not available here")
    } as T

    private companion object { const val TEAL = 0xFF0B6E79.toInt() }
}
