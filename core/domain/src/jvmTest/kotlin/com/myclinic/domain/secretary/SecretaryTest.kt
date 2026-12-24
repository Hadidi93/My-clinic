package com.myclinic.domain.secretary

import com.myclinic.domain.TestData
import com.myclinic.domain.model.AccountType
import com.myclinic.domain.record.RecordJson
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretaryTest {
    @Test
    fun `reads the diary the server sends`() {
        val json = """[{"id":"a1","patient_id":"p1","doctor_id":"d1","starts_at":"2030-01-10T10:00:00+00:00","duration_minutes":20,
            "visit_type":"new","status":"booked","patient":{"id":"p1","full_name":"Demo","sex":"male","age_years":40,"phone":null,
            "file_number":"F1","can_edit":false}}]"""
        val item = RecordJson.decodeFromString(ListSerializer(SecretaryVisit.serializer()), json).single().toDiaryItem()
        assertEquals("Demo", item.patient.fullName)
        assertEquals("a co-managed patient is not the doctor's own", "", item.patient.ownerId)
        assertEquals("2030-01-10T10:20:00Z", item.appointment.end.toString())
    }

    @Test
    fun `reads the links the server sends`() {
        val json = """[{"id":"l1","status":"pending","created_at":"2030-01-01T00:00:00+00:00","doctor":{"id":"d1","full_name":"Dr Demo",
            "specialty":"Surgery","hospital":"Demo","grade":null},"appointment_minutes":15,"doctor_active":true,
            "secretary_name":"Demo S","secretary_phone":null,"secretary_email":"s@example.test"}]"""
        val link = RecordJson.decodeFromString(ListSerializer(SecretaryLink.serializer()), json).single()
        assertFalse(link.accepted)
        assertEquals(15, link.appointmentMinutes)
    }

    @Test
    fun `a secretary's profile needs only a name and phone`() {
        val s = TestData.doctor("s1").copy(specialty = null, hospital = null, licenseNumber = null)
        assertFalse(s.isProfileComplete)
        assertTrue(s.copy(accountType = AccountType.SECRETARY).isProfileComplete)
        assertFalse(s.copy(accountType = AccountType.SECRETARY, phone = null).isProfileComplete)
    }
}
