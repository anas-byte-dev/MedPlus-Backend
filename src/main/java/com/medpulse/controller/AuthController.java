package com.medpulse.controller;

import com.medpulse.dto.AuthDtos;
import com.medpulse.model.Role;
import com.medpulse.model.User;
import com.medpulse.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Tag(name = "Authentication", description = "Clinical Portal Authentication, Registration & Profiles")
public class AuthController {

    private final AuthService authService;

    @PostMapping("/login")
    @Operation(summary = "Login to MedPlus Clinical Portal")
    public ResponseEntity<AuthDtos.JwtResponse> login(@Valid @RequestBody AuthDtos.LoginRequest request) {
        return ResponseEntity.ok(authService.login(request));
    }

    @PostMapping("/register")
    @Operation(summary = "Register a Patient, Doctor (individual or hospital-linked), or Hospital account")
    public ResponseEntity<AuthDtos.UserDto> register(@Valid @RequestBody AuthDtos.RegisterRequest request) {
        return ResponseEntity.ok(authService.register(request));
    }

    @PostMapping("/admin/users")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Admin creates any role account (Admin, Hospital, Doctor, Patient, Nurse)")
    public ResponseEntity<AuthDtos.UserDto> adminCreateUser(@Valid @RequestBody AuthDtos.RegisterRequest request) {
        return ResponseEntity.ok(authService.adminCreateUser(request));
    }

    @PostMapping("/hospital/doctors")
    @PreAuthorize("hasAnyRole('HOSPITAL', 'ADMIN')")
    @Operation(summary = "Hospital or Admin onboards a specialist doctor with an active login account")
    public ResponseEntity<AuthDtos.ProfileResponse> hospitalCreateDoctor(@Valid @RequestBody AuthDtos.RegisterRequest request) {
        return ResponseEntity.ok(authService.hospitalCreateDoctorAccount(request));
    }

    @GetMapping("/profile")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Get current authenticated user and linked doctor profile")
    public ResponseEntity<AuthDtos.ProfileResponse> getMyProfile() {
        return ResponseEntity.ok(authService.getMyProfile());
    }

    @PatchMapping("/profile")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Update current user contact details and linked doctor schedule/fee")
    public ResponseEntity<AuthDtos.ProfileResponse> updateMyProfile(@RequestBody AuthDtos.UpdateProfileRequest request) {
        return ResponseEntity.ok(authService.updateMyProfile(request));
    }

    @GetMapping("/me")
    @Operation(summary = "Get current authenticated clinical user")
    public ResponseEntity<AuthDtos.UserDto> getCurrentUser() {
        User user = authService.getCurrentAuthenticatedUser();
        if (user == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(AuthDtos.UserDto.builder()
                .id(user.getId())
                .email(user.getEmail())
                .fullName(user.getFullName())
                .role(user.getRole().name())
                .phone(user.getPhone())
                .medicalLicense(user.getMedicalLicense())
                .departmentName(user.getDepartmentName())
                .hospital(user.getHospital())
                .doctorId(user.getDoctorId())
                .build());
    }

    @GetMapping("/users")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "List all registered accounts in DBMS (Admin only)")
    public ResponseEntity<List<AuthDtos.UserDto>> getAllUsers() {
        return ResponseEntity.ok(authService.getAllUsers());
    }

    @DeleteMapping("/users/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Remove a user account (Admin only)")
    public ResponseEntity<Void> adminDeleteUser(@PathVariable java.util.UUID id) {
        authService.adminDeleteUser(id);
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/admin/users/{id}/role")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Update a user's role (Admin only)")
    public ResponseEntity<AuthDtos.UserDto> adminUpdateRole(
            @PathVariable java.util.UUID id,
            @RequestBody java.util.Map<String, String> body
    ) {
        Role newRole = Role.valueOf(body.get("role").trim().toUpperCase());
        return ResponseEntity.ok(authService.adminUpdateUserRole(id, newRole));
    }

    @PatchMapping("/admin/users/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Update user profile details, role, or reset password (Admin only)")
    public ResponseEntity<AuthDtos.UserDto> adminUpdateUser(
            @PathVariable java.util.UUID id,
            @RequestBody AuthDtos.AdminUpdateUserRequest request
    ) {
        return ResponseEntity.ok(authService.adminUpdateUser(id, request));
    }

    @DeleteMapping("/admin/hospitals")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Remove a hospital facility and remove/unlink its doctors (Admin only)")
    public ResponseEntity<java.util.Map<String, Object>> adminRemoveHospital(
            @RequestParam String hospital,
            @RequestParam(defaultValue = "false") boolean removeDoctors
    ) {
        return ResponseEntity.ok(authService.adminRemoveHospital(hospital, removeDoctors));
    }
}
