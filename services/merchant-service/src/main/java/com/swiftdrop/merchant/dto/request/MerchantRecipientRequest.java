package com.swiftdrop.merchant.dto.request;

public record MerchantRecipientRequest(
        String name,
        String phone,
        @jakarta.validation.constraints.Email(message = "Recipient email must be a valid email address")
        @jakarta.validation.constraints.Size(max = 254, message = "Recipient email must be at most 254 characters")
        String email
) {
    /** Without an email (order responses do not echo it). */
    public MerchantRecipientRequest(String name, String phone) {
        this(name, phone, null);
    }
}
