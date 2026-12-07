package com.swiftdrop.merchant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.merchant.dto.response.ApiKeyCreatedResponse;
import com.swiftdrop.merchant.dto.response.MerchantResponse;
import com.swiftdrop.merchant.dto.response.MerchantSummaryResponse;
import com.swiftdrop.merchant.entity.Merchant;
import com.swiftdrop.merchant.entity.MerchantContact;
import com.swiftdrop.merchant.entity.enums.ContactType;
import com.swiftdrop.merchant.entity.enums.MerchantStatus;
import com.swiftdrop.merchant.entity.enums.PricingTier;
import com.swiftdrop.merchant.exception.InvalidStateTransitionException;
import com.swiftdrop.merchant.mapper.MerchantMapper;
import com.swiftdrop.merchant.repository.MerchantAuditLogRepository;
import com.swiftdrop.merchant.repository.MerchantDocumentRepository;
import com.swiftdrop.merchant.repository.MerchantOrderRepository;
import com.swiftdrop.merchant.repository.MerchantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantAdminServiceTest {

    @Mock
    private MerchantRepository merchantRepository;

    @Mock
    private MerchantDocumentRepository documentRepository;

    @Mock
    private MerchantAuditLogRepository auditLogRepository;

    @Mock
    private MerchantCredentialService credentialService;

    @Mock
    private OutboxEventService outboxEventService;

    @Mock
    private MerchantOrderRepository merchantOrderRepository;

    @Spy
    private MerchantMapper merchantMapper = new MerchantMapper();

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private MerchantAdminService adminService;

    private UUID merchantId;
    private UUID adminId;

    @BeforeEach
    void setUp() {
        merchantId = UUID.randomUUID();
        adminId = UUID.randomUUID();
    }

    @Test
    @DisplayName("Should approve merchant in SUBMITTED status and generate initial API key and outbox event")
    void testApproveMerchant_Success() {
        Merchant merchant = new Merchant();
        merchant.setId(merchantId);
        merchant.setUserId(UUID.randomUUID());
        merchant.setBusinessName("Test Enterprise");
        merchant.setStatus(MerchantStatus.SUBMITTED);

        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));
        when(merchantRepository.save(any(Merchant.class))).thenAnswer(i -> i.getArgument(0));

        MerchantResponse response = adminService.approveMerchant(merchantId, PricingTier.GOLD, adminId);

        assertThat(response).isNotNull();
        assertThat(response.getStatus()).isEqualTo(MerchantStatus.APPROVED);
        assertThat(response.getPricingTier()).isEqualTo(PricingTier.GOLD);
        assertThat(response.getApprovedBy()).isEqualTo(adminId);

        verify(credentialService).generateApiKey(eq(merchantId), any());
        verify(outboxEventService).publishEvent(eq("Merchant"), eq(merchantId.toString()), eq("MerchantApprovedEvent"), any());
    }

    @Test
    @DisplayName("Should reject merchant and save rejection reason")
    void testRejectMerchant_Success() {
        Merchant merchant = new Merchant();
        merchant.setId(merchantId);
        merchant.setUserId(UUID.randomUUID());
        merchant.setStatus(MerchantStatus.SUBMITTED);

        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));
        when(merchantRepository.save(any(Merchant.class))).thenAnswer(i -> i.getArgument(0));

        MerchantResponse response = adminService.rejectMerchant(merchantId, "Business registration could not be verified", adminId);

        assertThat(response).isNotNull();
        assertThat(response.getStatus()).isEqualTo(MerchantStatus.REJECTED);
        assertThat(response.getRejectionReason()).isEqualTo("Business registration could not be verified");

        verify(outboxEventService).publishEvent(eq("Merchant"), eq(merchantId.toString()), eq("MerchantRejectedEvent"), any());
    }

    @Test
    @DisplayName("Should throw exception when attempting to approve merchant in DRAFT status")
    void testApproveMerchant_InvalidStatus() {
        Merchant merchant = new Merchant();
        merchant.setId(merchantId);
        merchant.setStatus(MerchantStatus.DRAFT);

        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));

        assertThatThrownBy(() -> adminService.approveMerchant(merchantId, PricingTier.STANDARD, adminId))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("Only SUBMITTED or UNDER_REVIEW");
    }

    @Test
    @DisplayName("Should return one-time initialApiKey on approval and omit it from standard merchant mapper")
    void testApproveMerchant_ReturnsInitialApiKeyOnceAndRecordsNotes() {
        Merchant merchant = new Merchant();
        merchant.setId(merchantId);
        merchant.setUserId(UUID.randomUUID());
        merchant.setBusinessName("Verified Corp");
        merchant.setStatus(MerchantStatus.SUBMITTED);

        ApiKeyCreatedResponse createdKey = new ApiKeyCreatedResponse(
                UUID.randomUUID(),
                "sk_live_initial_secret_token",
                "sk_live_initial_",
                "PRODUCTION",
                "Default Production Key",
                "parcels:create,parcels:read,tracking:read",
                null
        );

        when(merchantRepository.findById(merchantId)).thenReturn(Optional.of(merchant));
        when(merchantRepository.save(any(Merchant.class))).thenAnswer(i -> i.getArgument(0));
        when(credentialService.generateApiKey(eq(merchantId), any())).thenReturn(createdKey);

        MerchantResponse approvalResponse = adminService.approveMerchant(
                merchantId, PricingTier.SILVER, "Verified BR with ROC", adminId);

        assertThat(approvalResponse.getInitialApiKey()).isNotNull();
        assertThat(approvalResponse.getInitialApiKey().getRawApiKey()).isEqualTo("sk_live_initial_secret_token");
        assertThat(merchant.getAuditLogs()).anySatisfy(log ->
                assertThat(log.getDetails()).contains("Verified BR with ROC"));

        // Standard GET detail mapping must never expose initialApiKey
        MerchantResponse subsequentDetail = merchantMapper.toMerchantResponse(merchant);
        assertThat(subsequentDetail.getInitialApiKey()).isNull();
    }

    @Test
    @DisplayName("Should populate real order counts and primary contact fields in MerchantSummaryResponse")
    void testGetAllMerchants_PopulatesRealOrderCountsAndContacts() {
        UUID merchantWithOrdersId = UUID.randomUUID();
        Merchant merchantWithOrders = new Merchant();
        merchantWithOrders.setId(merchantWithOrdersId);
        merchantWithOrders.setBusinessName("Busy Store");
        merchantWithOrders.setStatus(MerchantStatus.APPROVED);
        merchantWithOrders.setPricingTier(PricingTier.GOLD);

        MerchantContact primary = new MerchantContact();
        primary.setContactType(ContactType.PRIMARY);
        primary.setName("Nimal Perera");
        primary.setEmail("nimal@busystore.lk");
        primary.setPhone("+94771234567");
        merchantWithOrders.addContact(primary);

        UUID merchantWithoutOrdersId = UUID.randomUUID();
        Merchant merchantWithoutOrders = new Merchant();
        merchantWithoutOrders.setId(merchantWithoutOrdersId);
        merchantWithoutOrders.setBusinessName("New Store");
        merchantWithoutOrders.setStatus(MerchantStatus.SUBMITTED);
        merchantWithoutOrders.setPricingTier(PricingTier.STANDARD);

        PageRequest pageable = PageRequest.of(0, 20);
        when(merchantRepository.findAll(pageable))
                .thenReturn(new PageImpl<>(List.of(merchantWithOrders, merchantWithoutOrders), pageable, 2));
        when(merchantOrderRepository.countOrdersByMerchantIds(List.of(merchantWithOrdersId, merchantWithoutOrdersId)))
                .thenReturn(List.<Object[]>of(new Object[]{merchantWithOrdersId, 5L}));

        Page<MerchantSummaryResponse> result = adminService.getAllMerchants(null, pageable);

        assertThat(result.getContent()).hasSize(2);
        MerchantSummaryResponse busy = result.getContent().get(0);
        assertThat(busy.getOrderCount()).isEqualTo(5L);
        assertThat(busy.getPrimaryContactName()).isEqualTo("Nimal Perera");
        assertThat(busy.getPrimaryContactEmail()).isEqualTo("nimal@busystore.lk");
        assertThat(busy.getPrimaryContactPhone()).isEqualTo("+94771234567");

        MerchantSummaryResponse empty = result.getContent().get(1);
        assertThat(empty.getOrderCount()).isEqualTo(0L);
        assertThat(empty.getPrimaryContactName()).isNull();
        assertThat(empty.getPrimaryContactEmail()).isNull();
    }
}
