package com.medpulse.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.HashMap;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@Slf4j
public class HealthController {

    private final DataSource dataSource;

    @GetMapping({"/", "/api/health"})
    public ResponseEntity<Map<String, Object>> healthCheck() {
        Map<String, Object> response = new HashMap<>();
        response.put("status", "UP");
        response.put("service", "MedPlus AI Backend");
        response.put("version", "2.6.0-CLINICAL");
        response.put("timestamp", System.currentTimeMillis());

        try (Connection conn = dataSource.getConnection()) {
            boolean valid = conn.isValid(2);
            response.put("database", valid ? "CONNECTED" : "DEGRADED");
        } catch (Exception e) {
            log.error("Database health check failed: {}", e.getMessage());
            response.put("database", "DISCONNECTED");
        }

        return ResponseEntity.ok(response);
    }
}
