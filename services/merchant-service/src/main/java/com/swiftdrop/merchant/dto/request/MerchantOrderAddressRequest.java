package com.swiftdrop.merchant.dto.request;

public record MerchantOrderAddressRequest(
        String street,
        String city,
        String district,
        String postalCode,
        /* D13: optional map pin, forwarded to parcel-service as given (a full pair inside Sri Lanka). */
        java.math.BigDecimal latitude,
        java.math.BigDecimal longitude
) {
    public MerchantOrderAddressRequest(String street, String city, String district, String postalCode) {
        this(street, city, district, postalCode, null, null);
    }

    /** The pin, or null when none was given. */
    public com.swiftdrop.merchant.client.GeoPoint point() {
        return latitude == null && longitude == null ? null : new com.swiftdrop.merchant.client.GeoPoint(latitude, longitude);
    }

    public String toFormattedString() {
        StringBuilder sb = new StringBuilder();
        if (street != null && !street.isBlank()) sb.append(street.trim());
        if (city != null && !city.isBlank()) {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(city.trim());
        }
        if (district != null && !district.isBlank()) {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(district.trim());
        }
        if (postalCode != null && !postalCode.isBlank()) {
            if (!sb.isEmpty()) sb.append(" ");
            sb.append(postalCode.trim());
        }
        return sb.toString();
    }
}
