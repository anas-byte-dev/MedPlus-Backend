package com.medpulse.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.*;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
@Slf4j
public class JwtUtils {

    private static final long SUPABASE_CACHE_TTL_MS = 120_000L;
    private static final int MAX_CACHE_ENTRIES = 500;

    @Value("${medpulse.jwt.secret:}")
    private String jwtSecret;

    @Value("${medpulse.jwt.expiration-ms:86400000}")
    private long jwtExpirationMs;

    @Value("${medpulse.supabase.url:}")
    private String supabaseUrl;

    @Value("${medpulse.supabase.anon-key:}")
    private String supabaseAnonKey;

    private SecretKey signingKey;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, VerifiedSupabaseSession> supabaseTokenCache = new ConcurrentHashMap<>();

    private record VerifiedSupabaseSession(String email, long expiresAtMs) {}

    @PostConstruct
    public void init() {
        if (jwtSecret == null || jwtSecret.isBlank()) {
            byte[] randomBytes = new byte[64];
            new SecureRandom().nextBytes(randomBytes);
            this.signingKey = Keys.hmacShaKeyFor(randomBytes);
            log.warn("JWT_SECRET not configured; generated ephemeral HS512 key for current runtime.");
        } else {
            try {
                byte[] decoded = Decoders.BASE64.decode(jwtSecret.trim());
                if (decoded.length >= 32) {
                    this.signingKey = Keys.hmacShaKeyFor(decoded);
                    return;
                }
            } catch (Exception ignored) {
                // Fall back to UTF-8 secret bytes if not Base64
            }
            byte[] rawBytes = jwtSecret.trim().getBytes(StandardCharsets.UTF_8);
            if (rawBytes.length < 32) {
                try {
                    rawBytes = MessageDigest.getInstance("SHA-256").digest(rawBytes);
                } catch (Exception e) {
                    throw new IllegalStateException("Unable to initialize JWT signing key", e);
                }
            }
            this.signingKey = Keys.hmacShaKeyFor(rawBytes);
        }
    }

    private SecretKey key() {
        if (signingKey == null) {
            init();
        }
        return signingKey;
    }

    public String generateJwtToken(Authentication authentication) {
        UserDetailsImpl userPrincipal = (UserDetailsImpl) authentication.getPrincipal();

        return Jwts.builder()
                .subject(userPrincipal.getUsername())
                .claim("id", userPrincipal.getId())
                .claim("fullName", userPrincipal.getFullName())
                .claim("role", userPrincipal.getAuthorities().iterator().next().getAuthority())
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + jwtExpirationMs))
                .signWith(key())
                .compact();
    }

    public String getUserNameFromJwtToken(String token) {
        return Jwts.parser()
                .verifyWith(key())
                .build()
                .parseSignedClaims(token)
                .getPayload()
                .getSubject();
    }

    public String extractEmailFromToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            return getUserNameFromJwtToken(token);
        } catch (Exception e) {
            VerifiedSupabaseSession verified = verifySupabaseToken(token);
            return verified != null ? verified.email() : null;
        }
    }

    public boolean isLocalJwtToken(String authToken) {
        if (authToken == null || authToken.isBlank()) {
            return false;
        }
        try {
            Jwts.parser().verifyWith(key()).build().parseSignedClaims(authToken);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean validateJwtToken(String authToken) {
        if (authToken == null || authToken.isBlank()) {
            return false;
        }
        if (isLocalJwtToken(authToken)) {
            return true;
        }
        return verifySupabaseToken(authToken) != null;
    }

    /**
     * Cryptographically validates a Supabase access token via Supabase Auth (/auth/v1/user)
     * rather than trusting unverified base64 JWT claims.
     */
    private VerifiedSupabaseSession verifySupabaseToken(String token) {
        if (supabaseUrl == null || supabaseUrl.isBlank() || supabaseAnonKey == null || supabaseAnonKey.isBlank()) {
            return null;
        }

        String tokenKey = sha256(token);
        long now = System.currentTimeMillis();
        VerifiedSupabaseSession cached = supabaseTokenCache.get(tokenKey);
        if (cached != null) {
            if (cached.expiresAtMs() > now) {
                return cached;
            }
            supabaseTokenCache.remove(tokenKey);
        }

        try {
            String normalizedBase = supabaseUrl.endsWith("/")
                    ? supabaseUrl.substring(0, supabaseUrl.length() - 1)
                    : supabaseUrl;

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(normalizedBase + "/auth/v1/user"))
                    .header("apikey", supabaseAnonKey.trim())
                    .header("Authorization", "Bearer " + token)
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                log.debug("Supabase token verification rejected with HTTP {}", resp.statusCode());
                return null;
            }

            JsonNode userNode = objectMapper.readTree(resp.body());
            String email = userNode.path("email").asText("");
            String confirmedAt = userNode.path("email_confirmed_at").asText("");
            if (email.isBlank() || confirmedAt.isBlank()) {
                log.warn("Supabase token rejected: missing email or unconfirmed email");
                return null;
            }

            long jwtExpMs = extractUnverifiedExpMs(token);
            long cacheUntil = jwtExpMs > now
                    ? Math.min(jwtExpMs, now + SUPABASE_CACHE_TTL_MS)
                    : now + SUPABASE_CACHE_TTL_MS;

            if (supabaseTokenCache.size() >= MAX_CACHE_ENTRIES) {
                supabaseTokenCache.entrySet().removeIf(entry -> entry.getValue().expiresAtMs() <= now);
                if (supabaseTokenCache.size() >= MAX_CACHE_ENTRIES) {
                    supabaseTokenCache.clear();
                }
            }

            VerifiedSupabaseSession session = new VerifiedSupabaseSession(email.trim().toLowerCase(), cacheUntil);
            supabaseTokenCache.put(tokenKey, session);
            return session;
        } catch (Exception ex) {
            log.debug("Supabase token verification failed: {}", ex.getMessage());
            return null;
        }
    }

    private long extractUnverifiedExpMs(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length >= 2) {
                String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
                JsonNode node = objectMapper.readTree(payload);
                if (node.has("exp")) {
                    return node.get("exp").asLong() * 1000L;
                }
            }
        } catch (Exception ignored) {}
        return 0L;
    }

    private String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(hash);
        } catch (Exception e) {
            return Integer.toHexString(value.hashCode());
        }
    }
}
