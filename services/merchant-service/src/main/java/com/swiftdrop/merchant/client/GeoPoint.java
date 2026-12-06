package com.swiftdrop.merchant.client;

import java.math.BigDecimal;

/** A map pin (D13). Valid only as a full pair inside Sri Lanka's bounding box, the same rule parcel-service applies. */
public record GeoPoint(BigDecimal latitude, BigDecimal longitude) {

    private static final BigDecimal MIN_LAT = new BigDecimal("5.8");
    private static final BigDecimal MAX_LAT = new BigDecimal("10.0");
    private static final BigDecimal MIN_LNG = new BigDecimal("79.4");
    private static final BigDecimal MAX_LNG = new BigDecimal("82.0");

    public boolean isInSriLanka() {
        return latitude != null && longitude != null
                && latitude.compareTo(MIN_LAT) >= 0 && latitude.compareTo(MAX_LAT) <= 0
                && longitude.compareTo(MIN_LNG) >= 0 && longitude.compareTo(MAX_LNG) <= 0;
    }
}
