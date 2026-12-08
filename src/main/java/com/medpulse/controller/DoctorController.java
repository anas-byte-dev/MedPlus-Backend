package com.medpulse.controller;

import com.medpulse.model.Doctor;
import com.medpulse.service.DoctorService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/doctors")
@RequiredArgsConstructor
@Tag(name = "Doctor Specialists", description = "Specialist physician directory and medical appointments")
public class DoctorController {

    private final DoctorService doctorService;

    @GetMapping
    @Operation(summary = "Search specialist doctors by city, hospital, specialty, or keywords")
    public ResponseEntity<List<Doctor>> getDoctors(
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String hospital,
            @RequestParam(required = false) String specialty,
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String q
    ) {
        String effectiveQuery = (query != null && !query.isBlank()) ? query : q;
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(60, TimeUnit.SECONDS).cachePublic())
                .body(doctorService.getDoctors(city, hospital, specialty, effectiveQuery));
    }

    @GetMapping("/bootstrap")
    @Operation(summary = "Fetch full doctor directory and filter metadata in a single cached call")
    public ResponseEntity<Map<String, Object>> getBootstrap() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(60, TimeUnit.SECONDS).cachePublic())
                .body(doctorService.getDirectoryBootstrap());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get specialist doctor profile by ID")
    public ResponseEntity<Doctor> getDoctorById(@PathVariable Long id) {
        return ResponseEntity.ok(doctorService.getDoctorById(id));
    }

    @GetMapping("/cities")
    @Operation(summary = "Get list of available cities with top specialists")
    public ResponseEntity<List<String>> getCities() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(300, TimeUnit.SECONDS).cachePublic())
                .body(doctorService.getCities());
    }

    @GetMapping("/hospitals")
    @Operation(summary = "Get list of hospitals")
    public ResponseEntity<List<String>> getHospitals() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(300, TimeUnit.SECONDS).cachePublic())
                .body(doctorService.getHospitals());
    }

    @GetMapping("/specialties")
    @Operation(summary = "Get list of medical specialties")
    public ResponseEntity<List<String>> getSpecialties() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(300, TimeUnit.SECONDS).cachePublic())
                .body(doctorService.getSpecialties());
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('HOSPITAL', 'ADMIN')")
    @Operation(summary = "Register or onboard a new specialist doctor (Hospital / Admin)")
    public ResponseEntity<Doctor> createDoctor(@Valid @RequestBody Doctor doctor) {
        return ResponseEntity.ok(doctorService.createDoctor(doctor));
    }

    @PatchMapping("/{id}")
    @PreAuthorize("hasAnyRole('HOSPITAL', 'ADMIN')")
    @Operation(summary = "Update a specialist doctor profile (scoped to hospital or Admin)")
    public ResponseEntity<Doctor> updateDoctor(@PathVariable Long id, @RequestBody Doctor updates) {
        return ResponseEntity.ok(doctorService.updateDoctorAuthorized(id, updates));
    }

    @PatchMapping("/{id}/verify")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Verify or unverify a specialist doctor (Admin only)")
    public ResponseEntity<Doctor> setDoctorVerified(
            @PathVariable Long id,
            @RequestBody Map<String, Boolean> body
    ) {
        boolean verified = Boolean.TRUE.equals(body.get("verified"));
        return ResponseEntity.ok(doctorService.setDoctorVerified(id, verified));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('HOSPITAL', 'ADMIN')")
    @Operation(summary = "Remove a specialist doctor from directory (own Hospital or Admin)")
    public ResponseEntity<Void> deleteDoctor(@PathVariable Long id) {
        doctorService.deleteDoctor(id);
        return ResponseEntity.noContent().build();
    }
}
