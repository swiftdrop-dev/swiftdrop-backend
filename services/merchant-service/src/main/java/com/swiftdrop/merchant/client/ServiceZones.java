package com.swiftdrop.merchant.client;

import java.util.Locale;
import java.util.Set;

/**
 * Maps a Sri Lankan district (or city) to a pricing zone code. Mirrors the booking form's
 * mapDistrictToZoneCode so merchant orders are priced the same way as customer bookings.
 */
public final class ServiceZones {

    static final String COLOMBO = "ZONE_WP_COLOMBO";
    static final String SUBURB = "ZONE_WP_SUBURB";
    static final String KANDY = "ZONE_CP_KANDY";
    static final String GALLE = "ZONE_SP_GALLE";

    private static final Set<String> CENTRAL_AND_REST = Set.of("kandy", "matale", "nuwara eliya", "kurunegala",
            "kegalle", "anuradhapura", "polonnaruwa", "badulla", "monaragala", "jaffna", "kilinochchi", "mannar",
            "vavuniya", "mullaitivu", "batticaloa", "ampara", "trincomalee", "puttalam");
    private static final Set<String> SOUTHERN = Set.of("galle", "matara", "hambantota", "ratnapura");

    private ServiceZones() {
    }

    public static String codeFor(String district, String city) {
        String zone = known(district);
        if (zone == null) {
            zone = known(city);
        }
        return zone != null ? zone : COLOMBO;
    }

    private static String known(String place) {
        if (place == null || place.isBlank()) {
            return null;
        }
        String value = place.trim().toLowerCase(Locale.ROOT);
        if (value.equals("colombo")) {
            return COLOMBO;
        }
        if (value.equals("gampaha") || value.equals("kalutara")) {
            return SUBURB;
        }
        if (CENTRAL_AND_REST.contains(value)) {
            return KANDY;
        }
        if (SOUTHERN.contains(value)) {
            return GALLE;
        }
        return null;
    }
}
