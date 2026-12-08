package com.medpulse.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ScheduleSlotParser {

    private static final int SLOT_MINUTES = 30;
    private static final DateTimeFormatter SLOT_FORMAT = DateTimeFormatter.ofPattern("hh:mm a", Locale.ENGLISH);
    private static final Pattern TIME_RANGE_PATTERN = Pattern.compile(
            "(\\d{1,2}:\\d{2}\\s*(?:AM|PM))\\s*-\\s*(\\d{1,2}:\\d{2}\\s*(?:AM|PM))",
            Pattern.CASE_INSENSITIVE
    );

    private static final Map<String, DayOfWeek> DAY_MAP = Map.ofEntries(
            Map.entry("mon", DayOfWeek.MONDAY),
            Map.entry("monday", DayOfWeek.MONDAY),
            Map.entry("tue", DayOfWeek.TUESDAY),
            Map.entry("tues", DayOfWeek.TUESDAY),
            Map.entry("tuesday", DayOfWeek.TUESDAY),
            Map.entry("wed", DayOfWeek.WEDNESDAY),
            Map.entry("wednesday", DayOfWeek.WEDNESDAY),
            Map.entry("thu", DayOfWeek.THURSDAY),
            Map.entry("thur", DayOfWeek.THURSDAY),
            Map.entry("thurs", DayOfWeek.THURSDAY),
            Map.entry("thursday", DayOfWeek.THURSDAY),
            Map.entry("fri", DayOfWeek.FRIDAY),
            Map.entry("friday", DayOfWeek.FRIDAY),
            Map.entry("sat", DayOfWeek.SATURDAY),
            Map.entry("saturday", DayOfWeek.SATURDAY),
            Map.entry("sun", DayOfWeek.SUNDAY),
            Map.entry("sunday", DayOfWeek.SUNDAY)
    );

    private ScheduleSlotParser() {}

    public static boolean isDoctorAvailableOnDay(String availableDays, LocalDate date) {
        if (availableDays == null || availableDays.isBlank()) {
            return true;
        }
        String norm = availableDays.trim().toLowerCase(Locale.ENGLISH);
        if (norm.contains("all") || norm.contains("daily") || norm.contains("24/7")) {
            return true;
        }

        DayOfWeek target = date.getDayOfWeek();
        Set<DayOfWeek> allowed = EnumSet.noneOf(DayOfWeek.class);

        for (String part : norm.split(",")) {
            String trimmed = part.trim();
            if (trimmed.contains("-")) {
                String[] bounds = trimmed.split("-");
                if (bounds.length == 2) {
                    DayOfWeek start = parseDayToken(bounds[0].trim());
                    DayOfWeek end = parseDayToken(bounds[1].trim());
                    if (start != null && end != null) {
                        int s = start.getValue();
                        int e = end.getValue();
                        int cur = s;
                        for (int i = 0; i < 7; i++) {
                            allowed.add(DayOfWeek.of(cur));
                            if (cur == e) break;
                            cur = (cur % 7) + 1;
                        }
                    }
                }
            } else {
                DayOfWeek single = parseDayToken(trimmed);
                if (single != null) {
                    allowed.add(single);
                }
            }
        }

        return allowed.isEmpty() || allowed.contains(target);
    }

    public static List<String> generateSlotsForSchedule(String availableTimeSlots) {
        List<String> slots = new ArrayList<>();
        if (availableTimeSlots != null && !availableTimeSlots.isBlank()) {
            Matcher matcher = TIME_RANGE_PATTERN.matcher(availableTimeSlots);
            while (matcher.find()) {
                LocalTime start = parseTimeToken(matcher.group(1));
                LocalTime end = parseTimeToken(matcher.group(2));
                if (start != null && end != null && start.isBefore(end)) {
                    LocalTime cursor = start;
                    while (cursor.plusMinutes(SLOT_MINUTES).compareTo(end) <= 0) {
                        String formatted = cursor.format(SLOT_FORMAT).toUpperCase(Locale.ENGLISH);
                        if (!slots.contains(formatted)) {
                            slots.add(formatted);
                        }
                        cursor = cursor.plusMinutes(SLOT_MINUTES);
                    }
                }
            }
        }

        if (slots.isEmpty()) {
            return List.of(
                    "09:00 AM", "09:30 AM", "10:00 AM", "10:30 AM",
                    "11:00 AM", "11:30 AM", "12:00 PM", "12:30 PM",
                    "04:00 PM", "04:30 PM", "05:00 PM", "05:30 PM", "06:00 PM"
            );
        }
        return slots;
    }

    public static LocalTime parseTimeToken(String token) {
        if (token == null || token.isBlank()) return null;
        String clean = token.trim().toUpperCase(Locale.ENGLISH).replaceAll("\\s+", " ");
        List<DateTimeFormatter> formatters = List.of(
                DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH),
                DateTimeFormatter.ofPattern("hh:mm a", Locale.ENGLISH)
        );
        for (DateTimeFormatter fmt : formatters) {
            try {
                return LocalTime.parse(clean, fmt);
            } catch (DateTimeParseException ignored) {}
        }
        return null;
    }

    public static String normalizeSlotString(String slot) {
        LocalTime parsed = parseTimeToken(slot);
        if (parsed == null) {
            return slot != null ? slot.trim().toUpperCase(Locale.ENGLISH) : "";
        }
        return parsed.format(SLOT_FORMAT).toUpperCase(Locale.ENGLISH);
    }

    private static DayOfWeek parseDayToken(String token) {
        if (token == null || token.isBlank()) return null;
        String cleaned = token.replaceAll("[^a-z]", "");
        return DAY_MAP.get(cleaned);
    }
}
