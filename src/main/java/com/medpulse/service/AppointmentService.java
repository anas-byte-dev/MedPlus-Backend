package com.medpulse.service;

import com.medpulse.dto.AppointmentDtos.AppointmentResponse;
import com.medpulse.dto.AppointmentDtos.BookAppointmentRequest;
import com.medpulse.exception.BadRequestException;
import com.medpulse.exception.ResourceNotFoundException;
import com.medpulse.model.Appointment;
import com.medpulse.model.Doctor;
import com.medpulse.model.Role;
import com.medpulse.model.User;
import com.medpulse.repository.AppointmentRepository;
import com.medpulse.repository.DoctorRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class AppointmentService {

    private static final DateTimeFormatter BOOKING_TIME_FORMATTER = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a");

    private final AppointmentRepository appointmentRepository;
    private final DoctorRepository doctorRepository;
    private final AuthService authService;
    private final SecureRandom random = new SecureRandom();

    @Transactional
    public AppointmentResponse bookAppointment(BookAppointmentRequest request) {
        Doctor doctor = doctorRepository.findById(request.getDoctorId())
                .orElseThrow(() -> new ResourceNotFoundException("Specialist Doctor not found with ID: " + request.getDoctorId()));

        String normalizedSlot = request.getTimeSlot().trim();
        boolean slotTaken = appointmentRepository.existsByDoctorIdAndAppointmentDateAndTimeSlotAndStatusNot(
                doctor.getId(), request.getAppointmentDate(), normalizedSlot, "CANCELLED");
        if (slotTaken) {
            throw new BadRequestException("This time slot (" + normalizedSlot + " on " + request.getAppointmentDate() + ") is already reserved for " + doctor.getName() + ". Please select another slot.");
        }

        User currentUser = authService.getCurrentAuthenticatedUser();
        String patientEmail = request.getPatientEmail() != null && !request.getPatientEmail().isBlank()
                ? request.getPatientEmail().trim().toLowerCase()
                : (currentUser != null ? currentUser.getEmail() : null);

        String reference = generateBookingReference();

        String chiefComplaint = request.getSymptoms();
        if (chiefComplaint == null || chiefComplaint.isBlank()) {
            if (request.getReasonForVisit() != null && !request.getReasonForVisit().isBlank()) {
                chiefComplaint = request.getReasonForVisit().trim();
            } else if (request.getDescription() != null && !request.getDescription().isBlank()) {
                chiefComplaint = request.getDescription().trim();
            }
        }

        Appointment appointment = Appointment.builder()
                .bookingReference(reference)
                .doctorId(doctor.getId())
                .doctorName(doctor.getName())
                .doctorSpecialty(doctor.getSpecialty())
                .doctorQualifications(doctor.getQualifications())
                .doctorDesignation(doctor.getDesignation())
                .hospital(doctor.getHospital())
                .city(doctor.getCity())
                .address(doctor.getAddress())
                .patientName(request.getPatientName().trim())
                .patientPhone(request.getPatientPhone().trim())
                .patientEmail(patientEmail)
                .patientAge(request.getPatientAge())
                .patientGender(request.getPatientGender())
                .appointmentDate(request.getAppointmentDate())
                .timeSlot(normalizedSlot)
                .symptoms(chiefComplaint != null ? chiefComplaint.trim() : null)
                .status("CONFIRMED")
                .consultationFee(doctor.getConsultationFee() != null ? doctor.getConsultationFee() : 500)
                .build();

        Appointment saved = appointmentRepository.save(appointment);
        log.info("Clinical appointment booked: ref={}, doctorId={}", reference, doctor.getId());

        return mapToResponse(saved, Map.of(doctor.getId(), doctor));
    }

    @Transactional(readOnly = true)
    public List<AppointmentResponse> getAppointments(String phone, String email, Long doctorId, String hospital) {
        User currentUser = authService.getCurrentAuthenticatedUser();
        if (currentUser == null) {
            throw new AccessDeniedException("Authentication is required to view appointments.");
        }

        List<Appointment> results;
        Role role = currentUser.getRole();

        if (role == Role.ROLE_PATIENT) {
            // Patients can strictly access only their own appointments
            results = appointmentRepository.findAllByPatientEmailIgnoreCaseOrderByAppointmentDateDesc(currentUser.getEmail());
        } else if (role == Role.ROLE_DOCTOR) {
            if (currentUser.getDoctorId() != null) {
                results = appointmentRepository.findAllByDoctorIdOrderByAppointmentDateDesc(currentUser.getDoctorId());
            } else if (currentUser.getHospital() != null && !currentUser.getHospital().isBlank()) {
                results = appointmentRepository.findAllByHospitalContainingIgnoreCaseOrderByAppointmentDateDesc(currentUser.getHospital());
            } else {
                results = Collections.emptyList();
            }
        } else if (role == Role.ROLE_HOSPITAL) {
            String assignedHospital = currentUser.getHospital();
            if (assignedHospital != null && !assignedHospital.isBlank()) {
                results = appointmentRepository.findAllByHospitalContainingIgnoreCaseOrderByAppointmentDateDesc(assignedHospital.trim());
            } else if (hospital != null && !hospital.isBlank()) {
                results = appointmentRepository.findAllByHospitalContainingIgnoreCaseOrderByAppointmentDateDesc(hospital.trim());
            } else {
                results = Collections.emptyList();
            }
        } else {
            // ROLE_ADMIN or ROLE_TRIAGE_NURSE
            if (doctorId != null) {
                results = appointmentRepository.findAllByDoctorIdOrderByAppointmentDateDesc(doctorId);
            } else if (hospital != null && !hospital.isBlank()) {
                results = appointmentRepository.findAllByHospitalContainingIgnoreCaseOrderByAppointmentDateDesc(hospital.trim());
            } else if (email != null && !email.isBlank()) {
                results = appointmentRepository.findAllByPatientEmailIgnoreCaseOrderByAppointmentDateDesc(email.trim());
            } else if (phone != null && !phone.isBlank()) {
                results = appointmentRepository.findAllByPatientPhoneOrderByAppointmentDateDesc(phone.trim());
            } else {
                results = appointmentRepository.findAllByOrderByAppointmentDateDesc();
            }
        }

        return mapAllToResponse(results);
    }

    @Transactional(readOnly = true)
    public AppointmentResponse getByBookingReference(String ref) {
        Appointment apt = appointmentRepository.findByBookingReference(ref.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Appointment not found with booking reference: " + ref));
        return mapAllToResponse(List.of(apt)).get(0);
    }

    @Transactional
    public AppointmentResponse updateStatus(Long id, String status) {
        User currentUser = authService.getCurrentAuthenticatedUser();
        if (currentUser == null) {
            throw new AccessDeniedException("Authentication required.");
        }

        Appointment apt = appointmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Appointment not found with ID: " + id));

        Role role = currentUser.getRole();
        if (role == Role.ROLE_PATIENT) {
            throw new AccessDeniedException("Patients cannot arbitrarily change appointment status; use cancel endpoint.");
        }
        if (role == Role.ROLE_DOCTOR) {
            boolean matchesDoctor = currentUser.getDoctorId() != null && currentUser.getDoctorId().equals(apt.getDoctorId());
            boolean matchesHospital = currentUser.getHospital() != null && apt.getHospital() != null
                    && apt.getHospital().toLowerCase().contains(currentUser.getHospital().toLowerCase());
            if (!matchesDoctor && !matchesHospital) {
                throw new AccessDeniedException("You can only update appointments for your assigned doctor profile or facility.");
            }
        }
        if (role == Role.ROLE_HOSPITAL) {
            boolean matchesHospital = currentUser.getHospital() != null && apt.getHospital() != null
                    && apt.getHospital().toLowerCase().contains(currentUser.getHospital().toLowerCase());
            if (!matchesHospital) {
                throw new AccessDeniedException("You can only update appointments belonging to your hospital facility.");
            }
        }

        apt.setStatus(status.toUpperCase().trim());
        Appointment saved = appointmentRepository.save(apt);
        return mapAllToResponse(List.of(saved)).get(0);
    }

    @Transactional
    public AppointmentResponse cancelAppointment(Long id) {
        User currentUser = authService.getCurrentAuthenticatedUser();
        if (currentUser == null) {
            throw new AccessDeniedException("Authentication required to cancel an appointment.");
        }

        Appointment apt = appointmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Appointment not found with ID: " + id));

        Role role = currentUser.getRole();
        if (role == Role.ROLE_PATIENT) {
            if (apt.getPatientEmail() == null || !apt.getPatientEmail().equalsIgnoreCase(currentUser.getEmail())) {
                throw new AccessDeniedException("You may only cancel your own appointments.");
            }
        } else if (role == Role.ROLE_DOCTOR) {
            boolean matchesDoctor = currentUser.getDoctorId() != null && currentUser.getDoctorId().equals(apt.getDoctorId());
            boolean matchesHospital = currentUser.getHospital() != null && apt.getHospital() != null
                    && apt.getHospital().toLowerCase().contains(currentUser.getHospital().toLowerCase());
            if (!matchesDoctor && !matchesHospital) {
                throw new AccessDeniedException("You cannot cancel appointments outside your clinic or hospital.");
            }
        } else if (role == Role.ROLE_HOSPITAL) {
            boolean matchesHospital = currentUser.getHospital() != null && apt.getHospital() != null
                    && apt.getHospital().toLowerCase().contains(currentUser.getHospital().toLowerCase());
            if (!matchesHospital) {
                throw new AccessDeniedException("You cannot cancel appointments for another hospital.");
            }
        }

        apt.setStatus("CANCELLED");
        Appointment saved = appointmentRepository.save(apt);
        return mapAllToResponse(List.of(saved)).get(0);
    }

    private String generateBookingReference() {
        return "MED-APT-" + System.currentTimeMillis() + "-" + (1000 + random.nextInt(9000));
    }

    private List<AppointmentResponse> mapAllToResponse(List<Appointment> appointments) {
        if (appointments.isEmpty()) {
            return Collections.emptyList();
        }

        // Batch-load any missing doctor metadata in a single query to avoid N+1 lookups
        Set<Long> missingDoctorIds = appointments.stream()
                .filter(a -> (a.getDoctorQualifications() == null || a.getDoctorDesignation() == null) && a.getDoctorId() != null)
                .map(Appointment::getDoctorId)
                .collect(Collectors.toSet());

        Map<Long, Doctor> doctorCache = missingDoctorIds.isEmpty()
                ? Collections.emptyMap()
                : doctorRepository.findAllById(missingDoctorIds).stream()
                        .collect(Collectors.toMap(Doctor::getId, Function.identity()));

        return appointments.stream()
                .map(a -> mapToResponse(a, doctorCache))
                .toList();
    }

    private AppointmentResponse mapToResponse(Appointment apt, Map<Long, Doctor> doctorCache) {
        String formattedTime = apt.getCreatedAt() != null ? apt.getCreatedAt().format(BOOKING_TIME_FORMATTER) : "Just now";

        String confirmationMsg = String.format(
                "Appointment confirmed with %s at %s (%s) on %s at %s. Please arrive 15 minutes before your consultation.",
                apt.getDoctorName(), apt.getHospital(), apt.getCity(), apt.getAppointmentDate(), apt.getTimeSlot());

        String qualifications = apt.getDoctorQualifications();
        String designation = apt.getDoctorDesignation();
        if ((qualifications == null || designation == null) && apt.getDoctorId() != null) {
            Doctor doc = doctorCache.get(apt.getDoctorId());
            if (doc != null) {
                if (qualifications == null) qualifications = doc.getQualifications();
                if (designation == null) designation = doc.getDesignation();
            }
        }

        return AppointmentResponse.builder()
                .id(apt.getId())
                .bookingReference(apt.getBookingReference())
                .doctorId(apt.getDoctorId())
                .doctorName(apt.getDoctorName())
                .doctorSpecialty(apt.getDoctorSpecialty())
                .doctorQualifications(qualifications)
                .doctorDesignation(designation)
                .hospital(apt.getHospital())
                .city(apt.getCity())
                .address(apt.getAddress())
                .patientName(apt.getPatientName())
                .patientPhone(apt.getPatientPhone())
                .patientEmail(apt.getPatientEmail())
                .patientAge(apt.getPatientAge())
                .patientGender(apt.getPatientGender())
                .appointmentDate(apt.getAppointmentDate())
                .timeSlot(apt.getTimeSlot())
                .symptoms(apt.getSymptoms())
                .reasonForVisit(apt.getSymptoms())
                .description(apt.getSymptoms())
                .status(apt.getStatus())
                .consultationFee(apt.getConsultationFee())
                .formattedBookingTime(formattedTime)
                .confirmationMessage(confirmationMsg)
                .build();
    }
}
