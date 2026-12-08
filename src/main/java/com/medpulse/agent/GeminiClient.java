package com.medpulse.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.medpulse.dto.AgentDtos;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;

@Component
@Slf4j
public class GeminiClient {

    private static final String CONFIG_FILE_NAME = "medpulse-ai.properties";
    private static final List<String> AVAILABLE_MODELS = List.of(
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-2.0-flash",
            "gemini-flash-latest"
    );

    private static final String MEDICAL_SAFETY_FOOTER =
            "\n\n---\n*Medical Notice: This guidance is informational only and is not a medical diagnosis or substitute for an in-person physician evaluation. For urgent or worsening symptoms, please visit the nearest Emergency Room or call 108 / 112.*";

    @Value("${medpulse.gemini.api-key:}")
    private String initialApiKey;

    @Value("${medpulse.gemini.model:gemini-2.5-flash}")
    private String initialModelName;

    @Value("${medpulse.gemini.verify-on-startup:true}")
    private boolean verifyOnStartup;

    private volatile String apiKey = "";
    private volatile String modelName = "gemini-2.5-flash";
    private volatile String lastError = null;
    private volatile boolean isLiveConnected = false;

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public GeminiClient() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        this.objectMapper = new ObjectMapper();
    }

    @PostConstruct
    public void init() {
        loadFromPropertiesFile();

        if (!hasApiKey() && initialApiKey != null && !initialApiKey.trim().isEmpty()) {
            this.apiKey = initialApiKey.trim();
            log.info("Loaded Gemini API key from application configuration");
        }

        if (!hasApiKey()) {
            String envKey = System.getenv("GEMINI_API_KEY");
            if (envKey != null && !envKey.trim().isEmpty()) {
                this.apiKey = envKey.trim();
                log.info("Loaded Gemini API key from GEMINI_API_KEY environment variable");
            }
        }

        if (initialModelName != null && !initialModelName.trim().isEmpty()) {
            this.modelName = normalizeModelName(initialModelName.trim());
        } else {
            this.modelName = normalizeModelName(this.modelName);
        }

        if (hasApiKey()) {
            log.info("MedPlus Health Assistant initialized with Gemini API key. Active model: {}", modelName);
            if (verifyOnStartup) {
                Thread verifier = new Thread(this::verifyConnectionSilently, "gemini-startup-check");
                verifier.setDaemon(true);
                verifier.start();
            }
        } else {
            log.info("MedPlus Health Assistant running in rule-based clinical guidance mode (no Gemini key configured).");
        }
    }

    private String normalizeModelName(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return "gemini-2.5-flash";
        }
        String trimmed = candidate.trim();
        if (AVAILABLE_MODELS.contains(trimmed)) {
            return trimmed;
        }
        log.warn("Unsupported/legacy Gemini model '{}' normalized to 'gemini-2.5-flash'", trimmed);
        return "gemini-2.5-flash";
    }

    public boolean hasApiKey() {
        return apiKey != null && !apiKey.trim().isEmpty();
    }

    public boolean isLiveConnected() {
        return isLiveConnected && hasApiKey();
    }

    public String getActiveModel() {
        return modelName;
    }

    public String getMaskedApiKey() {
        if (!hasApiKey()) return "NOT_CONFIGURED";
        if (apiKey.length() <= 8) return "••••••••";
        return apiKey.substring(0, 4) + "••••••••" + apiKey.substring(apiKey.length() - 4);
    }

    /**
     * Public non-sensitive status for frontend display (never exposes API keys or internal error details).
     */
    public AgentDtos.GeminiConfigResponse getPublicConfigStatus() {
        return AgentDtos.GeminiConfigResponse.builder()
                .configured(hasApiKey())
                .liveConnected(isLiveConnected())
                .activeModel(modelName)
                .availableModels(AVAILABLE_MODELS)
                .build();
    }

    /**
     * Admin-only status including masked key and sanitized connection diagnostics.
     */
    public AgentDtos.GeminiConfigResponse getAdminConfigStatus() {
        return AgentDtos.GeminiConfigResponse.builder()
                .configured(hasApiKey())
                .liveConnected(isLiveConnected())
                .activeModel(modelName)
                .maskedKey(getMaskedApiKey())
                .availableModels(AVAILABLE_MODELS)
                .lastError(lastError)
                .simulatedModeReason(isLiveConnected() ? null :
                        (!hasApiKey() ? "No Google Gemini API key configured. Operating in structured clinical guidance fallback mode."
                                : "Gemini API endpoint unreachable or key invalid. Operating in structured clinical guidance fallback mode."))
                .build();
    }

    public synchronized void updateConfig(String newApiKey, String newModelName) {
        if (newApiKey != null && !newApiKey.trim().isEmpty()) {
            this.apiKey = newApiKey.trim();
        }
        if (newModelName != null && !newModelName.trim().isEmpty()) {
            this.modelName = normalizeModelName(newModelName.trim());
        }
        this.lastError = null;
        saveToPropertiesFile();
        verifyConnectionSilently();
    }

    private String callGeminiApi(String model, String systemInstruction, String userPrompt) throws Exception {
        String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("system_instruction", Map.of(
                "parts", List.of(Map.of("text", systemInstruction))
        ));
        body.put("contents", List.of(
                Map.of("role", "user", "parts", List.of(Map.of("text", userPrompt)))
        ));
        body.put("generationConfig", Map.of(
                "temperature", 0.3,
                "maxOutputTokens", 700
        ));

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", apiKey)
                .timeout(Duration.ofSeconds(12))
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() == 200) {
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode textNode = root.at("/candidates/0/content/parts/0/text");
            if (!textNode.isMissingNode() && !textNode.asText().isBlank()) {
                return textNode.asText().trim();
            }
            throw new RuntimeException("Empty Gemini response body");
        }
        if (resp.statusCode() == 429) {
            throw new RuntimeException("HTTP 429: Gemini API rate limit or quota exceeded");
        }
        if (resp.statusCode() == 401 || resp.statusCode() == 403) {
            throw new RuntimeException("HTTP " + resp.statusCode() + ": Gemini API authentication failed");
        }
        throw new RuntimeException("HTTP " + resp.statusCode() + " from Gemini API");
    }

    private void verifyConnectionSilently() {
        if (!hasApiKey()) {
            this.isLiveConnected = false;
            return;
        }

        List<String> modelsToVerify = new ArrayList<>();
        if (this.modelName != null && !this.modelName.isBlank()) modelsToVerify.add(this.modelName);
        for (String m : AVAILABLE_MODELS) {
            if (!modelsToVerify.contains(m)) modelsToVerify.add(m);
        }

        for (String m : modelsToVerify) {
            try {
                String result = callGeminiApi(m, "Respond with READY.", "Status check");
                if (result != null && !result.isBlank()) {
                    this.isLiveConnected = true;
                    this.modelName = m;
                    this.lastError = null;
                    log.info("MedPlus AI live connection verified with model: {}", m);
                    return;
                }
            } catch (Exception e) {
                log.warn("Gemini verification with model '{}' failed: {}", m, e.getMessage());
                this.lastError = e.getMessage();
            }
        }
        this.isLiveConnected = false;
    }

    public String generateClinicalResponse(String prompt, String systemContext) {
        if (hasApiKey()) {
            String systemDirective =
                    "You are the MedPlus Health Guidance Assistant on the MedPlus Specialist Healthcare & OPD platform.\n"
                    + "CRITICAL SAFETY RULES:\n"
                    + "1. You are an AI informational health assistant, NOT a licensed doctor or clinician. Never call yourself a doctor or provide definitive medical diagnoses or prescribe prescription-only medications.\n"
                    + "2. For mild/common symptoms (e.g., mild cold, tension headache, mild indigestion, minor skin dryness), provide practical, evidence-based self-care steps and signs to watch for.\n"
                    + "3. For red-flag or acute symptoms (chest pain/pressure, breathing difficulty, sudden weakness/numbness/slurred speech, high persistent fever, severe abdominal pain), clearly urge immediate emergency care (108 / 112 or nearest ER) and suggest the relevant specialist department.\n"
                    + "4. Keep responses concise, structured with short bullet points, and recommend booking an OPD consultation with an appropriate specialist when medical evaluation is needed.\n"
                    + (systemContext != null && !systemContext.isBlank() ? "\nCLINICAL CONTEXT:\n" + systemContext : "");

            List<String> modelsToTry = new ArrayList<>();
            if (this.modelName != null && !this.modelName.isBlank()) modelsToTry.add(this.modelName);
            if (!modelsToTry.contains("gemini-2.5-flash")) modelsToTry.add("gemini-2.5-flash");
            if (!modelsToTry.contains("gemini-flash-latest")) modelsToTry.add("gemini-flash-latest");

            for (String targetModel : modelsToTry) {
                try {
                    String result = callGeminiApi(targetModel, systemDirective, prompt);
                    if (result != null && !result.isBlank()) {
                        this.isLiveConnected = true;
                        this.lastError = null;
                        this.modelName = targetModel;
                        if (!result.toLowerCase().contains("not a medical diagnosis")) {
                            return result + MEDICAL_SAFETY_FOOTER;
                        }
                        return result;
                    }
                } catch (Exception e) {
                    log.warn("Gemini call with model '{}' failed: {}", targetModel, e.getMessage());
                    this.lastError = e.getMessage();
                }
            }
        }

        return generateClinicalFallback(prompt) + MEDICAL_SAFETY_FOOTER;
    }

    private String generateClinicalFallback(String prompt) {
        String p = prompt.trim().toLowerCase();

        if (p.equals("hi") || p.equals("hello") || p.equals("hey") || p.equals("hwl") || p.equals("hlw") || p.equals("helo")
                || p.contains("good morning") || p.contains("good evening") || p.contains("good afternoon")
                || p.startsWith("hello") || p.startsWith("hi ") || p.equals("namaste") || p.contains("who are you")) {
            return "### Welcome to the MedPlus Health Guidance Assistant\n\n"
                    + "Hello! I am the **MedPlus Health Guidance Assistant**. I can help you:\n"
                    + "- **Understand Common Symptoms:** Share what you are experiencing and when it started.\n"
                    + "- **General Self-Care Tips:** Hydration, rest, and monitoring warning signs.\n"
                    + "- **Specialist Navigation:** Identify the right OPD specialty (Cardiology, Dermatology, Neurology, Orthopedics, Pediatrics, General Medicine) in our doctor directory.\n\n"
                    + "What symptoms or health questions can I help you explore today?";
        }

        if (p.contains("chest pain") || p.contains("heart") || p.contains("angina") || p.contains("palpitation") || p.contains("left arm") || p.contains("chest pressure")) {
            return "### Urgent Cardiac Warning — Immediate Medical Evaluation Advised\n\n"
                    + "Chest pain, pressure, tightness, or pain radiating to the arm, jaw, or back can indicate a serious cardiac condition and requires **immediate in-person medical evaluation**.\n\n"
                    + "**Immediate Steps:**\n"
                    + "1. **Stop physical activity immediately** and sit upright comfortably.\n"
                    + "2. Call **108 / 112** or go to the nearest Emergency Department right away, especially if paired with shortness of breath, sweating, or dizziness.\n"
                    + "3. **Relevant Specialist:** **Cardiology** (you can browse Cardiology specialists in our Doctor Directory for non-emergency follow-ups).";
        }

        if (p.contains("itch") || p.contains("rash") || p.contains("skin") || p.contains("allergy") || p.contains("allergic")
                || p.contains("hive") || p.contains("redness") || p.contains("eczema") || p.contains("scratch")) {
            return "### Skin & Allergy Care Guidance\n\n"
                    + "Mild skin itching or localized rashes are frequently related to dry skin, mild contact irritation, heat, or allergic triggers.\n\n"
                    + "**General Comfort Measures:**\n"
                    + "- **Avoid Scratching:** Helps prevent skin barrier injury and secondary infection.\n"
                    + "- **Cool Compress:** Apply a clean, cool damp cloth for 10–15 minutes.\n"
                    + "- **Gentle Care:** Use lukewarm water and a fragrance-free moisturizer or soothing lotion.\n\n"
                    + "**When to Book an OPD Visit:** If the rash spreads rapidly, blisters, oozes, or occurs with fever or facial/lip swelling, seek urgent care or consult a **Dermatologist** or **General Physician**.";
        }

        if (p.contains("breath") || p.contains("cough") || p.contains("lung") || p.contains("asthma") || p.contains("wheez")) {
            boolean severe = p.contains("severe") || p.contains("blood") || p.contains("cannot breathe") || p.contains("gasp") || p.contains("breathless");
            if (severe) {
                return "### Urgent Respiratory Alert\n\n"
                        + "Significant shortness of breath or coughing blood requires immediate medical assessment.\n\n"
                        + "- Sit upright to ease breathing and avoid exertion.\n"
                        + "- Proceed immediately to the nearest **Emergency Room** or call **108 / 112**.\n"
                        + "- For ongoing respiratory follow-up, consult a **Pulmonologist**.";
            }
            return "### Respiratory Self-Care Guidance\n\n"
                    + "- **Hydration & Steam:** Sip warm fluids and consider gentle steam inhalation to ease throat or nasal congestion.\n"
                    + "- **Rest & Clean Air:** Rest well and avoid smoke or dust.\n"
                    + "- **When to See a Doctor:** If cough or fever lasts longer than 5–7 days, or if breathing becomes difficult, schedule an OPD consultation with a **Pulmonologist** or **General Physician**.";
        }

        if (p.contains("headache") || p.contains("migraine") || p.contains("dizziness") || p.contains("numbness") || p.contains("seizure")) {
            boolean neuroRedFlag = p.contains("numb") || p.contains("weak") || p.contains("slurr") || p.contains("worst") || p.contains("seizure");
            if (neuroRedFlag) {
                return "### Urgent Neurological Warning\n\n"
                        + "Sudden weakness, facial drooping, numbness, slurred speech, seizures, or a sudden severe headache require **emergency stroke/neurological evaluation**.\n\n"
                        + "- Call **108 / 112** or go to the nearest hospital Emergency Department immediately.\n"
                        + "- Do not self-medicate before an in-person clinical assessment.";
            }
            return "### Headache & Migraine Relief Guidance\n\n"
                    + "- **Hydrate & Rest:** Drink water and rest in a quiet, dimly lit room.\n"
                    + "- **Reduce Eye Strain:** Step away from bright screens and apply a cool compress to your forehead.\n"
                    + "- **Specialist Guidance:** If headaches are frequent, worsening, or affect vision, book an OPD visit with a **Neurologist** or **General Physician**.";
        }

        if (p.contains("fever") || p.contains("temperature") || p.contains("cold") || p.contains("flu") || p.contains("throat")) {
            return "### Fever & Upper Respiratory Guidance\n\n"
                    + "- **Hydration & Rest:** Drink plenty of fluids (water, oral rehydration solution, warm broths) and get adequate rest.\n"
                    + "- **Monitor Temperature:** Track fever trends and associated symptoms.\n"
                    + "- **When to Consult a Physician:** If fever lasts more than 3 days, rises above 102.5°F, or comes with severe headache, rash, or breathing difficulty, book an appointment with a **General Physician** via our Doctor Directory.";
        }

        if (p.contains("knee") || p.contains("joint") || p.contains("bone") || p.contains("back") || p.contains("spine")
                || p.contains("muscle") || p.contains("arthritis") || p.contains("sprain")) {
            return "### Musculoskeletal & Joint Care Guidance\n\n"
                    + "- **Rest & Support:** Limit heavy lifting or movements that trigger sharp joint pain.\n"
                    + "- **Cold / Warm Compress:** Use a wrapped cold pack for acute swelling (first 48 hours) or gentle warmth for stiffness.\n"
                    + "- **Recommended Specialist:** For persistent pain (> 7 days), swelling, instability, or radiating numbness, consult an **Orthopedic Specialist** in our Doctor Directory.";
        }

        if (p.contains("stomach") || p.contains("acid") || p.contains("gastric") || p.contains("abdomen") || p.contains("indigestion") || p.contains("vomit")) {
            return "### Digestive & Gastric Care Guidance\n\n"
                    + "- **Gentle Meals:** Eat smaller, bland meals and stay upright for 1–2 hours after eating.\n"
                    + "- **Hydration:** Sip plain water or oral rehydration fluids if experiencing mild nausea.\n"
                    + "- **When to See a Specialist:** For severe/localized abdominal pain, persistent vomiting, blood in stool, or jaundice, consult a **Gastroenterologist** or visit an urgent care clinic.";
        }

        return "### MedPlus Health Guidance Summary\n\n"
                + "Thank you for sharing your question.\n\n"
                + "**Recommended Next Steps:**\n"
                + "1. **Track Symptoms:** Note when symptoms began, their severity, and any triggers.\n"
                + "2. **Basic Self-Care:** Stay hydrated, rest, and avoid unverified self-medication.\n"
                + "3. **Book a Specialist Consultation:** Use the **Find Doctors** directory to schedule an in-person or telehealth OPD appointment with a verified specialist for proper clinical assessment.";
    }

    private void loadFromPropertiesFile() {
        File file = new File(CONFIG_FILE_NAME);
        if (file.exists()) {
            try (FileInputStream in = new FileInputStream(file)) {
                Properties props = new Properties();
                props.load(in);
                String k = props.getProperty("gemini.api.key");
                String m = props.getProperty("gemini.model");
                if (k != null && !k.trim().isEmpty()) this.apiKey = k.trim();
                if (m != null && !m.trim().isEmpty()) this.modelName = normalizeModelName(m.trim());
                log.info("Loaded MedPlus AI configuration from {}", CONFIG_FILE_NAME);
            } catch (Exception e) {
                log.error("Failed to load {}", CONFIG_FILE_NAME, e);
            }
        }
    }

    private void saveToPropertiesFile() {
        File file = new File(CONFIG_FILE_NAME);
        try (FileOutputStream out = new FileOutputStream(file)) {
            Properties props = new Properties();
            if (this.modelName != null) {
                props.setProperty("gemini.model", this.modelName);
            }
            props.store(out, "MedPulse AI Runtime Model Configuration");
            log.info("Saved MedPlus AI model configuration to {}", CONFIG_FILE_NAME);
        } catch (Exception e) {
            log.error("Failed to save {}", CONFIG_FILE_NAME, e);
        }
    }
}
