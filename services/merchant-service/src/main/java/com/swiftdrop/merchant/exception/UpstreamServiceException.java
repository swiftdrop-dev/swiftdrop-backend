package com.swiftdrop.merchant.exception;

/** A downstream service (parcel or pricing) could not complete the request. Nothing is persisted. */
public class UpstreamServiceException extends RuntimeException {
    public UpstreamServiceException(String message) {
        super(message);
    }
}
