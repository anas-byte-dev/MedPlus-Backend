package com.medpulse.dto;

import com.medpulse.model.Doctor;
import com.medpulse.model.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.time.LocalDateTime;

public class AuthDtos {

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LoginRequest {
        @NotBlank(message = "Email is required")
        @Email(message = "Invalid email format")
        private String email;

        @NotBlank(message = "Password is required")
        private String password;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RegisterRequest {
        @NotBlank(message = "Full name is required")
        private String fullName;

        @NotBlank(message = "Email is required")
        @Email(message = "Invalid email format")
        private String email;

        @NotBlank(message = "Password is required")
        @Size(min = 6, message = "Password must be at least 6 characters")
        private String password;

        private Role role; // DOCTOR, TRIAGE_NURSE, PATIENT, HOSPITAL, ADMIN

        private String phone;

        private String medicalLicense;

        private String departmentName;

        private String hospital;

        private Long doctorId;

        // Optional onboarding metadata for ROLE_DOCTOR & ROLE_HOSPITAL
        private String country;
        private String state;
        private String city;
        private String address;
        private String specialty;
        private String qualifications;
        private String designation;
        private Integer experienceYears;
        private Integer consultationFee;
        private String availableDays;
        private String availableTimeSlots;
        private String avatarUrl;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UpdateProfileRequest {
        private String fullName;
        private String phone;
        private String hospital;
        private String departmentName;
        private String medicalLicense;
        private String country;
        private String state;
        private String city;
        private String address;
        private String specialty;
        private String qualifications;
        private String designation;
        private Integer experienceYears;
        private Integer consultationFee;
        private String availableDays;
        private String availableTimeSlots;
        private String avatarUrl;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AdminUpdateUserRequest {
        private String fullName;
        private String email;
        private String phone;
        private Role role;
        private String hospital;
        private String departmentName;
        private String medicalLicense;
        private String newPassword;
        private Boolean blocked;
        private String avatarUrl;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ProfileResponse {
        private UserDto user;
        private Doctor doctor;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class JwtResponse {
        private String token;
        @Builder.Default
        private String type = "Bearer";
        private java.util.UUID id;
        private String email;
        private String fullName;
        private String role;
        private String phone;
        private String medicalLicense;
        private String departmentName;
        private String hospital;
        private Long doctorId;
        private String avatarUrl;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class UserDto {
        private java.util.UUID id;
        private String email;
        private String fullName;
        private String role;
        private String phone;
        private String medicalLicense;
        private String departmentName;
        private String hospital;
        private Long doctorId;
        private String avatarUrl;
        private boolean blocked;
        private LocalDateTime createdAt;
        private LocalDateTime lastLoginAt;
    }
}
