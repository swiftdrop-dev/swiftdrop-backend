package com.swiftdrop.parcel.geo;

import java.math.BigDecimal;

/** D13: a map pin is accepted only as a full latitude/longitude pair inside Sri Lanka's bounding box. */
public final class SriLankaLocation {

    public static final BigDecimal MIN_LATITUDE = new BigDecimal("5.8");
    public static final BigDecimal MAX_LATITUDE = new BigDecimal("10.0");
    public static final BigDecimal MIN_LONGITUDE = new BigDecimal("79.4");
    public static final BigDecimal MAX_LONGITUDE = new BigDecimal("82.0");

    private SriLankaLocation() {
    }

    /** True when both are absent, or both are present and inside Sri Lanka. */
    public static boolean isValidPair(BigDecimal latitude, BigDecimal longitude) {
        if (latitude == null && longitude == null) {
            return true;
        }
        if (latitude == null || longitude == null) {
            return false;
        }
        return latitude.compareTo(MIN_LATITUDE) >= 0 && latitude.compareTo(MAX_LATITUDE) <= 0
                && longitude.compareTo(MIN_LONGITUDE) >= 0 && longitude.compareTo(MAX_LONGITUDE) <= 0;
    }
}
