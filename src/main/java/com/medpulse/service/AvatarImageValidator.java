package com.medpulse.service;

import com.medpulse.exception.BadRequestException;

public final class AvatarImageValidator {

    private static final int MAX_DATA_URL_LENGTH = 360_000;
    private static final int MAX_HTTPS_URL_LENGTH = 2000;

    private AvatarImageValidator() {}

    /**
     * Validates and normalizes an uploaded avatar/profile photo string.
     * Blank strings clear the photo (return null). Only raster data URIs
     * (PNG, JPEG, WEBP) or HTTPS URLs are accepted; SVG/script payloads are rejected.
     */
    public static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase();

        if (lower.startsWith("data:image/jpeg;base64,")
                || lower.startsWith("data:image/jpg;base64,")
                || lower.startsWith("data:image/png;base64,")
                || lower.startsWith("data:image/webp;base64,")) {
            if (trimmed.length() > MAX_DATA_URL_LENGTH) {
                throw new BadRequestException("Profile photo size is too large. Please upload an image under 250 KB.");
            }
            return trimmed;
        }

        if (lower.startsWith("https://")) {
            if (trimmed.length() > MAX_HTTPS_URL_LENGTH) {
                throw new BadRequestException("Image URL is too long.");
            }
            return trimmed;
        }

        throw new BadRequestException("Profile photo must be a PNG, JPEG, or WebP image (or an HTTPS URL).");
    }
}
