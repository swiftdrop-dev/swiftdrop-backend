package com.swiftdrop.merchant.service;

import com.swiftdrop.merchant.dto.request.GenerateApiKeyRequest;
import com.swiftdrop.merchant.dto.response.ApiKeyCreatedResponse;
import com.swiftdrop.merchant.dto.response.MerchantApiCredentialResponse;
import com.swiftdrop.merchant.entity.Merchant;
import com.swiftdrop.merchant.entity.MerchantApiCredential;
import com.swiftdrop.merchant.exception.InvalidStateTransitionException;
import com.swiftdrop.merchant.exception.ResourceNotFoundException;
import com.swiftdrop.merchant.mapper.MerchantMapper;
import com.swiftdrop.merchant.repository.MerchantApiCredentialRepository;
import com.swiftdrop.merchant.repository.MerchantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class MerchantCredentialService {

    private static final Logger log = LoggerFactory.getLogger(MerchantCredentialService.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final MerchantApiCredentialRepository credentialRepository;
    private final MerchantRepository merchantRepository;
    private final MerchantMapper merchantMapper;

    public MerchantCredentialService(MerchantApiCredentialRepository credentialRepository,
                                     MerchantRepository merchantRepository,
                                     MerchantMapper merchantMapper) {
        this.credentialRepository = credentialRepository;
        this.merchantRepository = merchantRepository;
        this.merchantMapper = merchantMapper;
    }

    @Transactional
    public ApiKeyCreatedResponse generateApiKey(UUID merchantId, GenerateApiKeyRequest request) {
        Merchant merchant = merchantRepository.findById(merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Merchant not found: " + merchantId));

        String env = request.getEnvironment() != null && request.getEnvironment().equalsIgnoreCase("SANDBOX")
                ? "SANDBOX" : "PRODUCTION";
        String envPrefix = env.equals("SANDBOX") ? "sk_test_" : "sk_live_";

        byte[] randomBytes = new byte[24];
        SECURE_RANDOM.nextBytes(randomBytes);
        String randomPart = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
        String rawApiKey = envPrefix + randomPart;

        String keyPrefix = rawApiKey.substring(0, Math.min(16, rawApiKey.length()));
        String keyHash = hashKey(rawApiKey);

        MerchantApiCredential credential = new MerchantApiCredential();
        credential.setMerchant(merchant);
        credential.setKeyPrefix(keyPrefix);
        credential.setKeyHash(keyHash);
        credential.setEnvironment(env);
        credential.setLabel(request.getLabel() != null && !request.getLabel().isBlank() ? request.getLabel().trim() : "Default API Key");
        credential.setScopes(request.getScopes() != null && !request.getScopes().isBlank() ? request.getScopes().trim() : "parcels:create,parcels:read,tracking:read");
        credential.setIsActive(true);

        if (request.getExpiresAt() != null) {
            if (!request.getExpiresAt().isAfter(Instant.now())) {
                throw new IllegalArgumentException("Expiration timestamp must be in the future");
            }
            credential.setExpiresAt(request.getExpiresAt());
        } else if (request.getExpiresInDays() != null && request.getExpiresInDays() > 0) {
            credential.setExpiresAt(Instant.now().plus(request.getExpiresInDays(), ChronoUnit.DAYS));
        }

        MerchantApiCredential saved = credentialRepository.save(credential);
        log.info("Generated new API key [id={}, prefix={}, env={}] for merchant {}",
                saved.getId(), keyPrefix, env, merchantId);

        return new ApiKeyCreatedResponse(
                saved.getId(),
                rawApiKey,
                keyPrefix,
                env,
                saved.getLabel(),
                saved.getScopes(),
                saved.getExpiresAt()
        );
    }

    @Transactional(readOnly = true)
    public List<MerchantApiCredentialResponse> listCredentials(UUID merchantId) {
        return credentialRepository.findByMerchantId(merchantId).stream()
                .map(merchantMapper::toApiCredentialResponse)
                .collect(Collectors.toList());
    }

    @Transactional
    public void revokeCredential(UUID merchantId, UUID credentialId, UUID revokedBy, String reason) {
        MerchantApiCredential credential = credentialRepository.findById(credentialId)
                .orElseThrow(() -> new ResourceNotFoundException("Credential not found: " + credentialId));

        if (!credential.getMerchant().getId().equals(merchantId)) {
            throw new ResourceNotFoundException("Credential does not belong to merchant: " + merchantId);
        }

        credential.setIsActive(false);
        credential.setRevokedAt(Instant.now());
        credential.setRevokedBy(revokedBy);
        credential.setRevocationReason(reason != null ? reason : "Revoked by user");
        credentialRepository.save(credential);

        log.info("Revoked API key [id={}, prefix={}] for merchant {}", credentialId, credential.getKeyPrefix(), merchantId);
    }

    @Transactional
    public ApiKeyCreatedResponse rotateCredential(UUID merchantId, UUID credentialId, UUID rotatedBy, Instant requestedExpiresAt) {
        MerchantApiCredential existing = credentialRepository.findById(credentialId)
                .orElseThrow(() -> new ResourceNotFoundException("Credential not found: " + credentialId));

        if (!existing.getMerchant().getId().equals(merchantId)) {
            throw new ResourceNotFoundException("Credential does not belong to merchant: " + merchantId);
        }

        if (!Boolean.TRUE.equals(existing.getIsActive()) || existing.getRevokedAt() != null) {
            throw new InvalidStateTransitionException("Cannot rotate a revoked or inactive API credential: " + credentialId);
        }

        Instant now = Instant.now();
        Instant nextExpiry = requestedExpiresAt != null ? requestedExpiresAt : now.plus(90, ChronoUnit.DAYS);
        if (!nextExpiry.isAfter(now)) {
            throw new IllegalArgumentException("Expiration timestamp must be in the future");
        }

        String env = "SANDBOX".equalsIgnoreCase(existing.getEnvironment()) ? "SANDBOX" : "PRODUCTION";
        String envPrefix = "SANDBOX".equals(env) ? "sk_test_" : "sk_live_";

        byte[] randomBytes = new byte[24];
        SECURE_RANDOM.nextBytes(randomBytes);
        String randomPart = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
        String rawApiKey = envPrefix + randomPart;
        String keyPrefix = rawApiKey.substring(0, Math.min(16, rawApiKey.length()));
        String keyHash = hashKey(rawApiKey);

        MerchantApiCredential replacement = new MerchantApiCredential();
        replacement.setMerchant(existing.getMerchant());
        replacement.setKeyPrefix(keyPrefix);
        replacement.setKeyHash(keyHash);
        replacement.setEnvironment(env);
        replacement.setLabel(existing.getLabel());
        replacement.setScopes(existing.getScopes());
        replacement.setIsActive(true);
        replacement.setExpiresAt(nextExpiry);

        MerchantApiCredential savedReplacement = credentialRepository.save(replacement);

        existing.setIsActive(false);
        existing.setRevokedAt(now);
        existing.setRevokedBy(rotatedBy);
        existing.setRevocationReason("Rotated to replacement key " + keyPrefix);
        credentialRepository.save(existing);

        log.info("Atomically rotated API key [oldId={}, newId={}, newPrefix={}, env={}] for merchant {}",
                credentialId, savedReplacement.getId(), keyPrefix, env, merchantId);

        return new ApiKeyCreatedResponse(
                savedReplacement.getId(),
                rawApiKey,
                keyPrefix,
                env,
                savedReplacement.getLabel(),
                savedReplacement.getScopes(),
                savedReplacement.getExpiresAt()
        );
    }

    @Transactional
    public Optional<MerchantApiCredential> findValidCredential(String rawApiKey) {
        if (rawApiKey == null || rawApiKey.isBlank()) {
            return Optional.empty();
        }

        String keyHash = hashKey(rawApiKey);
        Optional<MerchantApiCredential> credentialOpt = credentialRepository.findByKeyHash(keyHash);

        if (credentialOpt.isEmpty()) {
            return Optional.empty();
        }

        MerchantApiCredential credential = credentialOpt.get();
        if (!Boolean.TRUE.equals(credential.getIsActive())) {
            return Optional.empty();
        }

        if (credential.getExpiresAt() != null && credential.getExpiresAt().isBefore(Instant.now())) {
            return Optional.empty();
        }

        // Record last used timestamp
        credential.setLastUsedAt(Instant.now());
        credentialRepository.save(credential);

        return Optional.of(credential);
    }

    @Transactional
    public Optional<Merchant> validateApiKey(String rawApiKey) {
        return findValidCredential(rawApiKey)
                .map(MerchantApiCredential::getMerchant)
                .filter(m -> m.getStatus() == com.swiftdrop.merchant.entity.enums.MerchantStatus.APPROVED
                        || m.getStatus() == com.swiftdrop.merchant.entity.enums.MerchantStatus.ACTIVE);
    }

    private String hashKey(String rawKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawKey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
