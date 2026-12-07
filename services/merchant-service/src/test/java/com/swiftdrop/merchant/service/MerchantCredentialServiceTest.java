package com.swiftdrop.merchant.service;

import com.swiftdrop.merchant.dto.request.GenerateApiKeyRequest;
import com.swiftdrop.merchant.dto.response.ApiKeyCreatedResponse;
import com.swiftdrop.merchant.entity.Merchant;
import com.swiftdrop.merchant.entity.MerchantApiCredential;
import com.swiftdrop.merchant.exception.InvalidStateTransitionException;
import com.swiftdrop.merchant.mapper.MerchantMapper;
import com.swiftdrop.merchant.repository.MerchantApiCredentialRepository;
import com.swiftdrop.merchant.repository.MerchantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantCredentialServiceTest {

    @Mock
    private MerchantApiCredentialRepository credentialRepository;

    @Mock
    private MerchantRepository merchantRepository;

    @Spy
    private MerchantMapper merchantMapper = new MerchantMapper();

    @InjectMocks
    private MerchantCredentialService credentialService;

    private UUID merchantId;
    private Merchant merchant;

    @BeforeEach
    void setUp() {
        merchantId = UUID.randomUUID();
        merchant = new Merchant();
        merchant.setId(merchantId);
        merchant.setBusinessName("Acme Global");
    }

    @Test
    @DisplayName("Should generate secure API key with sk_live_ prefix and return raw key")
    void testGenerateApiKey_Production() {
        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));
        when(credentialRepository.save(any(MerchantApiCredential.class))).thenAnswer(i -> {
            MerchantApiCredential c = i.getArgument(0);
            c.setId(UUID.randomUUID());
            return c;
        });

        GenerateApiKeyRequest request = new GenerateApiKeyRequest();
        request.setLabel("Main Production Key");
        request.setEnvironment("PRODUCTION");

        ApiKeyCreatedResponse response = credentialService.generateApiKey(merchantId, request);

        assertThat(response).isNotNull();
        assertThat(response.getRawApiKey()).startsWith("sk_live_");
        assertThat(response.getKeyPrefix()).startsWith("sk_live_");
        assertThat(response.getEnvironment()).isEqualTo("PRODUCTION");

        verify(credentialRepository).save(any(MerchantApiCredential.class));
    }

    @Test
    @DisplayName("Should generate sandbox API key with sk_test_ prefix")
    void testGenerateApiKey_Sandbox() {
        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));
        when(credentialRepository.save(any(MerchantApiCredential.class))).thenAnswer(i -> {
            MerchantApiCredential c = i.getArgument(0);
            c.setId(UUID.randomUUID());
            return c;
        });

        GenerateApiKeyRequest request = new GenerateApiKeyRequest();
        request.setLabel("Sandbox Key");
        request.setEnvironment("SANDBOX");

        ApiKeyCreatedResponse response = credentialService.generateApiKey(merchantId, request);

        assertThat(response).isNotNull();
        assertThat(response.getRawApiKey()).startsWith("sk_test_");
        assertThat(response.getKeyPrefix()).startsWith("sk_test_");
        assertThat(response.getEnvironment()).isEqualTo("SANDBOX");
    }

    @Test
    @DisplayName("Should revoke API key and mark inactive")
    void testRevokeCredential() {
        UUID credentialId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();

        MerchantApiCredential cred = new MerchantApiCredential();
        cred.setId(credentialId);
        cred.setMerchant(merchant);
        cred.setIsActive(true);

        when(credentialRepository.findById(credentialId)).thenReturn(Optional.of(cred));

        credentialService.revokeCredential(merchantId, credentialId, adminId, "Suspected compromise");

        assertThat(cred.getIsActive()).isFalse();
        assertThat(cred.getRevokedBy()).isEqualTo(adminId);
        assertThat(cred.getRevocationReason()).isEqualTo("Suspected compromise");
        verify(credentialRepository).save(cred);
    }

    @Test
    @DisplayName("Should preserve requested scopes and explicit expiresAt when generating API key")
    void testGenerateApiKey_PreservesScopesAndExpiresAt() {
        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));
        when(credentialRepository.save(any(MerchantApiCredential.class))).thenAnswer(i -> {
            MerchantApiCredential c = i.getArgument(0);
            c.setId(UUID.randomUUID());
            return c;
        });

        Instant customExpiry = Instant.now().plus(30, ChronoUnit.DAYS);
        GenerateApiKeyRequest request = new GenerateApiKeyRequest();
        request.setLabel("Orders Integration");
        request.setEnvironment("PRODUCTION");
        request.setScopes("orders:read,orders:write");
        request.setExpiresAt(customExpiry);

        ApiKeyCreatedResponse response = credentialService.generateApiKey(merchantId, request);

        assertThat(response.getLabel()).isEqualTo("Orders Integration");
        assertThat(response.getScopes()).isEqualTo("orders:read,orders:write");
        assertThat(response.getExpiresAt()).isEqualTo(customExpiry);
    }

    @Test
    @DisplayName("Should atomically rotate active credential, preserve metadata, and revoke old key")
    void testRotateCredential_Success() {
        UUID oldId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant requestedExpiry = Instant.now().plus(60, ChronoUnit.DAYS);

        MerchantApiCredential existing = new MerchantApiCredential();
        existing.setId(oldId);
        existing.setMerchant(merchant);
        existing.setKeyPrefix("sk_live_old12345");
        existing.setEnvironment("PRODUCTION");
        existing.setLabel("ERP Sync Key");
        existing.setScopes("orders:read,orders:write");
        existing.setIsActive(true);

        when(credentialRepository.findById(oldId)).thenReturn(Optional.of(existing));
        when(credentialRepository.save(any(MerchantApiCredential.class))).thenAnswer(i -> {
            MerchantApiCredential c = i.getArgument(0);
            if (c.getId() == null) {
                c.setId(UUID.randomUUID());
            }
            return c;
        });

        ApiKeyCreatedResponse rotated = credentialService.rotateCredential(merchantId, oldId, userId, requestedExpiry);

        assertThat(rotated.getId()).isNotNull().isNotEqualTo(oldId);
        assertThat(rotated.getRawApiKey()).startsWith("sk_live_");
        assertThat(rotated.getLabel()).isEqualTo("ERP Sync Key");
        assertThat(rotated.getScopes()).isEqualTo("orders:read,orders:write");
        assertThat(rotated.getExpiresAt()).isEqualTo(requestedExpiry);

        assertThat(existing.getIsActive()).isFalse();
        assertThat(existing.getRevokedAt()).isNotNull();
        assertThat(existing.getRevokedBy()).isEqualTo(userId);
        verify(credentialRepository, times(2)).save(any(MerchantApiCredential.class));
    }

    @Test
    @DisplayName("Should reject rotation of an already revoked credential")
    void testRotateCredential_FailsWhenRevoked() {
        UUID oldId = UUID.randomUUID();
        MerchantApiCredential revoked = new MerchantApiCredential();
        revoked.setId(oldId);
        revoked.setMerchant(merchant);
        revoked.setIsActive(false);
        revoked.setRevokedAt(Instant.now().minus(1, ChronoUnit.HOURS));

        when(credentialRepository.findById(oldId)).thenReturn(Optional.of(revoked));

        assertThatThrownBy(() -> credentialService.rotateCredential(merchantId, oldId, UUID.randomUUID(), null))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("Cannot rotate a revoked or inactive");

        verify(credentialRepository, never()).save(any());
    }

    @Test
    @DisplayName("Should leave old credential active if saving replacement fails")
    void testRotateCredential_OldKeyRemainsActiveOnFailure() {
        UUID oldId = UUID.randomUUID();
        MerchantApiCredential existing = new MerchantApiCredential();
        existing.setId(oldId);
        existing.setMerchant(merchant);
        existing.setEnvironment("PRODUCTION");
        existing.setLabel("Primary Key");
        existing.setScopes("orders:read");
        existing.setIsActive(true);

        when(credentialRepository.findById(oldId)).thenReturn(Optional.of(existing));
        when(credentialRepository.save(any(MerchantApiCredential.class)))
                .thenThrow(new RuntimeException("Simulated DB failure"));

        assertThatThrownBy(() -> credentialService.rotateCredential(merchantId, oldId, UUID.randomUUID(), null))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Simulated DB failure");

        assertThat(existing.getIsActive()).isTrue();
        assertThat(existing.getRevokedAt()).isNull();
    }
}
