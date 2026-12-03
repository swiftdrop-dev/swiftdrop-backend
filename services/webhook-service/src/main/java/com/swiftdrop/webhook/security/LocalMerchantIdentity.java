package com.swiftdrop.webhook.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("local-webhooks")
public class LocalMerchantIdentity implements MerchantIdentity {
    private final String merchantId;
    public LocalMerchantIdentity(@Value("${webhooks.local.merchant-id}") String merchantId) {
        if (!merchantId.matches("[A-Za-z0-9_-]{1,100}")) throw new IllegalStateException("Invalid local merchant identifier");
        this.merchantId = merchantId;
    }
    @Override public String currentMerchantId() { return merchantId; }
}
