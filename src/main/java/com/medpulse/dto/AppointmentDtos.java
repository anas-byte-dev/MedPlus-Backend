package com.medpulse.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.List;

public class AppointmentDtos {

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class BookAppointmentRequest {
        @NotNull(message = "Doctor ID is required")
        private Long doctorId;

        @NotBlank(message = "Patient name is required")
        private String patientName;

        @NotBlank(message = "Contact phone number is required")
        private String patientPhone;

        private String patientEmail;
        private Integer patientAge;
        private String patientGender;

        @NotNull(message = "Appointment date is required")
        private LocalDate appointmentDate;

        @NotBlank(message = "Time slot is required")
        private String timeSlot;

        private String symptoms;
        private String reasonForVisit;
        private String description;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AppointmentResponse {
        private Long id;
        private String bookingReference;
        private Long doctorId;
        private String doctorName;
        private String doctorSpecialty;
        private String doctorQualifications;
        private String doctorDesignation;
        private String hospital;
        private String city;
        private String address;
        private String patientName;
        private String patientPhone;
        private String patientEmail;
        private Integer patientAge;
        private String patientGender;
        private LocalDate appointmentDate;
        private String timeSlot;
        private String symptoms;
        private String reasonForVisit;
        private String description;
        private String status;
        private Integer consultationFee;
        private String formattedBookingTime;
        private String confirmationMessage;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UpdateStatusRequest {
        @NotBlank(message = "Status is required")
        @Pattern(regexp = "^(?i)(CONFIRMED|CANCELLED|COMPLETED|PENDING)$", message = "Status must be CONFIRMED, CANCELLED, COMPLETED, or PENDING")
        private String status;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CancelByRefRequest {
        @NotBlank(message = "Registered mobile phone number is required to cancel")
        private String patientPhone;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class SlotStatusDto {
        private String time;
        private boolean available;
        private String reason; // AVAILABLE, BOOKED, PAST_TIME, DOCTOR_OFF_DAY
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class AvailabilityResponse {
        private Long doctorId;
        private String doctorName;
        private LocalDate date;
        private String timezone;
        private String availableDays;
        private String availableTimeSlots;
        private int slotDurationMinutes;
        private boolean doctorAvailableOnDate;
        private List<SlotStatusDto> slots;
    }
}
