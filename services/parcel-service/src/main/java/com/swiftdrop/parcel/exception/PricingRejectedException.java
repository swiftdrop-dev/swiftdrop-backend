package com.swiftdrop.parcel.exception;

/**
 * Pricing-service refused the booking's input (unknown zone, unpriced route, invalid weight): the caller's
 * mistake, answered with 400. Not an outage (D15); {@link PricingUnavailableException} is for those.
 */
public class PricingRejectedException extends RuntimeException {
    public PricingRejectedException(String message) {
        super(message);
    }
}
