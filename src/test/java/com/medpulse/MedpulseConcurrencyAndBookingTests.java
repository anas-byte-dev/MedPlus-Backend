package com.medpulse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.medpulse.repository.AppointmentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class MedpulseConcurrencyAndBookingTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AppointmentRepository appointmentRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String loginPatient() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "email", "patient@medplus.com",
                "password", "password123"
        ));
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("token").asText();
    }

    @Test
    void concurrentBookingsForSameDoctorSlotAllowStrictlyOneSuccessAndReturn409ForOthers() throws Exception {
        LocalDate targetMonday = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(2);
        String targetSlot = "12:00 PM";
        int threadCount = 10;
        String token = loginPatient();

        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CountDownLatch readyLatch = new CountDownLatch(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        for (int i = 0; i < threadCount; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                String payload = objectMapper.writeValueAsString(Map.of(
                        "doctorId", 1,
                        "patientName", "Concurrent Patient " + idx,
                        "patientPhone", "+91 98000 000" + String.format("%02d", idx),
                        "patientEmail", "concurrent" + idx + "@medplus.com",
                        "appointmentDate", targetMonday.toString(),
                        "timeSlot", targetSlot,
                        "symptoms", "Concurrency test booking"
                ));
                readyLatch.countDown();
                startLatch.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/appointments")
                                .header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(payload))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            }));
        }

        assertTrue(readyLatch.await(10, TimeUnit.SECONDS));
        startLatch.countDown();

        int createdCount = 0;
        int conflictCount = 0;
        for (Future<Integer> f : futures) {
            int status = f.get(15, TimeUnit.SECONDS);
            if (status == 201) createdCount++;
            else if (status == 409) conflictCount++;
            else fail("Unexpected HTTP status during concurrent booking: " + status);
        }
        pool.shutdown();

        assertEquals(1, createdCount, "Strictly 1 concurrent request must succeed with 201 Created");
        assertEquals(threadCount - 1, conflictCount, "All competing requests must fail with 409 Conflict");

        long activeMatches = appointmentRepository
                .findAllByDoctorIdAndAppointmentDateAndStatusNot(1L, targetMonday, "CANCELLED")
                .stream()
                .filter(a -> targetSlot.equalsIgnoreCase(a.getTimeSlot()))
                .count();
        assertEquals(1L, activeMatches, "Database must hold strictly 1 active booking for the contested slot");
    }

    @Test
    void differentDoctorsCanBeBookedAtSameDateAndTimeSlot() throws Exception {
        LocalDate targetWednesday = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.WEDNESDAY)).plusWeeks(2);
        String sharedSlot = "11:00 AM";
        String token = loginPatient();

        String payloadDoc1 = objectMapper.writeValueAsString(Map.of(
                "doctorId", 1,
                "patientName", "Patient One",
                "patientPhone", "+91 98111 11111",
                "appointmentDate", targetWednesday.toString(),
                "timeSlot", sharedSlot
        ));
        String payloadDoc2 = objectMapper.writeValueAsString(Map.of(
                "doctorId", 2,
                "patientName", "Patient Two",
                "patientPhone", "+91 98222 22222",
                "appointmentDate", targetWednesday.toString(),
                "timeSlot", sharedSlot
        ));

        mockMvc.perform(post("/api/appointments").header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(payloadDoc1))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/appointments").header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(payloadDoc2))
                .andExpect(status().isCreated());
    }

    @Test
    void availabilityReflectsBookingsAndCancelReleasesSlotForRebooking() throws Exception {
        LocalDate targetFriday = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.FRIDAY)).plusWeeks(2);
        String slot = "01:00 PM";
        String token = loginPatient();

        // Initially available
        mockMvc.perform(get("/api/appointments/availability")
                        .param("doctorId", "1")
                        .param("date", targetFriday.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.doctorAvailableOnDate").value(true))
                .andExpect(jsonPath("$.slots[?(@.time == '" + slot + "')].available", hasItem(true)));

        // Book the slot
        String payload = objectMapper.writeValueAsString(Map.of(
                "doctorId", 1,
                "patientName", "Rameshwar Sharma",
                "patientPhone", "+91 98350 21984",
                "patientEmail", "patient@medplus.com",
                "appointmentDate", targetFriday.toString(),
                "timeSlot", slot
        ));
        MvcResult bookedRes = mockMvc.perform(post("/api/appointments")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn();
        long aptId = objectMapper.readTree(bookedRes.getResponse().getContentAsString()).get("id").asLong();

        // Now marked BOOKED in availability
        mockMvc.perform(get("/api/appointments/availability")
                        .param("doctorId", "1")
                        .param("date", targetFriday.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slots[?(@.time == '" + slot + "')].available", hasItem(false)))
                .andExpect(jsonPath("$.slots[?(@.time == '" + slot + "')].reason", hasItem("BOOKED")));

        // Cancel booking -> releases slot
        mockMvc.perform(patch("/api/appointments/" + aptId + "/cancel")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        // Available again & rebookable
        mockMvc.perform(get("/api/appointments/availability")
                        .param("doctorId", "1")
                        .param("date", targetFriday.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slots[?(@.time == '" + slot + "')].available", hasItem(true)));

        mockMvc.perform(post("/api/appointments")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated());
    }

    @Test
    void rejectsPastDateAndDoctorOffDayBookings() throws Exception {
        String token = loginPatient();
        LocalDate yesterday = LocalDate.now().minusDays(1);
        String pastPayload = objectMapper.writeValueAsString(Map.of(
                "doctorId", 1,
                "patientName", "Past Date Patient",
                "patientPhone", "+91 98000 12345",
                "appointmentDate", yesterday.toString(),
                "timeSlot", "10:00 AM"
        ));
        mockMvc.perform(post("/api/appointments").header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(pastPayload))
                .andExpect(status().isBadRequest());

        // Doctor 1 ("Mon - Sat") is off on Sunday
        LocalDate nextSunday = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.SUNDAY));
        mockMvc.perform(get("/api/appointments/availability")
                        .param("doctorId", "1")
                        .param("date", nextSunday.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.doctorAvailableOnDate").value(false));

        String sundayPayload = objectMapper.writeValueAsString(Map.of(
                "doctorId", 1,
                "patientName", "Sunday Patient",
                "patientPhone", "+91 98000 54321",
                "appointmentDate", nextSunday.toString(),
                "timeSlot", "10:00 AM"
        ));
        mockMvc.perform(post("/api/appointments").header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(sundayPayload))
                .andExpect(status().isBadRequest());
    }

    @Test
    void guestCanCancelByReferenceWithPhoneAndReopenSlot() throws Exception {
        String token = loginPatient();
        LocalDate targetSaturday = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.SATURDAY)).plusWeeks(2);
        String slot = "10:30 AM";

        String guestPayload = objectMapper.writeValueAsString(Map.of(
                "doctorId", 1,
                "patientName", "Walk-In Guest",
                "patientPhone", "+91 72569 96846",
                "appointmentDate", targetSaturday.toString(),
                "timeSlot", slot
        ));

        MvcResult bookedRes = mockMvc.perform(post("/api/appointments")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(guestPayload))
                .andExpect(status().isCreated())
                .andReturn();
        String bookingRef = objectMapper.readTree(bookedRes.getResponse().getContentAsString()).get("bookingReference").asText();

        // Wrong phone is rejected with 403
        mockMvc.perform(patch("/api/appointments/ref/" + bookingRef + "/cancel")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("patientPhone", "9999999999"))))
                .andExpect(status().isForbidden());

        // Registered phone succeeds (even formatted differently) and re-opens the slot
        mockMvc.perform(patch("/api/appointments/ref/" + bookingRef + "/cancel")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("patientPhone", "7256996846"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        mockMvc.perform(get("/api/appointments/availability")
                        .param("doctorId", "1")
                        .param("date", targetSaturday.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slots[?(@.time == '" + slot + "')].available", hasItem(true)));
    }
}
