package com.swiftdrop.merchant.controller;

import com.swiftdrop.merchant.dto.response.MerchantDocumentResponse;
import com.swiftdrop.merchant.entity.enums.DocumentType;
import com.swiftdrop.merchant.exception.GlobalExceptionHandler;
import com.swiftdrop.merchant.security.SecurityUtils;
import com.swiftdrop.merchant.security.UserPrincipal;
import com.swiftdrop.merchant.service.MerchantDocumentFileService;
import com.swiftdrop.merchant.service.MerchantOnboardingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MerchantDocumentFileControllerTest {

    @Mock MerchantOnboardingService onboardingService;
    @Mock MerchantDocumentFileService fileService;

    MockMvc mockMvc;
    UUID ownerUserId = UUID.randomUUID();
    UUID merchantId = UUID.randomUUID();
    SecurityUtils.MerchantOwnerLookup previousLookup;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new MerchantOnboardingController(onboardingService, fileService))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        previousLookup = com.swiftdrop.merchant.security.OwnerLookupTestSupport.current();
        SecurityUtils.bindMerchantOwnerLookup(id -> id.equals(merchantId) ? Optional.of(ownerUserId) : Optional.empty());
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        SecurityUtils.bindMerchantOwnerLookup(previousLookup);
    }

    @Test
    void theOwnerUploadsAFile() throws Exception {
        authenticate(ownerUserId, "ROLE_MERCHANT");
        MerchantDocumentResponse saved = new MerchantDocumentResponse();
        saved.setFileUrl("/api/v1/merchants/onboarding/" + merchantId + "/documents/x/file");
        when(fileService.upload(eq(merchantId), eq(DocumentType.BUSINESS_REGISTRATION), eq("cert.pdf"), any())).thenReturn(saved);

        mockMvc.perform(multipart("/api/v1/merchants/onboarding/{id}/documents/file", merchantId)
                        .file(new MockMultipartFile("file", "cert.pdf", "application/pdf", "%PDF-1.7".getBytes()))
                        .param("documentType", "BUSINESS_REGISTRATION"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.fileUrl").value(saved.getFileUrl()));
    }

    @Test
    void anotherMerchantCannotUploadOrDownload() throws Exception {
        authenticate(UUID.randomUUID(), "ROLE_MERCHANT");
        mockMvc.perform(multipart("/api/v1/merchants/onboarding/{id}/documents/file", merchantId)
                        .file(new MockMultipartFile("file", "cert.pdf", "application/pdf", "%PDF-1.7".getBytes()))
                        .param("documentType", "BUSINESS_REGISTRATION"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/merchants/onboarding/{id}/documents/{doc}/file", merchantId, UUID.randomUUID()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(fileService);
    }

    @Test
    void anUnknownDocumentTypeOrMissingFileIsA400() throws Exception {
        authenticate(ownerUserId, "ROLE_MERCHANT");
        mockMvc.perform(multipart("/api/v1/merchants/onboarding/{id}/documents/file", merchantId)
                        .file(new MockMultipartFile("file", "cert.pdf", "application/pdf", "%PDF-1.7".getBytes()))
                        .param("documentType", "DIRECTOR_ID"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart("/api/v1/merchants/onboarding/{id}/documents/file", merchantId)
                        .param("documentType", "BUSINESS_REGISTRATION"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Choose a document type and a file to upload"));
        verifyNoInteractions(fileService);
    }

    @Test
    void anAdminDownloadsItAsAnAttachmentThatIsNeverSniffed() throws Exception {
        authenticate(UUID.randomUUID(), "ROLE_ADMIN");
        UUID docId = UUID.randomUUID();
        when(fileService.download(merchantId, docId))
                .thenReturn(new MerchantDocumentFileService.StoredFile("cert.pdf", "application/pdf", "%PDF-1.7".getBytes()));
        mockMvc.perform(get("/api/v1/merchants/onboarding/{id}/documents/{doc}/file", merchantId, docId))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/pdf"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment;")))
                .andExpect(content().bytes("%PDF-1.7".getBytes()));
    }

    private static void authenticate(UUID userId, String role) {
        UserPrincipal principal = new UserPrincipal(userId, "user@swiftdrop.test", role);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority(role))));
    }
}
