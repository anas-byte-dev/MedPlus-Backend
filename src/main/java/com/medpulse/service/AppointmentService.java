package com.medpulse.service;

import com.medpulse.dto.AppointmentDtos.AppointmentResponse;
import com.medpulse.dto.AppointmentDtos.AvailabilityResponse;
import com.medpulse.dto.AppointmentDtos.BookAppointmentRequest;
import com.medpulse.dto.AppointmentDtos.SlotStatusDto;
import com.medpulse.exception.BadRequestException;
import com.medpulse.exception.ConflictException;
import com.medpulse.exception.ResourceNotFoundException;
import com.medpulse.model.Appointment;
import com.medpulse.model.Doctor;
import com.medpulse.model.Role;
import com.medpulse.model.User;
import com.medpulse.repository.AppointmentRepository;
import com.medpulse.repository.DoctorRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class AppointmentService {

    public static final ZoneId CLINIC_ZONE = ZoneId.of("Asia/Kolkata");
    private static final int SLOT_DURATION_MINUTES = 30;
    private static final DateTimeFormatter BOOKING_TIME_FORMATTER = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a");

    private final AppointmentRepository appointmentRepository;
    private final DoctorRepository doctorRepository;
    private final AuthService authService;
    private final SecureRandom random = new SecureRandom();

    @Transactional(readOnly = true)
    public AvailabilityResponse getDoctorAvailability(Long doctorId, LocalDate date) {
        Doctor doctor = doctorRepository.findById(doctorId)
                .orElseThrow(() -> new ResourceNotFoundException("Specialist Doctor not found with ID: " + doctorId));

        LocalDate today = LocalDate.now(CLINIC_ZONE);
        LocalDate targetDate = date != null ? date : today;
        if (targetDate.isBefore(today)) {
            throw new BadRequestException("Cannot check appointment availability for a past date.");
        }

        boolean availableOnDay = ScheduleSlotParser.isDoctorAvailableOnDay(doctor.getAvailableDays(), targetDate);
        List<String> scheduleSlots = ScheduleSlotParser.generateSlotsForSchedule(doctor.getAvailableTimeSlots());

        Set<String> bookedSlots = appointmentRepository
                .findAllByDoctorIdAndAppointmentDateAndStatusNot(doctorId, targetDate, "CANCELLED")
                .stream()
                .map(a -> ScheduleSlotParser.normalizeSlotString(a.getTimeSlot()))
                .collect(Collectors.toSet());

        LocalTime nowClinic = LocalTime.now(CLINIC_ZONE);
        boolean isToday = targetDate.equals(today);

        List<SlotStatusDto> slotStatuses = scheduleSlots.stream().map(slot -> {
            if (!availableOnDay) {
                return SlotStatusDto.builder().time(slot).available(false).reason("DOCTOR_OFF_DAY").build();
            }
            if (bookedSlots.contains(slot)) {
                return SlotStatusDto.builder().time(slot).available(false).reason("BOOKED").build();
            }
            LocalTime slotTime = ScheduleSlotParser.parseTimeToken(slot);
            if (isToday && slotTime != null && !slotTime.isAfter(nowClinic)) {
                return SlotStatusDto.builder().time(slot).available(false).reason("PAST_TIME").build();
            }
            return SlotStatusDto.builder().time(slot).available(true).reason("AVAILABLE").build();
        }).toList();

        return AvailabilityResponse.builder()
                .doctorId(doctor.getId())
                .doctorName(doctor.getName())
                .date(targetDate)
                .timezone(CLINIC_ZONE.getId())
                .availableDays(doctor.getAvailableDays())
                .availableTimeSlots(doctor.getAvailableTimeSlots())
                .slotDurationMinutes(SLOT_DURATION_MINUTES)
                .doctorAvailableOnDate(availableOnDay)
                .slots(slotStatuses)
                .build();
    }

    @Transactional
    public AppointmentResponse bookAppointment(BookAppointmentRequest request) {
        // Acquire a row-level PESSIMISTIC_WRITE lock on the doctor row so concurrent bookings for the same doctor serialize cleanly,
        // while bookings for different doctors proceed concurrently without blocking each other.
        Doctor doctor = doctorRepository.findByIdForUpdate(request.getDoctorId())
                .orElseThrow(() -> new ResourceNotFoundException("Specialist Doctor not found with ID: " + request.getDoctorId()));

        LocalDate today = LocalDate.now(CLINIC_ZONE);
        if (request.getAppointmentDate().isBefore(today)) {
            throw new BadRequestException("Appointment date cannot be in the past.");
        }

        if (!ScheduleSlotParser.isDoctorAvailableOnDay(doctor.getAvailableDays(), request.getAppointmentDate())) {
            throw new BadRequestException(doctor.getName() + " does not hold OPD on " + request.getAppointmentDate().getDayOfWeek() + ". Available days: " + doctor.getAvailableDays());
        }

        String normalizedSlot = ScheduleSlotParser.normalizeSlotString(request.getTimeSlot());
        List<String> validSlots = ScheduleSlotParser.generateSlotsForSchedule(doctor.getAvailableTimeSlots());
        if (!validSlots.contains(normalizedSlot)) {
            throw new BadRequestException("Selected time slot (" + request.getTimeSlot() + ") is outside " + doctor.getName() + "'s OPD hours (" + doctor.getAvailableTimeSlots() + ").");
        }

        LocalTime slotTime = ScheduleSlotParser.parseTimeToken(normalizedSlot);
        if (request.getAppointmentDate().equals(today) && slotTime != null && !slotTime.isAfter(LocalTime.now(CLINIC_ZONE))) {
            throw new BadRequestException("Selected time slot (" + normalizedSlot + ") has already passed for today.");
        }

        boolean slotTaken = appointmentRepository.existsByDoctorIdAndAppointmentDateAndTimeSlotAndStatusNot(
                doctor.getId(), request.getAppointmentDate(), normalizedSlot, "CANCELLED");
        if (slotTaken) {
            throw new ConflictException("The " + normalizedSlot + " slot on " + request.getAppointmentDate() + " is already booked for " + doctor.getName() + ". Please select another available slot.");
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

        String activeSlotKey = buildActiveSlotKey(doctor.getId(), request.getAppointmentDate(), normalizedSlot);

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
                .activeSlotKey(activeSlotKey)
                .symptoms(chiefComplaint != null ? chiefComplaint.trim() : null)
                .status("CONFIRMED")
                .consultationFee(doctor.getConsultationFee() != null ? doctor.getConsultationFee() : 500)
                .build();

        try {
            Appointment saved = appointmentRepository.saveAndFlush(appointment);
            log.info("Clinical appointment booked: ref={}, doctorId={}, date={}, slot={}",
                    reference, doctor.getId(), request.getAppointmentDate(), normalizedSlot);
            return mapToResponse(saved, Map.of(doctor.getId(), doctor));
        } catch (DataIntegrityViolationException ex) {
            throw new ConflictException("The " + normalizedSlot + " slot on " + request.getAppointmentDate() + " was just booked by another patient. Please pick another time.");
        }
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
        AppointmentResponse response = mapAllToResponse(List.of(apt)).get(0);
        // Mask personal phone/email for unauthenticated Track Pass lookups to prevent PII exposure
        if (authService.getCurrentAuthenticatedUser() == null) {
            response.setPatientPhone(maskPhone(response.getPatientPhone()));
            response.setPatientEmail(maskEmail(response.getPatientEmail()));
        }
        return response;
    }

    private String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) return null;
        String digits = phone.replaceAll("\\D", "");
        if (digits.length() < 4) return "****";
        return "******" + digits.substring(digits.length() - 4);
    }

    private String maskEmail(String email) {
        if (email == null || !email.contains("@")) return null;
        int at = email.indexOf('@');
        if (at <= 1) return "***" + email.substring(at);
        return email.charAt(0) + "***" + email.substring(at);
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

        String normalizedStatus = status.toUpperCase().trim();
        apt.setStatus(normalizedStatus);
        if ("CANCELLED".equals(normalizedStatus)) {
            apt.setActiveSlotKey(null);
        } else if (apt.getActiveSlotKey() == null) {
            apt.setActiveSlotKey(buildActiveSlotKey(apt.getDoctorId(), apt.getAppointmentDate(),
                    ScheduleSlotParser.normalizeSlotString(apt.getTimeSlot())));
        }

        Appointment saved = appointmentRepository.saveAndFlush(apt);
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
        apt.setActiveSlotKey(null);
        Appointment saved = appointmentRepository.saveAndFlush(apt);
        return mapAllToResponse(List.of(saved)).get(0);
    }

    @Transactional
    public AppointmentResponse cancelAppointmentByReference(String bookingRef, String patientPhone) {
        if (bookingRef == null || bookingRef.isBlank()) {
            throw new BadRequestException("Booking reference is required.");
        }
        Appointment apt = appointmentRepository.findByBookingReference(bookingRef.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Appointment not found with booking reference: " + bookingRef));

        if ("COMPLETED".equalsIgnoreCase(apt.getStatus())) {
            throw new BadRequestException("Completed consultations cannot be cancelled.");
        }

        String providedDigits = normalizeLast10Digits(patientPhone);
        String expectedDigits = normalizeLast10Digits(apt.getPatientPhone());
        if (providedDigits.isEmpty() || !providedDigits.equals(expectedDigits)) {
            throw new AccessDeniedException("The mobile number does not match the registered booking contact.");
        }

        apt.setStatus("CANCELLED");
        apt.setActiveSlotKey(null);
        Appointment saved = appointmentRepository.saveAndFlush(apt);
        log.info("Guest cancelled booking {} — released slot {} for doctorId={} on {}",
                apt.getBookingReference(), apt.getTimeSlot(), apt.getDoctorId(), apt.getAppointmentDate());
        return mapAllToResponse(List.of(saved)).get(0);
    }

    @Transactional
    public void deleteAppointmentByAdmin(Long id) {
        User actor = authService.getCurrentAuthenticatedUser();
        if (actor == null) {
            throw new AccessDeniedException("Authentication required.");
        }
        Appointment apt = appointmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Appointment not found with ID: " + id));

        if (actor.getRole() == Role.ROLE_DOCTOR) {
            boolean ownsDoctor = actor.getDoctorId() != null && actor.getDoctorId().equals(apt.getDoctorId());
            if (!ownsDoctor) {
                throw new AccessDeniedException("Doctors may only remove appointments within their own OPD queue.");
            }
        } else if (actor.getRole() != Role.ROLE_ADMIN) {
            throw new AccessDeniedException("You do not have permission to delete appointments.");
        }

        appointmentRepository.delete(apt);
        log.info("Removed appointment id={} ref={} by user={} ({})", apt.getId(), apt.getBookingReference(), actor.getEmail(), actor.getRole());
    }

    private String normalizeLast10Digits(String phone) {
        if (phone == null) return "";
        String digits = phone.replaceAll("\\D", "");
        return digits.length() > 10 ? digits.substring(digits.length() - 10) : digits;
    }

    public static String buildActiveSlotKey(Long doctorId, LocalDate date, String normalizedSlot) {
        return doctorId + "|" + date + "|" + normalizedSlot;
    }

    private String generateBookingReference() {
        return "MED-APT-" + System.currentTimeMillis() + "-" + (1000 + random.nextInt(9000));
    }

    private List<AppointmentResponse> mapAllToResponse(List<Appointment> appointments) {
        if (appointments.isEmpty()) {
            return Collections.emptyList();
        }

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
