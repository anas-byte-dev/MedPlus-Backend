package com.medpulse.service;

import com.medpulse.exception.ResourceNotFoundException;
import com.medpulse.model.Doctor;
import com.medpulse.model.Role;
import com.medpulse.model.User;
import com.medpulse.repository.DoctorRepository;
import com.medpulse.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class DoctorService {

    private final DoctorRepository doctorRepository;
    private final UserRepository userRepository;

    @Cacheable("doctorsAll")
    @Transactional(readOnly = true)
    public List<Doctor> getAllDoctorsCached() {
        return doctorRepository.findAllByOrderByRatingDesc();
    }

    @Transactional(readOnly = true)
    public List<Doctor> getDoctors(String city, String hospital, String specialty, String query) {
        String trimmedCity = (city != null && !city.isBlank() && !city.equalsIgnoreCase("ALL")) ? city.trim() : null;
        String trimmedHospital = (hospital != null && !hospital.isBlank() && !hospital.equalsIgnoreCase("ALL")) ? hospital.trim() : null;
        String trimmedSpecialty = (specialty != null && !specialty.isBlank() && !specialty.equalsIgnoreCase("ALL")) ? specialty.trim() : null;
        String trimmedQuery = (query != null && !query.isBlank()) ? query.trim() : null;

        List<Doctor> all = getAllDoctorsCached();

        if (trimmedCity == null && trimmedHospital == null && trimmedSpecialty == null && trimmedQuery == null) {
            return all;
        }

        String qLower = trimmedQuery != null ? trimmedQuery.toLowerCase() : null;
        String hLower = trimmedHospital != null ? trimmedHospital.toLowerCase() : null;
        String sLower = trimmedSpecialty != null ? trimmedSpecialty.toLowerCase() : null;

        return all.stream()
                .filter(d -> trimmedCity == null || (d.getCity() != null && d.getCity().equalsIgnoreCase(trimmedCity)))
                .filter(d -> hLower == null || (d.getHospital() != null && d.getHospital().toLowerCase().contains(hLower)))
                .filter(d -> sLower == null || (d.getSpecialty() != null && d.getSpecialty().toLowerCase().contains(sLower)))
                .filter(d -> qLower == null || (
                        (d.getName() != null && d.getName().toLowerCase().contains(qLower)) ||
                        (d.getSpecialty() != null && d.getSpecialty().toLowerCase().contains(qLower)) ||
                        (d.getHospital() != null && d.getHospital().toLowerCase().contains(qLower)) ||
                        (d.getAddress() != null && d.getAddress().toLowerCase().contains(qLower)) ||
                        (d.getCity() != null && d.getCity().toLowerCase().contains(qLower)) ||
                        (d.getQualifications() != null && d.getQualifications().toLowerCase().contains(qLower))
                ))
                .collect(Collectors.toList());
    }

    @Cacheable("doctorBootstrap")
    @Transactional(readOnly = true)
    public Map<String, Object> getDirectoryBootstrap() {
        List<Doctor> all = getAllDoctorsCached();
        // Ensure state/country metadata is always populated even on pre-existing DB rows
        all.forEach(this::ensureDefaultLocationMetadata);
        List<String> countries = all.stream()
                .map(Doctor::getCountry)
                .filter(c -> c != null && !c.isBlank())
                .distinct()
                .sorted()
                .toList();
        List<String> states = all.stream()
                .map(Doctor::getState)
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .sorted()
                .toList();
        List<String> cities = all.stream()
                .map(Doctor::getCity)
                .filter(c -> c != null && !c.isBlank())
                .distinct()
                .sorted()
                .toList();
        List<String> hospitals = all.stream()
                .map(Doctor::getHospital)
                .filter(h -> h != null && !h.isBlank())
                .distinct()
                .sorted()
                .toList();
        List<String> specialties = all.stream()
                .map(Doctor::getSpecialty)
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .sorted()
                .toList();

        Map<String, Long> cityCounts = all.stream()
                .filter(d -> d.getCity() != null && !d.getCity().isBlank())
                .collect(Collectors.groupingBy(Doctor::getCity, LinkedHashMap::new, Collectors.counting()));

        Map<String, String> hospitalAvatars = new LinkedHashMap<>();
        userRepository.findByRole(Role.ROLE_HOSPITAL).stream()
                .filter(u -> u.getHospital() != null && !u.getHospital().isBlank() && u.getAvatarUrl() != null && !u.getAvatarUrl().isBlank())
                .forEach(u -> hospitalAvatars.putIfAbsent(u.getHospital().trim().toLowerCase(), u.getAvatarUrl()));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("doctors", all);
        payload.put("countries", countries);
        payload.put("states", states);
        payload.put("cities", cities);
        payload.put("hospitals", hospitals);
        payload.put("specialties", specialties);
        payload.put("cityCounts", cityCounts);
        payload.put("hospitalAvatars", hospitalAvatars);
        payload.put("totalCount", all.size());
        return payload;
    }

    @Transactional(readOnly = true)
    public Doctor getDoctorById(Long id) {
        return doctorRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Specialist Doctor not found with ID: " + id));
    }

    @Cacheable("doctorCities")
    @Transactional(readOnly = true)
    public List<String> getCities() {
        return doctorRepository.findDistinctCities();
    }

    @Cacheable("doctorHospitals")
    @Transactional(readOnly = true)
    public List<String> getHospitals() {
        return doctorRepository.findDistinctHospitals();
    }

    @Cacheable("doctorSpecialties")
    @Transactional(readOnly = true)
    public List<String> getSpecialties() {
        return doctorRepository.findDistinctSpecialties();
    }

    @CacheEvict(value = {"doctorsAll", "doctorCities", "doctorHospitals", "doctorSpecialties", "doctorBootstrap"}, allEntries = true)
    @Transactional
    public Doctor createDoctor(Doctor doctor) {
        doctor.setId(null);
        ensureDefaultLocationMetadata(doctor);
        if (doctor.getRating() == null) doctor.setRating(4.8);
        if (doctor.getReviewCount() == null) doctor.setReviewCount(0);
        if (doctor.getVerified() == null) doctor.setVerified(true);
        if (doctor.getCreatedAt() == null) doctor.setCreatedAt(java.time.LocalDateTime.now());
        if (doctor.getImageUrl() != null) {
            doctor.setImageUrl(AvatarImageValidator.sanitize(doctor.getImageUrl()));
        }
        return doctorRepository.save(doctor);
    }

    @CacheEvict(value = {"doctorsAll", "doctorCities", "doctorHospitals", "doctorSpecialties", "doctorBootstrap"}, allEntries = true)
    @Transactional
    public Doctor updateDoctor(Long id, Doctor updates) {
        Doctor existing = getDoctorById(id);
        if (updates.getName() != null && !updates.getName().isBlank()) existing.setName(updates.getName().trim());
        if (updates.getSpecialty() != null && !updates.getSpecialty().isBlank()) existing.setSpecialty(updates.getSpecialty().trim());
        if (updates.getCity() != null && !updates.getCity().isBlank()) existing.setCity(updates.getCity().trim());
        if (updates.getState() != null && !updates.getState().isBlank()) existing.setState(updates.getState().trim());
        if (updates.getCountry() != null && !updates.getCountry().isBlank()) existing.setCountry(updates.getCountry().trim());
        ensureDefaultLocationMetadata(existing);
        if (updates.getHospital() != null && !updates.getHospital().isBlank()) existing.setHospital(updates.getHospital().trim());
        if (updates.getAddress() != null) existing.setAddress(updates.getAddress().trim());
        if (updates.getDesignation() != null) existing.setDesignation(updates.getDesignation().trim());
        if (updates.getQualifications() != null) existing.setQualifications(updates.getQualifications().trim());
        if (updates.getExperienceYears() != null) existing.setExperienceYears(updates.getExperienceYears());
        if (updates.getConsultationFee() != null) existing.setConsultationFee(updates.getConsultationFee());
        if (updates.getAvailableDays() != null && !updates.getAvailableDays().isBlank()) existing.setAvailableDays(updates.getAvailableDays().trim());
        if (updates.getAvailableTimeSlots() != null && !updates.getAvailableTimeSlots().isBlank()) existing.setAvailableTimeSlots(updates.getAvailableTimeSlots().trim());
        if (updates.getImageUrl() != null) {
            existing.setImageUrl(AvatarImageValidator.sanitize(updates.getImageUrl()));
        }
        return doctorRepository.save(existing);
    }

    @CacheEvict(value = {"doctorsAll", "doctorCities", "doctorHospitals", "doctorSpecialties", "doctorBootstrap"}, allEntries = true)
    public void evictDirectoryCaches() {
        // triggers directory cache eviction when hospital/doctor avatar changes via profile endpoint
    }

    private void ensureDefaultLocationMetadata(Doctor d) {
        if (d.getCountry() == null || d.getCountry().isBlank()) {
            d.setCountry("India");
        }
        if (d.getState() == null || d.getState().isBlank()) {
            String cityLower = d.getCity() != null ? d.getCity().trim().toLowerCase() : "";
            if (cityLower.contains("muzaffarpur") || cityLower.contains("patna") || cityLower.contains("bihar")) {
                d.setState("Bihar");
            } else if (cityLower.contains("delhi")) {
                d.setState("Delhi");
            }
        }
    }

    @Transactional(readOnly = true)
    public java.util.Optional<Doctor> findByIdOptional(Long id) {
        return id == null ? java.util.Optional.empty() : doctorRepository.findById(id);
    }

    @CacheEvict(value = {"doctorsAll", "doctorCities", "doctorHospitals", "doctorSpecialties", "doctorBootstrap"}, allEntries = true)
    @Transactional
    public Doctor setDoctorVerified(Long id, boolean verified) {
        Doctor doc = getDoctorById(id);
        doc.setVerified(verified);
        return doctorRepository.save(doc);
    }

    @CacheEvict(value = {"doctorsAll", "doctorCities", "doctorHospitals", "doctorSpecialties", "doctorBootstrap"}, allEntries = true)
    @Transactional
    public void deleteDoctor(Long id) {
        Doctor doc = getDoctorById(id);
        enforceHospitalScopeIfNotAdmin(doc);
        List<User> linkedUsers = userRepository.findByDoctorId(id);
        for (User u : linkedUsers) {
            u.setDoctorId(null);
            userRepository.save(u);
        }
        doctorRepository.delete(doc);
    }

    @CacheEvict(value = {"doctorsAll", "doctorCities", "doctorHospitals", "doctorSpecialties", "doctorBootstrap"}, allEntries = true)
    @Transactional
    public Doctor updateDoctorAuthorized(Long id, Doctor updates) {
        Doctor existing = getDoctorById(id);
        enforceHospitalScopeIfNotAdmin(existing);
        return updateDoctor(id, updates);
    }

    @CacheEvict(value = {"doctorsAll", "doctorCities", "doctorHospitals", "doctorSpecialties", "doctorBootstrap"}, allEntries = true)
    @Transactional
    public int removeOrUnlinkHospitalDoctors(String hospitalName, boolean removeDoctors) {
        List<Doctor> matched = getAllDoctorsCached().stream()
                .filter(d -> d.getHospital() != null && d.getHospital().equalsIgnoreCase(hospitalName))
                .toList();
        for (Doctor doc : matched) {
            if (removeDoctors) {
                for (User u : userRepository.findByDoctorId(doc.getId())) {
                    u.setDoctorId(null);
                    userRepository.save(u);
                }
                doctorRepository.delete(doc);
            } else {
                doc.setHospital("Independent Clinic (" + (doc.getCity() != null ? doc.getCity() : "OPD") + ")");
                doctorRepository.save(doc);
            }
        }
        return matched.size();
    }

    private void enforceHospitalScopeIfNotAdmin(Doctor doc) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Authentication required.");
        }
        User actor = userRepository.findByEmail(auth.getName()).orElse(null);
        if (actor == null) {
            throw new AccessDeniedException("User session not found.");
        }
        if (actor.getRole() == Role.ROLE_ADMIN) {
            return;
        }
        if (actor.getRole() == Role.ROLE_HOSPITAL) {
            if (actor.getHospital() == null || doc.getHospital() == null
                    || !doc.getHospital().equalsIgnoreCase(actor.getHospital().trim())) {
                throw new AccessDeniedException("Hospital accounts can only manage doctors affiliated with their own hospital.");
            }
            return;
        }
        throw new AccessDeniedException("Only hospital administrators or system admins may modify doctor records.");
    }
}
