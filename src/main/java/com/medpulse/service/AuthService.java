package com.medpulse.service;

import com.medpulse.dto.AuthDtos;
import com.medpulse.exception.BadRequestException;
import com.medpulse.model.Doctor;
import com.medpulse.model.Role;
import com.medpulse.model.User;
import com.medpulse.repository.UserRepository;
import com.medpulse.security.JwtUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtUtils jwtUtils;
    private final DoctorService doctorService;

    @Transactional
    public AuthDtos.JwtResponse login(AuthDtos.LoginRequest request) {
        String cleanEmail = request.getEmail().trim().toLowerCase();
        User existing = userRepository.findByEmail(cleanEmail).orElse(null);
        if (existing != null && existing.isBlocked()) {
            throw new AccessDeniedException("This account has been blocked by an administrator.");
        }

        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(cleanEmail, request.getPassword())
        );

        SecurityContextHolder.getContext().setAuthentication(authentication);
        String jwt = jwtUtils.generateJwtToken(authentication);

        User user = userRepository.findByEmail(cleanEmail)
                .orElseThrow(() -> new BadRequestException("User record not found"));
        user.setLastLoginAt(LocalDateTime.now());
        userRepository.save(user);

        return AuthDtos.JwtResponse.builder()
                .token(jwt)
                .type("Bearer")
                .id(user.getId())
                .email(user.getEmail())
                .fullName(user.getFullName())
                .role(user.getRole().name())
                .phone(user.getPhone())
                .medicalLicense(user.getMedicalLicense())
                .departmentName(user.getDepartmentName())
                .hospital(user.getHospital())
                .doctorId(user.getDoctorId())
                .avatarUrl(user.getAvatarUrl())
                .build();
    }

    @Transactional
    public AuthDtos.UserDto register(AuthDtos.RegisterRequest request) {
        // Public self-registration allows PATIENT, DOCTOR, and HOSPITAL.
        // Privilege roles (ADMIN, TRIAGE_NURSE) are downgraded to PATIENT on the public route.
        Role requested = request.getRole();
        Role assignedRole = (requested == Role.ROLE_DOCTOR || requested == Role.ROLE_HOSPITAL)
                ? requested
                : Role.ROLE_PATIENT;

        return createUserWithOptionalDoctorProfile(request, assignedRole);
    }

    @Transactional
    public AuthDtos.UserDto adminCreateUser(AuthDtos.RegisterRequest request) {
        Role assignedRole = request.getRole() != null ? request.getRole() : Role.ROLE_PATIENT;
        return createUserWithOptionalDoctorProfile(request, assignedRole);
    }

    @Transactional
    public AuthDtos.ProfileResponse hospitalCreateDoctorAccount(AuthDtos.RegisterRequest request) {
        User actor = getCurrentAuthenticatedUser();
        if (actor == null) {
            throw new AccessDeniedException("Authentication required.");
        }
        if (actor.getRole() == Role.ROLE_HOSPITAL && actor.getHospital() != null && !actor.getHospital().isBlank()) {
            request.setHospital(actor.getHospital().trim());
        }
        AuthDtos.UserDto created = createUserWithOptionalDoctorProfile(request, Role.ROLE_DOCTOR);
        Doctor doc = doctorService.findByIdOptional(created.getDoctorId()).orElse(null);
        return AuthDtos.ProfileResponse.builder().user(created).doctor(doc).build();
    }

    private AuthDtos.UserDto createUserWithOptionalDoctorProfile(AuthDtos.RegisterRequest request, Role assignedRole) {
        String cleanEmail = request.getEmail().trim().toLowerCase();
        if (userRepository.existsByEmail(cleanEmail)) {
            throw new BadRequestException("Email is already registered: " + cleanEmail);
        }

        String hospitalName = nonBlankOrNull(request.getHospital());
        String country = nonBlankOrNull(request.getCountry()) != null ? request.getCountry().trim() : "India";
        String state = nonBlankOrNull(request.getState());
        String city = nonBlankOrNull(request.getCity()) != null ? request.getCity().trim() : "Muzaffarpur";
        String departmentName = nonBlankOrNull(request.getDepartmentName());
        Long linkedDoctorId = request.getDoctorId();

        String avatarUrl = AvatarImageValidator.sanitize(request.getAvatarUrl());

        if (assignedRole == Role.ROLE_HOSPITAL) {
            if (hospitalName == null) {
                throw new BadRequestException("Hospital / facility name is required for hospital registration.");
            }
            if (departmentName == null) {
                departmentName = "Hospital Operations";
            }
        } else if (assignedRole == Role.ROLE_DOCTOR) {
            String specialty = nonBlankOrNull(request.getSpecialty()) != null
                    ? request.getSpecialty().trim()
                    : (departmentName != null ? departmentName : "General Medicine");
            String effectiveHospital = hospitalName != null ? hospitalName : ("Independent Clinic (" + city + ")");
            String docName = request.getFullName().trim();
            if (!docName.toLowerCase().startsWith("dr.")) {
                docName = "Dr. " + docName;
            }

            if (linkedDoctorId == null) {
                Doctor newDoctor = Doctor.builder()
                        .name(docName)
                        .specialty(specialty)
                        .country(country)
                        .state(state)
                        .city(city)
                        .hospital(effectiveHospital)
                        .address(nonBlankOrNull(request.getAddress()) != null ? request.getAddress().trim() : city)
                        .designation(nonBlankOrNull(request.getDesignation()) != null ? request.getDesignation().trim() : "Consultant Specialist")
                        .qualifications(nonBlankOrNull(request.getQualifications()) != null ? request.getQualifications().trim() : "MBBS, MD")
                        .experienceYears(request.getExperienceYears() != null ? request.getExperienceYears() : 5)
                        .consultationFee(request.getConsultationFee() != null ? request.getConsultationFee() : 600)
                        .availableDays(nonBlankOrNull(request.getAvailableDays()) != null ? request.getAvailableDays().trim() : "Mon - Sat")
                        .availableTimeSlots(nonBlankOrNull(request.getAvailableTimeSlots()) != null ? request.getAvailableTimeSlots().trim() : "10:00 AM - 02:00 PM")
                        .verified(true)
                        .imageUrl(avatarUrl)
                        .verificationNote(hospitalName != null
                                ? "Hospital-connected specialist (" + effectiveHospital + ")"
                                : "Registered independent clinical specialist")
                        .build();
                Doctor savedDoctor = doctorService.createDoctor(newDoctor);
                linkedDoctorId = savedDoctor.getId();
            }
            hospitalName = effectiveHospital;
            departmentName = specialty;
        }

        User user = User.builder()
                .fullName(request.getFullName().trim())
                .email(cleanEmail)
                .password(passwordEncoder.encode(request.getPassword()))
                .role(assignedRole)
                .phone(nonBlankOrNull(request.getPhone()))
                .medicalLicense(nonBlankOrNull(request.getMedicalLicense()))
                .departmentName(departmentName)
                .hospital(hospitalName)
                .doctorId(linkedDoctorId)
                .avatarUrl(avatarUrl)
                .build();

        User saved = userRepository.save(user);
        return toUserDto(saved);
    }

    @Transactional(readOnly = true)
    public AuthDtos.ProfileResponse getMyProfile() {
        User currentUser = getCurrentAuthenticatedUser();
        if (currentUser == null) {
            throw new AccessDeniedException("Authentication required.");
        }
        Doctor doctor = doctorService.findByIdOptional(currentUser.getDoctorId()).orElse(null);
        return AuthDtos.ProfileResponse.builder()
                .user(toUserDto(currentUser))
                .doctor(doctor)
                .build();
    }

    @Transactional
    public AuthDtos.ProfileResponse updateMyProfile(AuthDtos.UpdateProfileRequest request) {
        User currentUser = getCurrentAuthenticatedUser();
        if (currentUser == null) {
            throw new AccessDeniedException("Authentication required.");
        }

        if (nonBlankOrNull(request.getFullName()) != null) {
            currentUser.setFullName(request.getFullName().trim());
        }
        if (request.getPhone() != null) {
            currentUser.setPhone(nonBlankOrNull(request.getPhone()));
        }
        if (request.getMedicalLicense() != null) {
            currentUser.setMedicalLicense(nonBlankOrNull(request.getMedicalLicense()));
        }
        if (nonBlankOrNull(request.getHospital()) != null) {
            currentUser.setHospital(request.getHospital().trim());
        }
        if (nonBlankOrNull(request.getDepartmentName()) != null) {
            currentUser.setDepartmentName(request.getDepartmentName().trim());
        } else if (nonBlankOrNull(request.getSpecialty()) != null && currentUser.getRole() == Role.ROLE_DOCTOR) {
            currentUser.setDepartmentName(request.getSpecialty().trim());
        }
        if (request.getAvatarUrl() != null) {
            currentUser.setAvatarUrl(AvatarImageValidator.sanitize(request.getAvatarUrl()));
        }

        User savedUser = userRepository.save(currentUser);
        if (savedUser.getRole() == Role.ROLE_HOSPITAL && request.getAvatarUrl() != null) {
            doctorService.evictDirectoryCaches();
        }
        Doctor updatedDoctor = null;

        if (savedUser.getRole() == Role.ROLE_DOCTOR && savedUser.getDoctorId() != null) {
            Doctor patch = Doctor.builder()
                    .name(savedUser.getFullName())
                    .specialty(nonBlankOrNull(request.getSpecialty()))
                    .country(nonBlankOrNull(request.getCountry()))
                    .state(nonBlankOrNull(request.getState()))
                    .city(nonBlankOrNull(request.getCity()))
                    .hospital(nonBlankOrNull(request.getHospital()))
                    .address(request.getAddress())
                    .designation(request.getDesignation())
                    .qualifications(request.getQualifications())
                    .experienceYears(request.getExperienceYears())
                    .consultationFee(request.getConsultationFee())
                    .availableDays(nonBlankOrNull(request.getAvailableDays()))
                    .availableTimeSlots(nonBlankOrNull(request.getAvailableTimeSlots()))
                    .imageUrl(request.getAvatarUrl() != null ? savedUser.getAvatarUrl() : null)
                    .build();
            if (request.getAvatarUrl() != null && savedUser.getAvatarUrl() == null) {
                patch.setImageUrl(""); // empty string triggers clearing doctor's imageUrl
            }
            updatedDoctor = doctorService.updateDoctor(savedUser.getDoctorId(), patch);
        }

        return AuthDtos.ProfileResponse.builder()
                .user(toUserDto(savedUser))
                .doctor(updatedDoctor)
                .build();
    }

    public List<AuthDtos.UserDto> getAllUsers() {
        return userRepository.findAll().stream()
                .map(this::toUserDto)
                .collect(Collectors.toList());
    }

    @Transactional
    public void adminDeleteUser(UUID id) {
        User current = getCurrentAuthenticatedUser();
        if (current != null && current.getId().equals(id)) {
            throw new BadRequestException("You cannot remove your own currently active administrator account.");
        }
        User target = userRepository.findById(id)
                .orElseThrow(() -> new com.medpulse.exception.ResourceNotFoundException("User not found with ID: " + id));
        userRepository.delete(target);
    }

    @Transactional
    public AuthDtos.UserDto adminUpdateUserRole(UUID id, Role newRole) {
        User current = getCurrentAuthenticatedUser();
        if (current != null && current.getId().equals(id) && newRole != Role.ROLE_ADMIN) {
            throw new BadRequestException("You cannot demote your own active administrator account.");
        }
        User target = userRepository.findById(id)
                .orElseThrow(() -> new com.medpulse.exception.ResourceNotFoundException("User not found with ID: " + id));
        target.setRole(newRole);
        return toUserDto(userRepository.save(target));
    }

    @Transactional
    public AuthDtos.UserDto adminUpdateUser(UUID id, AuthDtos.AdminUpdateUserRequest req) {
        User current = getCurrentAuthenticatedUser();
        User target = userRepository.findById(id)
                .orElseThrow(() -> new com.medpulse.exception.ResourceNotFoundException("User not found with ID: " + id));

        if (req.getRole() != null) {
            if (current != null && current.getId().equals(id) && req.getRole() != Role.ROLE_ADMIN) {
                throw new BadRequestException("You cannot demote your own active administrator account.");
            }
            target.setRole(req.getRole());
        }
        if (nonBlankOrNull(req.getFullName()) != null) target.setFullName(req.getFullName().trim());
        if (nonBlankOrNull(req.getEmail()) != null) {
            String nextEmail = req.getEmail().trim().toLowerCase();
            if (!nextEmail.equalsIgnoreCase(target.getEmail()) && userRepository.existsByEmail(nextEmail)) {
                throw new BadRequestException("Email is already registered: " + nextEmail);
            }
            target.setEmail(nextEmail);
        }
        if (req.getPhone() != null) target.setPhone(nonBlankOrNull(req.getPhone()));
        if (req.getHospital() != null) target.setHospital(nonBlankOrNull(req.getHospital()));
        if (req.getDepartmentName() != null) target.setDepartmentName(nonBlankOrNull(req.getDepartmentName()));
        if (req.getMedicalLicense() != null) target.setMedicalLicense(nonBlankOrNull(req.getMedicalLicense()));
        if (nonBlankOrNull(req.getNewPassword()) != null) {
            if (req.getNewPassword().trim().length() < 6) {
                throw new BadRequestException("New password must be at least 6 characters.");
            }
            target.setPassword(passwordEncoder.encode(req.getNewPassword().trim()));
        }
        if (req.getBlocked() != null) {
            if (current != null && current.getId().equals(id) && Boolean.TRUE.equals(req.getBlocked())) {
                throw new BadRequestException("You cannot block your own active administrator account.");
            }
            target.setBlocked(req.getBlocked());
        }
        if (req.getAvatarUrl() != null) {
            String sanitized = AvatarImageValidator.sanitize(req.getAvatarUrl());
            target.setAvatarUrl(sanitized);
            if (target.getRole() == Role.ROLE_DOCTOR && target.getDoctorId() != null) {
                Doctor patch = Doctor.builder().imageUrl(sanitized != null ? sanitized : "").build();
                doctorService.updateDoctor(target.getDoctorId(), patch);
            } else if (target.getRole() == Role.ROLE_HOSPITAL) {
                doctorService.evictDirectoryCaches();
            }
        }
        return toUserDto(userRepository.save(target));
    }

    @Transactional
    public AuthDtos.UserDto adminSetUserBlocked(UUID id, boolean blocked) {
        User current = getCurrentAuthenticatedUser();
        if (current != null && current.getId().equals(id) && blocked) {
            throw new BadRequestException("You cannot block your own active administrator account.");
        }
        User target = userRepository.findById(id)
                .orElseThrow(() -> new com.medpulse.exception.ResourceNotFoundException("User not found with ID: " + id));
        target.setBlocked(blocked);
        return toUserDto(userRepository.save(target));
    }

    @Transactional
    public java.util.Map<String, Object> adminRemoveHospital(String hospitalName, boolean removeDoctors) {
        if (hospitalName == null || hospitalName.isBlank()) {
            throw new BadRequestException("Hospital name is required.");
        }
        String trimmed = hospitalName.trim();
        int removedUsers = 0;
        for (User u : userRepository.findByRole(Role.ROLE_HOSPITAL)) {
            if (u.getHospital() != null && u.getHospital().equalsIgnoreCase(trimmed)) {
                userRepository.delete(u);
                removedUsers++;
            }
        }
        int affectedDoctors = doctorService.removeOrUnlinkHospitalDoctors(trimmed, removeDoctors);
        return java.util.Map.of(
                "hospital", trimmed,
                "removedHospitalAccounts", removedUsers,
                "affectedDoctors", affectedDoctors
        );
    }

    public User getCurrentAuthenticatedUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return null;
        }
        String email = authentication.getName();
        return userRepository.findByEmail(email).orElse(null);
    }

    private AuthDtos.UserDto toUserDto(User u) {
        return AuthDtos.UserDto.builder()
                .id(u.getId())
                .email(u.getEmail())
                .fullName(u.getFullName())
                .role(u.getRole().name())
                .phone(u.getPhone())
                .medicalLicense(u.getMedicalLicense())
                .departmentName(u.getDepartmentName())
                .hospital(u.getHospital())
                .doctorId(u.getDoctorId())
                .avatarUrl(u.getAvatarUrl())
                .blocked(u.isBlocked())
                .createdAt(u.getCreatedAt())
                .lastLoginAt(u.getLastLoginAt())
                .build();
    }

    private String nonBlankOrNull(String value) {
        return (value != null && !value.isBlank()) ? value.trim() : null;
    }
}
