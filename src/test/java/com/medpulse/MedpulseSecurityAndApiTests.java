package com.medpulse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.medpulse.security.JwtUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class MedpulseSecurityAndApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtUtils jwtUtils;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String loginAndGetToken(String email, String password) throws Exception {
        String body = objectMapper.writeValueAsString(
                java.util.Map.of("email", email, "password", password));
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("token").asText();
    }

    @Test
    void forgedUnsignedSupabaseTokenMustBeRejected() throws Exception {
        String header = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String payload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"iss\":\"https://fake.supabase.co/auth/v1\",\"email\":\"admin@medplus.com\",\"exp\":4999999999}".getBytes(StandardCharsets.UTF_8));
        String forgedToken = header + "." + payload + ".";

        assertFalse(jwtUtils.validateJwtToken(forgedToken), "Unsigned forged Supabase JWT must be rejected");

        mockMvc.perform(get("/api/auth/users")
                        .header("Authorization", "Bearer " + forgedToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void healthEndpointShouldNotExposeDbCredentialsOrUrl() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.database").value("CONNECTED"))
                .andExpect(jsonPath("$.dbUrl").doesNotExist())
                .andExpect(jsonPath("$.dbUser").doesNotExist());
    }

    @Test
    void publicRegistrationMustAlwaysAssignPatientRole() throws Exception {
        String payload = objectMapper.writeValueAsString(java.util.Map.of(
                "fullName", "Test Escalation User",
                "email", "escalation-test@medplus.com",
                "password", "password123",
                "role", "ROLE_ADMIN",
                "phone", "+919999999999"
        ));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ROLE_PATIENT"));
    }

    @Test
    void usersListRequiresAdminRole() throws Exception {
        String patientToken = loginAndGetToken("patient@medplus.com", "password123");
        mockMvc.perform(get("/api/auth/users")
                        .header("Authorization", "Bearer " + patientToken))
                .andExpect(status().isForbidden());

        String adminToken = loginAndGetToken("admin@medplus.com", "password123");
        mockMvc.perform(get("/api/auth/users")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThan(0))));
    }

    @Test
    void invalidLoginReturns401Unauthorized() throws Exception {
        String badCreds = objectMapper.writeValueAsString(java.util.Map.of(
                "email", "admin@medplus.com",
                "password", "wrong-password"
        ));
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badCreds))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void doctorAndHospitalCanRegisterLoginAndUpdateProfileDetails() throws Exception {
        // 1. Individual Doctor registration -> auto-creates Doctor directory profile + login
        String docPayload = objectMapper.writeValueAsString(java.util.Map.ofEntries(
                java.util.Map.entry("fullName", "Dr. Kavita Singh"),
                java.util.Map.entry("email", "kavita.doctor@medplus.com"),
                java.util.Map.entry("password", "password123"),
                java.util.Map.entry("role", "ROLE_DOCTOR"),
                java.util.Map.entry("phone", "+91 72569 96846"),
                java.util.Map.entry("specialty", "Dermatology"),
                java.util.Map.entry("city", "Patna"),
                java.util.Map.entry("qualifications", "MBBS, MD Dermatology"),
                java.util.Map.entry("consultationFee", 750),
                java.util.Map.entry("availableDays", "Mon - Fri"),
                java.util.Map.entry("availableTimeSlots", "10:00 AM - 01:00 PM")
        ));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(docPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ROLE_DOCTOR"))
                .andExpect(jsonPath("$.doctorId").isNumber());

        String docToken = loginAndGetToken("kavita.doctor@medplus.com", "password123");

        // Doctor can update fee & OPD schedule via /api/auth/profile
        String patchBody = objectMapper.writeValueAsString(java.util.Map.of(
                "consultationFee", 850,
                "availableTimeSlots", "11:00 AM - 02:00 PM"
        ));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/auth/profile")
                        .header("Authorization", "Bearer " + docToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(patchBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.doctor.consultationFee").value(850));

        // 2. Hospital registration -> login -> connect a new doctor with login credentials
        String hospPayload = objectMapper.writeValueAsString(java.util.Map.of(
                "fullName", "City Care Admin",
                "email", "citycare.hosp@medplus.com",
                "password", "password123",
                "role", "ROLE_HOSPITAL",
                "hospital", "City Care Hospital",
                "city", "Patna",
                "medicalLicense", "HOSP-PAT-992"
        ));
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(hospPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ROLE_HOSPITAL"))
                .andExpect(jsonPath("$.hospital").value("City Care Hospital"));

        String hospToken = loginAndGetToken("citycare.hosp@medplus.com", "password123");

        String connectedDoctorPayload = objectMapper.writeValueAsString(java.util.Map.of(
                "fullName", "Dr. Rajesh Verma",
                "email", "rajesh.citycare@medplus.com",
                "password", "password123",
                "specialty", "Cardiology",
                "city", "Patna",
                "consultationFee", 900
        ));
        mockMvc.perform(post("/api/auth/hospital/doctors")
                        .header("Authorization", "Bearer " + hospToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(connectedDoctorPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("ROLE_DOCTOR"))
                .andExpect(jsonPath("$.doctor.hospital").value("City Care Hospital"));

        loginAndGetToken("rajesh.citycare@medplus.com", "password123");
    }

    @Test
    void adminCanVerifyAndRemoveDoctorsUsersAndAppointments() throws Exception {
        String patientToken = loginAndGetToken("patient@medplus.com", "password123");
        String adminToken = loginAndGetToken("admin@medplus.com", "password123");

        // Create a disposable doctor & user via admin endpoint
        String createBody = objectMapper.writeValueAsString(java.util.Map.of(
                "fullName", "Dr. Temp Removal",
                "email", "temp.remove@medplus.com",
                "password", "password123",
                "role", "ROLE_DOCTOR",
                "specialty", "ENT",
                "city", "Patna"
        ));
        MvcResult createdRes = mockMvc.perform(post("/api/auth/admin/users")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode created = objectMapper.readTree(createdRes.getResponse().getContentAsString());
        String userId = created.get("id").asText();
        long doctorId = created.get("doctorId").asLong();

        // Patient is forbidden from admin deletion/verification endpoints
        mockMvc.perform(delete("/api/doctors/" + doctorId)
                        .header("Authorization", "Bearer " + patientToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/auth/users/" + userId)
                        .header("Authorization", "Bearer " + patientToken))
                .andExpect(status().isForbidden());

        // Admin can toggle doctor verification & remove doctor + user
        mockMvc.perform(patch("/api/doctors/" + doctorId + "/verify")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"verified\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(false));

        mockMvc.perform(delete("/api/doctors/" + doctorId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/auth/users/" + userId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());
    }

    @Test
    void doctorsBootstrapAndKeywordSearchWithQParamWork() throws Exception {
        mockMvc.perform(get("/api/doctors/bootstrap"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.doctors", hasSize(greaterThanOrEqualTo(41))))
                .andExpect(jsonPath("$.cities", hasItem("Muzaffarpur")))
                .andExpect(jsonPath("$.cityCounts.Muzaffarpur").value(greaterThanOrEqualTo(10)));

        mockMvc.perform(get("/api/doctors").param("q", "Navneet"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(1))))
                .andExpect(jsonPath("$[0].name", containsString("Navneet")));
    }

    @Test
    void bookingPreventsDuplicateSlotAndEnforcesPatientOwnership() throws Exception {
        LocalDate nextMonday = LocalDate.now().with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY));
        String futureDate = nextMonday.toString();
        String bookingPayload = objectMapper.writeValueAsString(java.util.Map.of(
                "doctorId", 1,
                "patientName", "Rameshwar Sharma",
                "patientPhone", "+91 98350 21984",
                "patientEmail", "patient@medplus.com",
                "appointmentDate", futureDate,
                "timeSlot", "11:30 AM",
                "symptoms", "Routine follow-up check"
        ));

        String ownerToken = loginAndGetToken("patient@medplus.com", "password123");

        // Unauthenticated booking must be rejected with 401
        mockMvc.perform(post("/api/appointments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingPayload))
                .andExpect(status().isUnauthorized());

        MvcResult createResult = mockMvc.perform(post("/api/appointments")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.bookingReference").isNotEmpty())
                .andReturn();

        JsonNode created = objectMapper.readTree(createResult.getResponse().getContentAsString());
        long aptId = created.get("id").asLong();
        String bookingRef = created.get("bookingReference").asText();

        // Duplicate slot reservation must return HTTP 409 Conflict
        mockMvc.perform(post("/api/appointments")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingPayload))
                .andExpect(status().isConflict());

        // Booking reference lookup works (masks PII for unauthenticated requests)
        mockMvc.perform(get("/api/appointments/ref/" + bookingRef))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingReference").value(bookingRef));

        // Another patient cannot cancel someone else's appointment
        String otherPatientPayload = objectMapper.writeValueAsString(java.util.Map.of(
                "fullName", "Other Patient",
                "email", "other-patient@medplus.com",
                "password", "password123"
        ));
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(otherPatientPayload))
                .andExpect(status().isOk());
        String otherToken = loginAndGetToken("other-patient@medplus.com", "password123");

        mockMvc.perform(patch("/api/appointments/" + aptId + "/cancel")
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isForbidden());

        // Owner patient can view and cancel their own appointment
        mockMvc.perform(get("/api/appointments")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].bookingReference", hasItem(bookingRef)));

        mockMvc.perform(patch("/api/appointments/" + aptId + "/cancel")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    @Test
    void agentConfigDoesNotExposeKeyAndChatIncludesSafetyNotice() throws Exception {
        mockMvc.perform(get("/api/agent/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maskedKey").doesNotExist())
                .andExpect(jsonPath("$.lastError").doesNotExist());

        String chatBody = objectMapper.writeValueAsString(java.util.Map.of(
                "message", "I have a mild headache since morning."
        ));
        mockMvc.perform(post("/api/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(chatBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reply", containsString("not a medical diagnosis")));
    }

    @Test
    void failedLoginDoesNotPolluteUsersTableAndSecurityHeadersAreSet() throws Exception {
        String ghostLogin = objectMapper.writeValueAsString(java.util.Map.of(
                "email", "nonexistent-probe@medplus-test.in",
                "password", "wrongpass123"
        ));
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ghostLogin))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "SAMEORIGIN"));

        String adminToken = loginAndGetToken("admin@medplus.com", "password123");
        mockMvc.perform(get("/api/auth/users")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].email", not(hasItem("nonexistent-probe@medplus-test.in"))));
    }

    @Test
    void adminCanBlockAndUnblockUsersAndLoginTracksLastLogin() throws Exception {
        String tempEmail = "blockable.user@medplus.com";
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of(
                                "fullName", "Block Test User",
                                "email", tempEmail,
                                "password", "password123"
                        ))))
                .andExpect(status().isOk());

        String userToken = loginAndGetToken(tempEmail, "password123");
        String adminToken = loginAndGetToken("admin@medplus.com", "password123");

        MvcResult usersRes = mockMvc.perform(get("/api/auth/users")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode arr = objectMapper.readTree(usersRes.getResponse().getContentAsString());
        String targetId = null;
        boolean hasLastLogin = false;
        for (JsonNode n : arr) {
            if (tempEmail.equals(n.get("email").asText())) {
                targetId = n.get("id").asText();
                hasLastLogin = !n.path("lastLoginAt").isNull();
                break;
            }
        }
        org.junit.jupiter.api.Assertions.assertNotNull(targetId);
        org.junit.jupiter.api.Assertions.assertTrue(hasLastLogin, "lastLoginAt should be populated after login");

        // Admin blocks user
        mockMvc.perform(patch("/api/auth/admin/users/" + targetId + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"blocked\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(true));

        // Blocked user login rejected (403) and prior token rejected (401)
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of(
                                "email", tempEmail,
                                "password", "password123"
                        ))))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/auth/profile")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isUnauthorized());

        // Admin unblocks user -> login works again
        mockMvc.perform(patch("/api/auth/admin/users/" + targetId + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"blocked\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(false));

        String restoredToken = loginAndGetToken(tempEmail, "password123");
        mockMvc.perform(get("/api/auth/profile")
                        .header("Authorization", "Bearer " + restoredToken))
                .andExpect(status().isOk());
    }

    @Test
    void profilePhotoAcceptsValidRasterAndRejectsSvgScript() throws Exception {
        String patientToken = loginAndGetToken("patient@medplus.com", "password123");
        String validPng = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";
        mockMvc.perform(patch("/api/auth/profile")
                        .header("Authorization", "Bearer " + patientToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("avatarUrl", validPng))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.avatarUrl").value(validPng));

        mockMvc.perform(patch("/api/auth/profile")
                        .header("Authorization", "Bearer " + patientToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("avatarUrl", "data:image/svg+xml;base64,PHN2Zy8+"))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/auth/profile")
                        .header("Authorization", "Bearer " + patientToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("avatarUrl", ""))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.avatarUrl").doesNotExist());
    }
}
