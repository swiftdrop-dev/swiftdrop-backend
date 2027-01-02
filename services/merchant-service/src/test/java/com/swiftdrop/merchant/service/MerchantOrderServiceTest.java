package com.swiftdrop.merchant.service;

import com.swiftdrop.merchant.client.ParcelServiceClient;
import com.swiftdrop.merchant.exception.UpstreamServiceException;
import com.swiftdrop.merchant.dto.request.BulkMerchantOrderRequest;
import com.swiftdrop.merchant.dto.request.MerchantOrderAddressRequest;
import com.swiftdrop.merchant.dto.request.MerchantOrderCreateRequest;
import com.swiftdrop.merchant.dto.request.MerchantRecipientRequest;
import com.swiftdrop.merchant.dto.response.BulkMerchantOrderResponse;
import com.swiftdrop.merchant.dto.response.MerchantOrderPageResponse;
import com.swiftdrop.merchant.dto.response.MerchantOrderResponse;
import com.swiftdrop.merchant.entity.Merchant;
import com.swiftdrop.merchant.entity.MerchantApiCredential;
import com.swiftdrop.merchant.entity.MerchantOrder;
import com.swiftdrop.merchant.entity.enums.MerchantStatus;
import com.swiftdrop.merchant.exception.ResourceNotFoundException;
import com.swiftdrop.merchant.exception.UnauthenticatedException;
import com.swiftdrop.merchant.exception.UnauthorizedException;
import com.swiftdrop.merchant.repository.MerchantOrderRepository;
import com.swiftdrop.merchant.repository.MerchantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MerchantOrderServiceTest {

    @Mock
    private MerchantOrderRepository merchantOrderRepository;

    @Mock
    private MerchantRepository merchantRepository;

    @Mock
    private MerchantCredentialService merchantCredentialService;

    @Mock
    private ParcelServiceClient parcelServiceClient;

    @InjectMocks
    private MerchantOrderService merchantOrderService;

    private Merchant approvedMerchant;
    private Merchant pendingMerchant;
    private MerchantApiCredential validCredential;

    @BeforeEach
    void setUp() {
        approvedMerchant = new Merchant();
        approvedMerchant.setId(UUID.randomUUID());
        approvedMerchant.setUserId(UUID.randomUUID());
        approvedMerchant.setBusinessName("Acme Global");
        approvedMerchant.setStatus(MerchantStatus.APPROVED);

        pendingMerchant = new Merchant();
        pendingMerchant.setId(UUID.randomUUID());
        pendingMerchant.setUserId(UUID.randomUUID());
        pendingMerchant.setBusinessName("Pending Store");
        pendingMerchant.setStatus(MerchantStatus.UNDER_REVIEW);

        validCredential = new MerchantApiCredential();
        validCredential.setId(UUID.randomUUID());
        validCredential.setMerchant(approvedMerchant);
        validCredential.setIsActive(true);
    }

    @Test
    void shouldResolveMerchantWithValidApiKey() {
        when(merchantCredentialService.findValidCredential("sk_live_12345"))
                .thenReturn(Optional.of(validCredential));

        Merchant result = merchantOrderService.resolveMerchant("sk_live_12345", null, null);
        assertNotNull(result);
        assertEquals(approvedMerchant.getId(), result.getId());
    }

    @Test
    void shouldFailResolveWithInvalidApiKey() {
        when(merchantCredentialService.findValidCredential("sk_live_bad"))
                .thenReturn(Optional.empty());

        assertThrows(UnauthenticatedException.class, () ->
                merchantOrderService.resolveMerchant("sk_live_bad", null, null));
    }

    @Test
    void shouldFailResolveWithPendingMerchantStatus() {
        MerchantApiCredential pendingCred = new MerchantApiCredential();
        pendingCred.setMerchant(pendingMerchant);
        pendingCred.setIsActive(true);

        when(merchantCredentialService.findValidCredential("sk_live_pending"))
                .thenReturn(Optional.of(pendingCred));

        assertThrows(UnauthorizedException.class, () ->
                merchantOrderService.resolveMerchant("sk_live_pending", null, null));
    }

    @Test
    void shouldResolveMerchantWithCurrentUserId() {
        when(merchantRepository.findByUserId(approvedMerchant.getUserId()))
                .thenReturn(Optional.of(approvedMerchant));

        Merchant result = merchantOrderService.resolveMerchant(null, null, approvedMerchant.getUserId());
        assertNotNull(result);
        assertEquals(approvedMerchant.getId(), result.getId());
    }

    @Test
    void shouldCreateOrderSuccessfullyAndSave() {
        MerchantOrderCreateRequest req = new MerchantOrderCreateRequest();
        req.setRecipientEmail("alice@example.test");
        req.setMerchantOrderRef("ORD-999");
        req.setRecipient(new MerchantRecipientRequest("Alice", "+94770000000"));
        req.setPickupAddress(new MerchantOrderAddressRequest("Pickup St", "Colombo", "Colombo", "10000"));
        req.setDeliveryAddress(new MerchantOrderAddressRequest("Drop St", "Galle", "Galle", "80000"));
        req.setWeightKg(new BigDecimal("1.500"));
        req.setSize("MD");
        req.setPaymentMethod("COD");

        when(parcelServiceClient.bookParcel(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new ParcelServiceClient.BookParcelResult("prc_999", "SWF-2026-999", "CREATED", new BigDecimal("450.00")));

        when(merchantOrderRepository.save(any(MerchantOrder.class)))
                .thenAnswer(inv -> {
                    MerchantOrder o = inv.getArgument(0);
                    o.setId(UUID.randomUUID());
                    o.setCreatedAt(Instant.now());
                    o.setUpdatedAt(Instant.now());
                    return o;
                });

        MerchantOrderResponse response = merchantOrderService.createOrder(approvedMerchant, req, "idemp-key-1");
        assertNotNull(response);
        assertEquals("ORD-999", response.merchantOrderRef());
        assertEquals("SWF-2026-999", response.trackingNumber());
        assertEquals("prc_999", response.parcelId());
        assertEquals(new BigDecimal("450.00"), response.totalFee());
        verify(parcelServiceClient).bookParcel(eq(approvedMerchant.getUserId().toString()), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), eq("ZONE_WP_COLOMBO"), eq("ZONE_SP_GALLE"), any(), any(), any(), any());
        verify(merchantOrderRepository).save(any(MerchantOrder.class));
    }

    @Test
    void shouldNotSaveAnOrderWhenParcelBookingFails() {
        MerchantOrderCreateRequest req = new MerchantOrderCreateRequest();
        req.setRecipientEmail("alice@example.test");
        req.setMerchantOrderRef("ORD-DOWN");
        withDetails(req);
        req.setWeightKg(BigDecimal.ONE);
        when(parcelServiceClient.bookParcel(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new UpstreamServiceException("Parcel service is unavailable; the order was not created"));

        assertThrows(UpstreamServiceException.class,
                () -> merchantOrderService.createOrder(approvedMerchant, req, "idemp-down"));
        verify(merchantOrderRepository, never()).save(any(MerchantOrder.class));
    }

    @Test
    void shouldReturnExistingOrderWhenIdempotencyKeyMatches() {
        MerchantOrder existing = new MerchantOrder();
        existing.setId(UUID.randomUUID());
        existing.setMerchant(approvedMerchant);
        existing.setMerchantOrderRef("ORD-EXISTING");
        existing.setTrackingNumber("SWF-2026-EXISTING");
        existing.setParcelId("prc_existing");
        existing.setStatus("CREATED");
        existing.setRecipientName("Bob");
        existing.setRecipientPhone("+94771111111");
        existing.setRecipientAddress("Drop St");
        existing.setPickupAddress("Pickup St");
        existing.setWeightKg(new BigDecimal("1.000"));
        existing.setParcelSize("STANDARD");
        existing.setPaymentMethod("COD");
        existing.setDeliveryFee(new BigDecimal("350.00"));
        existing.setTotalFee(new BigDecimal("350.00"));
        existing.setCurrency("LKR");
        existing.setCreatedAt(Instant.now());
        existing.setUpdatedAt(Instant.now());

        when(merchantOrderRepository.findByMerchantIdAndIdempotencyKey(approvedMerchant.getId(), "existing-key"))
                .thenReturn(Optional.of(existing));

        MerchantOrderCreateRequest req = new MerchantOrderCreateRequest();
        req.setRecipientEmail("alice@example.test");
        req.setMerchantOrderRef("ORD-EXISTING");
        req.setWeightKg(BigDecimal.ONE);

        MerchantOrderResponse response = merchantOrderService.createOrder(approvedMerchant, req, "existing-key");
        assertNotNull(response);
        assertEquals("ORD-EXISTING", response.merchantOrderRef());
        verify(parcelServiceClient, never()).bookParcel(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void shouldHandleBulkOrdersWithPartialFailures() {
        MerchantOrderCreateRequest req1 = new MerchantOrderCreateRequest();
        req1.setRecipientEmail("alice@example.test");
        req1.setMerchantOrderRef("ORD-BULK-1");
        withDetails(req1);
        req1.setWeightKg(new BigDecimal("1.0"));

        MerchantOrderCreateRequest req2 = new MerchantOrderCreateRequest();
        req2.setRecipientEmail("alice@example.test");
        req2.setMerchantOrderRef("ORD-BULK-2");
        withDetails(req2);
        req2.setWeightKg(new BigDecimal("2.0"));

        when(parcelServiceClient.bookParcel(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new ParcelServiceClient.BookParcelResult("prc_1", "SWF-1", "CREATED", new BigDecimal("350.00")))
                .thenThrow(new UpstreamServiceException("Parcel service is unavailable; the order was not created"));

        when(merchantOrderRepository.save(any(MerchantOrder.class)))
                .thenAnswer(inv -> {
                    MerchantOrder o = inv.getArgument(0);
                    o.setId(UUID.randomUUID());
                    o.setCreatedAt(Instant.now());
                    o.setUpdatedAt(Instant.now());
                    return o;
                });

        BulkMerchantOrderRequest bulkReq = new BulkMerchantOrderRequest(List.of(req1, req2));
        BulkMerchantOrderResponse bulkResponse = merchantOrderService.createBulkOrders(approvedMerchant, bulkReq);

        assertNotNull(bulkResponse);
        assertEquals(2, bulkResponse.getTotalCount());
        assertEquals(1, bulkResponse.getSuccessCount());
        assertEquals(1, bulkResponse.getFailureCount());
        assertFalse(bulkResponse.isSuccess());
        assertEquals(1, bulkResponse.getSuccessfulOrders().size());
        assertEquals(1, bulkResponse.getFailedOrders().size());
    }

    @Test
    void shouldListOrders() {
        MerchantOrder order = new MerchantOrder();
        order.setId(UUID.randomUUID());
        order.setMerchant(approvedMerchant);
        order.setMerchantOrderRef("ORD-LIST");
        order.setTrackingNumber("SWF-LIST");
        order.setParcelId("prc_list");
        order.setStatus("CREATED");
        order.setRecipientName("Bob");
        order.setRecipientPhone("+94771111111");
        order.setRecipientAddress("Drop St");
        order.setPickupAddress("Pickup St");
        order.setWeightKg(BigDecimal.ONE);
        order.setParcelSize("STANDARD");
        order.setPaymentMethod("COD");
        order.setDeliveryFee(new BigDecimal("350.00"));
        order.setTotalFee(new BigDecimal("350.00"));
        order.setCurrency("LKR");
        order.setCreatedAt(Instant.now());
        order.setUpdatedAt(Instant.now());

        PageImpl<MerchantOrder> page = new PageImpl<>(List.of(order), PageRequest.of(0, 20), 1);
        when(merchantOrderRepository.findByMerchantIdOrderByCreatedAtDesc(eq(approvedMerchant.getId()), any(Pageable.class)))
                .thenReturn(page);
        lenient().when(merchantOrderRepository.searchOrders(eq(approvedMerchant.getId()), any(), any(), any(), any(), any(), any(Pageable.class)))
                .thenReturn(page);

        MerchantOrderPageResponse response = merchantOrderService.listOrders(
                approvedMerchant, null, null, null, null, null, PageRequest.of(0, 20));
        assertNotNull(response);
        assertEquals(1, response.getTotal());
        assertEquals(1, response.getData().size());
    }

    @Test
    void shouldGetOrderByIdentifier() {
        MerchantOrder order = new MerchantOrder();
        order.setId(UUID.randomUUID());
        order.setMerchant(approvedMerchant);
        order.setMerchantOrderRef("ORD-FIND");
        order.setTrackingNumber("SWF-FIND");
        order.setParcelId("prc_find");
        order.setStatus("CREATED");
        order.setRecipientName("Bob");
        order.setRecipientPhone("+94771111111");
        order.setRecipientAddress("Drop St");
        order.setPickupAddress("Pickup St");
        order.setWeightKg(BigDecimal.ONE);
        order.setParcelSize("STANDARD");
        order.setPaymentMethod("COD");
        order.setDeliveryFee(new BigDecimal("350.00"));
        order.setTotalFee(new BigDecimal("350.00"));
        order.setCurrency("LKR");
        order.setCreatedAt(Instant.now());
        order.setUpdatedAt(Instant.now());

        when(merchantOrderRepository.findByMerchantIdAndTrackingNumber(approvedMerchant.getId(), "SWF-FIND"))
                .thenReturn(Optional.of(order));

        MerchantOrderResponse response = merchantOrderService.getOrder(approvedMerchant, "SWF-FIND");
        assertNotNull(response);
        assertEquals("ORD-FIND", response.merchantOrderRef());
    }

    @Test
    void shouldThrowWhenOrderNotFound() {
        when(merchantOrderRepository.findByMerchantIdAndTrackingNumber(approvedMerchant.getId(), "NON_EXIST"))
                .thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () ->
                merchantOrderService.getOrder(approvedMerchant, "NON_EXIST"));
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("A new order without a recipient email is refused before anything is booked")
    void orderWithoutRecipientEmailIsRefused() {
        MerchantOrderCreateRequest req = new MerchantOrderCreateRequest();
        req.setMerchantOrderRef("NO-EMAIL-1");
        req.setRecipient(new MerchantRecipientRequest("Alice", "+94770000000"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> merchantOrderService.createOrder(approvedMerchant, req, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recipientEmail");
        org.mockito.Mockito.verifyNoInteractions(parcelServiceClient);
        req.setRecipient(new MerchantRecipientRequest("Alice", "+94770000000", "  "));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> merchantOrderService.createOrder(approvedMerchant, req, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** A complete order: everything the parcel needs comes from the merchant (D36). */
    private static MerchantOrderCreateRequest withDetails(MerchantOrderCreateRequest req) {
        req.setRecipient(new MerchantRecipientRequest("Alice", "+94771234567"));
        req.setPickupAddress(new MerchantOrderAddressRequest("Pickup St", "Colombo 03", "Colombo", "00300"));
        req.setDeliveryAddress(new MerchantOrderAddressRequest("Drop St", "Galle", "Galle", "80000"));
        return req;
    }

    @Test
    void anOrderMissingItsDetailsIsRefusedWithEveryMissingFieldNamedAndNothingIsInvented() {
        MerchantOrderCreateRequest req = new MerchantOrderCreateRequest();
        req.setRecipientEmail("alice@example.test");
        req.setWeightKg(BigDecimal.ONE);
        req.setDeliveryAddress(new MerchantOrderAddressRequest("Drop St", " ", "Galle", null));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> merchantOrderService.createOrder(approvedMerchant, req, null));
        assertEquals("Missing required order details: recipient.name (or recipientName), recipient.phone (or recipientPhone), "
                + "pickupAddress (street, city and district), deliveryAddress.city", ex.getMessage());
        org.mockito.Mockito.verifyNoInteractions(parcelServiceClient);
        verify(merchantOrderRepository, never()).save(any(MerchantOrder.class));
    }

    @Test
    void aTextOnlyAddressIsRefusedBecauseItCannotBePriced() {
        MerchantOrderCreateRequest req = withDetails(new MerchantOrderCreateRequest());
        req.setRecipientEmail("alice@example.test");
        req.setWeightKg(BigDecimal.ONE);
        req.setDeliveryAddress(null);
        req.setDeliveryAddressText("12 Temple Rd, Kandy");

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> merchantOrderService.createOrder(approvedMerchant, req, null));
        assertTrue(ex.getMessage().contains("deliveryAddress (street, city and district; a text-only address cannot be priced or dispatched)"), ex.getMessage());
        org.mockito.Mockito.verifyNoInteractions(parcelServiceClient);
    }

    @Test
    void anUnknownDistrictIsRefusedNotPricedAsColombo() {
        MerchantOrderCreateRequest req = withDetails(new MerchantOrderCreateRequest());
        req.setRecipientEmail("alice@example.test");
        req.setWeightKg(BigDecimal.ONE);
        req.setDeliveryAddress(new MerchantOrderAddressRequest("Drop St", "Springfield", "Springfield", null));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> merchantOrderService.createOrder(approvedMerchant, req, null));
        assertTrue(ex.getMessage().startsWith("deliveryAddress.district 'Springfield' is not a Sri Lankan district"), ex.getMessage());
        org.mockito.Mockito.verifyNoInteractions(parcelServiceClient);
    }

    @Test
    void theOrderIsBookedWithExactlyTheMerchantsDetailsAndTheirDistrictsZones() {
        MerchantOrderCreateRequest req = withDetails(new MerchantOrderCreateRequest());
        req.setRecipientEmail("alice@example.test");
        req.setWeightKg(BigDecimal.ONE);
        when(parcelServiceClient.bookParcel(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new ParcelServiceClient.BookParcelResult("prc_9", "SWF-9", "CREATED", new BigDecimal("350.00")));
        when(merchantOrderRepository.save(any(MerchantOrder.class))).thenAnswer(inv -> {
            MerchantOrder o = inv.getArgument(0);
            o.setId(UUID.randomUUID());
            o.setCreatedAt(Instant.now());
            o.setUpdatedAt(Instant.now());
            return o;
        });

        merchantOrderService.createOrder(approvedMerchant, req, null);

        verify(parcelServiceClient).bookParcel(any(), org.mockito.ArgumentMatchers.eq("Alice"), org.mockito.ArgumentMatchers.eq("+94771234567"),
                org.mockito.ArgumentMatchers.eq("Drop St, Galle, Galle 80000"), org.mockito.ArgumentMatchers.eq("Pickup St, Colombo 03, Colombo 00300"),
                any(), any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.eq("ZONE_WP_COLOMBO"), org.mockito.ArgumentMatchers.eq("ZONE_SP_GALLE"),
                org.mockito.ArgumentMatchers.eq("alice@example.test"), org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(), any());
    }

    @Test
    void theMerchantsMapPinsAreForwardedAndHalfAPinIsRefused() {
        MerchantOrderCreateRequest req = withDetails(new MerchantOrderCreateRequest());
        req.setRecipientEmail("alice@example.test");
        req.setWeightKg(BigDecimal.ONE);
        req.setPickupAddress(new MerchantOrderAddressRequest("Pickup St", "Colombo 03", "Colombo", null,
                new BigDecimal("6.9022"), new BigDecimal("79.8612")));
        when(parcelServiceClient.bookParcel(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new ParcelServiceClient.BookParcelResult("prc_9", "SWF-9", "CREATED", new BigDecimal("350.00")));
        when(merchantOrderRepository.save(any(MerchantOrder.class))).thenAnswer(inv -> {
            MerchantOrder o = inv.getArgument(0);
            o.setId(UUID.randomUUID());
            o.setCreatedAt(Instant.now());
            o.setUpdatedAt(Instant.now());
            return o;
        });

        merchantOrderService.createOrder(approvedMerchant, req, null);
        verify(parcelServiceClient).bookParcel(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                eq(new com.swiftdrop.merchant.client.GeoPoint(new BigDecimal("6.9022"), new BigDecimal("79.8612"))),
                org.mockito.ArgumentMatchers.isNull(), any());

        MerchantOrderCreateRequest half = withDetails(new MerchantOrderCreateRequest());
        half.setRecipientEmail("alice@example.test");
        half.setWeightKg(BigDecimal.ONE);
        half.setDeliveryAddress(new MerchantOrderAddressRequest("Drop St", "Galle", "Galle", null, new BigDecimal("6.03"), null));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> merchantOrderService.createOrder(approvedMerchant, half, null));
        assertTrue(ex.getMessage().startsWith("deliveryAddress.latitude and deliveryAddress.longitude must be given together"), ex.getMessage());
    }
}
