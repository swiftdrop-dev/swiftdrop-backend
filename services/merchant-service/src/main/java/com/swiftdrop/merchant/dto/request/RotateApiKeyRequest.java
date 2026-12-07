package com.swiftdrop.merchant.dto.request;

import java.time.Instant;

public class RotateApiKeyRequest {

    private Instant expiresAt;

    public RotateApiKeyRequest() {
    }

    public RotateApiKeyRequest(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }
}
