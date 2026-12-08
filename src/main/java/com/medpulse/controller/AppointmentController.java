package com.medpulse.controller;

import com.medpulse.dto.AppointmentDtos.AppointmentResponse;
import com.medpulse.dto.AppointmentDtos.AvailabilityResponse;
import com.medpulse.dto.AppointmentDtos.BookAppointmentRequest;
import com.medpulse.dto.AppointmentDtos.CancelByRefRequest;
import com.medpulse.dto.AppointmentDtos.UpdateStatusRequest;
import com.medpulse.service.AppointmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/appointments")
@RequiredArgsConstructor
@Tag(name = "Appointments", description = "Clinical consultations, live availability, and appointment booking")
public class AppointmentController {

    private final AppointmentService appointmentService;

    @GetMapping("/availability")
    @Operation(summary = "Get real-time OPD slot availability for a doctor on a given date")
    public ResponseEntity<AvailabilityResponse> getAvailability(
            @RequestParam Long doctorId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(appointmentService.getDoctorAvailability(doctorId, date));
    }

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Atomically book a consultation appointment slot with a specialist doctor (sign-in required)")
    public ResponseEntity<AppointmentResponse> bookAppointment(@Valid @RequestBody BookAppointmentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(appointmentService.bookAppointment(request));
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "List consultations scoped to the authenticated user's role")
    public ResponseEntity<List<AppointmentResponse>> getAllAppointments(
            @RequestParam(required = false) String phone,
            @RequestParam(required = false) String email,
            @RequestParam(required = false) Long doctorId,
            @RequestParam(required = false) String hospital
    ) {
        return ResponseEntity.ok(appointmentService.getAppointments(phone, email, doctorId, hospital));
    }

    @GetMapping("/ref/{bookingRef}")
    @Operation(summary = "Lookup appointment details by booking reference code")
    public ResponseEntity<AppointmentResponse> getByBookingReference(@PathVariable String bookingRef) {
        return ResponseEntity.ok(appointmentService.getByBookingReference(bookingRef));
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('DOCTOR', 'HOSPITAL', 'ADMIN')")
    @Operation(summary = "Update consultation appointment status (Doctor / Hospital / Admin)")
    public ResponseEntity<AppointmentResponse> updateStatus(
            @PathVariable Long id,
            @Valid @RequestBody UpdateStatusRequest request
    ) {
        return ResponseEntity.ok(appointmentService.updateStatus(id, request.getStatus()));
    }

    @PatchMapping("/{id}/cancel")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Cancel a consultation appointment and release the slot")
    public ResponseEntity<AppointmentResponse> cancelAppointment(@PathVariable Long id) {
        return ResponseEntity.ok(appointmentService.cancelAppointment(id));
    }

    @PatchMapping("/ref/{bookingRef}/cancel")
    @Operation(summary = "Cancel a booking by reference after verifying registered phone number, releasing the slot")
    public ResponseEntity<AppointmentResponse> cancelByReference(
            @PathVariable String bookingRef,
            @Valid @RequestBody CancelByRefRequest request
    ) {
        return ResponseEntity.ok(appointmentService.cancelAppointmentByReference(bookingRef, request.getPatientPhone()));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('DOCTOR', 'ADMIN')")
    @Operation(summary = "Remove an appointment record (own Doctor OPD queue or Admin)")
    public ResponseEntity<Void> deleteAppointment(@PathVariable Long id) {
        appointmentService.deleteAppointmentByAdmin(id);
        return ResponseEntity.noContent().build();
    }
}
