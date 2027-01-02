package com.swiftdrop.merchant.client;

import java.util.Locale;
import java.util.Set;
import java.util.Optional;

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

    /** The pricing zone of one of Sri Lanka's 25 districts, if it is one. */
    public static Optional<String> zoneOf(String district) {
        return Optional.ofNullable(known(district));
    }

    /**
     * The pricing zone for an order address. The district must be one of Sri Lanka's 25 districts: an unknown
     * or missing district is refused (D20), never priced as Colombo.
     */
    public static String codeFor(String field, String district) {
        return zoneOf(district).orElseThrow(() -> new IllegalArgumentException(field + ".district "
                + (district == null || district.isBlank() ? "is required" : "'" + district.trim() + "' is not a Sri Lankan district")
                + ": use one of the 25 districts (e.g. Colombo, Gampaha, Kandy, Galle)"));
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
