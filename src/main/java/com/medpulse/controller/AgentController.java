package com.medpulse.controller;

import com.medpulse.agent.AutonomousAgentService;
import com.medpulse.agent.GeminiClient;
import com.medpulse.dto.AgentDtos;
import com.medpulse.model.AgentAuditLog;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
@Tag(name = "Clinical Assistant", description = "Clinical decision support and medical advisory service")
public class AgentController {

    private static final int CHAT_RATE_LIMIT_PER_MINUTE = 15;
    private static final long RATE_WINDOW_MS = 60_000L;

    private final AutonomousAgentService agentService;
    private final GeminiClient geminiClient;
    private final Map<String, Deque<Long>> rateLimitBuckets = new ConcurrentHashMap<>();

    @PostMapping("/chat")
    @Operation(summary = "Consult health guidance assistant for symptom and OPD specialty guidance")
    public ResponseEntity<?> chat(
            @Valid @RequestBody AgentDtos.AgentChatRequest request,
            HttpServletRequest httpRequest
    ) {
        String clientIp = resolveClientIp(httpRequest);
        if (!allowRequest(clientIp)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of(
                    "status", 429,
                    "error", "Too Many Requests",
                    "message", "Rate limit exceeded for health assistant requests. Please wait a minute and try again."
            ));
        }
        return ResponseEntity.ok(agentService.chat(request));
    }

    @PostMapping("/execute-tool")
    @PreAuthorize("hasAnyRole('DOCTOR', 'TRIAGE_NURSE', 'ADMIN')")
    @Operation(summary = "Execute clinical support tool (vitals analysis, drug check)")
    public ResponseEntity<String> executeTool(@Valid @RequestBody AgentDtos.DirectToolRequest request) {
        return ResponseEntity.ok(agentService.executeDirectTool(request.getToolName(), request.getParameters()));
    }

    @GetMapping("/audit-logs")
    @PreAuthorize("hasAnyRole('DOCTOR', 'TRIAGE_NURSE', 'ADMIN')")
    @Operation(summary = "Fetch audit logs of clinical tool evaluations (Clinical Staff)")
    public ResponseEntity<List<AgentAuditLog>> getAuditLogs() {
        return ResponseEntity.ok(agentService.getRecentAuditLogs());
    }

    @GetMapping("/config")
    @Operation(summary = "Retrieve public AI assistant status (no credentials exposed)")
    public ResponseEntity<AgentDtos.GeminiConfigResponse> getConfig() {
        return ResponseEntity.ok(geminiClient.getPublicConfigStatus());
    }

    @GetMapping("/admin-config")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Retrieve full AI configuration diagnostics (Admin only)")
    public ResponseEntity<AgentDtos.GeminiConfigResponse> getAdminConfig() {
        return ResponseEntity.ok(geminiClient.getAdminConfigStatus());
    }

    @PostMapping("/config")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Update Google Gemini API key or active model (Admin)")
    public ResponseEntity<AgentDtos.GeminiConfigResponse> updateConfig(@RequestBody AgentDtos.UpdateGeminiConfigRequest request) {
        geminiClient.updateConfig(request.getApiKey(), request.getModelName());
        return ResponseEntity.ok(geminiClient.getAdminConfigStatus());
    }

    private boolean allowRequest(String clientIp) {
        long now = System.currentTimeMillis();
        if (rateLimitBuckets.size() > 2000) {
            rateLimitBuckets.clear();
        }
        Deque<Long> timestamps = rateLimitBuckets.computeIfAbsent(clientIp, k -> new ConcurrentLinkedDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && (now - timestamps.peekFirst()) > RATE_WINDOW_MS) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= CHAT_RATE_LIMIT_PER_MINUTE) {
                return false;
            }
            timestamps.addLast(now);
            return true;
        }
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }
}
