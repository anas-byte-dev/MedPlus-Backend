package com.medpulse.service;

import com.medpulse.exception.ResourceNotFoundException;
import com.medpulse.model.Doctor;
import com.medpulse.repository.DoctorRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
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

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("doctors", all);
        payload.put("cities", cities);
        payload.put("hospitals", hospitals);
        payload.put("specialties", specialties);
        payload.put("cityCounts", cityCounts);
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
        if (doctor.getRating() == null) doctor.setRating(4.8);
        if (doctor.getReviewCount() == null) doctor.setReviewCount(0);
        if (doctor.getVerified() == null) doctor.setVerified(true);
        return doctorRepository.save(doctor);
    }
}
