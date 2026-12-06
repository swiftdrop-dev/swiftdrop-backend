package com.swiftdrop.merchant.controller;

import com.swiftdrop.merchant.dto.ApiResponse;
import com.swiftdrop.merchant.dto.request.AddMerchantAddressRequest;
import com.swiftdrop.merchant.dto.request.RegisterMerchantRequest;
import com.swiftdrop.merchant.dto.request.SetBankAccountRequest;
import com.swiftdrop.merchant.dto.request.UpdateMerchantProfileRequest;
import com.swiftdrop.merchant.dto.request.UpdateWebhookRequest;
import com.swiftdrop.merchant.dto.request.UploadDocumentRequest;
import com.swiftdrop.merchant.dto.response.MerchantAddressResponse;
import com.swiftdrop.merchant.dto.response.MerchantBankAccountResponse;
import com.swiftdrop.merchant.dto.response.MerchantDocumentResponse;
import com.swiftdrop.merchant.dto.response.MerchantResponse;
import com.swiftdrop.merchant.security.SecurityUtils;
import com.swiftdrop.merchant.entity.enums.DocumentType;
import com.swiftdrop.merchant.service.MerchantDocumentFileService;
import com.swiftdrop.merchant.service.MerchantOnboardingService;
import jakarta.validation.Valid;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/merchants/onboarding")
public class MerchantOnboardingController {

    private final MerchantOnboardingService onboardingService;
    private final MerchantDocumentFileService documentFileService;

    public MerchantOnboardingController(MerchantOnboardingService onboardingService,
                                        MerchantDocumentFileService documentFileService) {
        this.documentFileService = documentFileService;
        this.onboardingService = onboardingService;
    }

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<MerchantResponse>> register(@Valid @RequestBody RegisterMerchantRequest request) {
        UUID userId = SecurityUtils.requireCurrentUserId();
        MerchantResponse response = onboardingService.registerMerchant(userId, request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Merchant registered successfully in DRAFT status", response));
    }

    @GetMapping("/me")
    public ResponseEntity<ApiResponse<MerchantResponse>> getMyProfile() {
        UUID userId = SecurityUtils.requireCurrentUserId();
        MerchantResponse response = onboardingService.getMerchantByUserId(userId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<MerchantResponse>> getById(@PathVariable("id") UUID id) {
        SecurityUtils.requireMerchantAccess(id);
        MerchantResponse response = onboardingService.getMerchantById(id);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PutMapping("/{id}/profile")
    public ResponseEntity<ApiResponse<MerchantResponse>> updateProfile(
            @PathVariable("id") UUID id,
            @Valid @RequestBody UpdateMerchantProfileRequest request) {
        SecurityUtils.requireMerchantAccess(id);
        MerchantResponse response = onboardingService.updateProfile(id, request);
        return ResponseEntity.ok(ApiResponse.success("Profile updated successfully", response));
    }

    @PostMapping("/{id}/addresses")
    public ResponseEntity<ApiResponse<MerchantAddressResponse>> addAddress(
            @PathVariable("id") UUID id,
            @Valid @RequestBody AddMerchantAddressRequest request) {
        SecurityUtils.requireMerchantAccess(id);
        MerchantAddressResponse response = onboardingService.addAddress(id, request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Pickup address added successfully", response));
    }

    @PutMapping("/{id}/bank-account")
    public ResponseEntity<ApiResponse<MerchantBankAccountResponse>> setBankAccount(
            @PathVariable("id") UUID id,
            @Valid @RequestBody SetBankAccountRequest request) {
        SecurityUtils.requireMerchantAccess(id);
        MerchantBankAccountResponse response = onboardingService.setBankAccount(id, request);
        return ResponseEntity.ok(ApiResponse.success("Settlement bank account configured successfully", response));
    }

    @PostMapping("/{id}/documents")
    public ResponseEntity<ApiResponse<MerchantDocumentResponse>> uploadDocument(
            @PathVariable("id") UUID id,
            @Valid @RequestBody UploadDocumentRequest request) {
        SecurityUtils.requireMerchantAccess(id);
        MerchantDocumentResponse response = onboardingService.uploadDocument(id, request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("KYC document uploaded successfully", response));
    }

    /** Uploads a KYC document file (PDF, JPEG or PNG, at most 5 MB) from the onboarding console. */
    @PostMapping(value = "/{id}/documents/file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<MerchantDocumentResponse>> uploadDocumentFile(
            @PathVariable("id") UUID id,
            @RequestParam("documentType") DocumentType documentType,
            @RequestParam("file") MultipartFile file) throws IOException {
        SecurityUtils.requireMerchantAccess(id);
        if (file.getSize() > MerchantDocumentFileService.MAX_BYTES) {
            throw new IllegalArgumentException("The document is larger than 5 MB");
        }
        MerchantDocumentResponse response = documentFileService.upload(id, documentType, file.getOriginalFilename(), file.getBytes());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("KYC document uploaded successfully", response));
    }

    /** Downloads an uploaded KYC document file; the merchant who owns it and admins only. */
    @GetMapping("/{id}/documents/{documentId}/file")
    public ResponseEntity<byte[]> downloadDocumentFile(@PathVariable("id") UUID id,
                                                       @PathVariable("documentId") UUID documentId) {
        SecurityUtils.requireMerchantAccess(id);
        MerchantDocumentFileService.StoredFile file = documentFileService.download(id, documentId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.mimeType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(file.fileName(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(file.content());
    }

    @PostMapping("/{id}/submit")
    public ResponseEntity<ApiResponse<MerchantResponse>> submit(@PathVariable("id") UUID id) {
        SecurityUtils.requireMerchantAccess(id);
        MerchantResponse response = onboardingService.submitForVerification(id);
        return ResponseEntity.ok(ApiResponse.success("Merchant profile submitted for administrative verification", response));
    }

    @PutMapping("/{id}/webhook")
    public ResponseEntity<ApiResponse<MerchantResponse>> updateWebhook(
            @PathVariable("id") UUID id,
            @Valid @RequestBody UpdateWebhookRequest request) {
        SecurityUtils.requireMerchantAccess(id);
        MerchantResponse response = onboardingService.updateWebhook(id, request);
        return ResponseEntity.ok(ApiResponse.success("Webhook endpoint updated", response));
    }
}
