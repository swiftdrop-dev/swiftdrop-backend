package com.swiftdrop.tracking.service;

import java.util.List;
import java.util.regex.Pattern;

import com.swiftdrop.tracking.dto.response.TrackingTimelineItemDto;


public final class PublicLocationRedactor {

    // "18 Temple Road", "No 18 Temple Road", "No. 18/2A Temple Road"
    private static final Pattern STARTS_WITH_HOUSE_NUMBER =
            Pattern.compile("(?i)^\\s*(?:no\\.?\\s*)?\\d+[a-z0-9/-]*\\b.*");

    private PublicLocationRedactor() {
    }

    public static String toArea(String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        String trimmed = location.trim();
        int lastComma = trimmed.lastIndexOf(',');
        if (lastComma >= 0) {
            String area = trimmed.substring(lastComma + 1).trim();
            return area.isEmpty() ? null : area;
        }
        // A single segment is kept only when it does not look like a street address.
        return STARTS_WITH_HOUSE_NUMBER.matcher(trimmed).matches() ? null : trimmed;
    }

    public static TrackingTimelineItemDto redact(TrackingTimelineItemDto item) {
        if (item == null) {
            return null;
        }
        return new TrackingTimelineItemDto(
                item.status(), item.title(), item.description(), item.timestamp(), toArea(item.location()));
    }

    public static List<TrackingTimelineItemDto> redact(List<TrackingTimelineItemDto> items) {
        return items.stream().map(PublicLocationRedactor::redact).toList();
    }
}
