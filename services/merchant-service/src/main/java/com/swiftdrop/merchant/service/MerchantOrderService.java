package com.swiftdrop.merchant.service;

import com.swiftdrop.merchant.exception.UpstreamServiceException;
import java.util.Locale;
import com.swiftdrop.merchant.client.ParcelServiceClient;
import com.swiftdrop.merchant.client.ServiceZones;
import com.swiftdrop.merchant.dto.request.BulkMerchantOrderRequest;
import com.swiftdrop.merchant.dto.request.MerchantOrderAddressRequest;
import com.swiftdrop.merchant.dto.request.MerchantOrderCreateRequest;
import com.swiftdrop.merchant.dto.request.MerchantRecipientRequest;
import com.swiftdrop.merchant.dto.response.BulkOrderErrorItem;
import com.swiftdrop.merchant.dto.response.BulkMerchantOrderResponse;
import com.swiftdrop.merchant.dto.response.MerchantOrderDetailsDto;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.swiftdrop.merchant.client.GeoPoint;

@Service
public class MerchantOrderService {

    private static final Logger log = LoggerFactory.getLogger(MerchantOrderService.class);

    private final MerchantOrderRepository merchantOrderRepository;
    private final MerchantRepository merchantRepository;
    private final MerchantCredentialService merchantCredentialService;
    private final ParcelServiceClient parcelServiceClient;

    public MerchantOrderService(
            MerchantOrderRepository merchantOrderRepository,
            MerchantRepository merchantRepository,
            MerchantCredentialService merchantCredentialService,
            ParcelServiceClient parcelServiceClient) {
        this.merchantOrderRepository = merchantOrderRepository;
        this.merchantRepository = merchantRepository;
        this.merchantCredentialService = merchantCredentialService;
        this.parcelServiceClient = parcelServiceClient;
    }

    // Not read-only: checking an API key records when it was last used.
    @Transactional
    public Merchant resolveMerchant(String xApiKey, String authorization, UUID currentUserId) {
        String rawApiKey = null;
        if (xApiKey != null && !xApiKey.isBlank()) {
            rawApiKey = xApiKey.trim();
        } else if (authorization != null) {
            String trimmed = authorization.trim();
            if (trimmed.startsWith("ApiKey ")) {
                rawApiKey = trimmed.substring(7).trim();
            } else if (trimmed.startsWith("Bearer sk_")) {
                rawApiKey = trimmed.substring(7).trim();
            }
        }

        if (rawApiKey != null && !rawApiKey.isBlank()) {
            Optional<MerchantApiCredential> credOpt = merchantCredentialService.findValidCredential(rawApiKey);
            if (credOpt.isEmpty()) {
                throw new UnauthenticatedException("Invalid, expired, or revoked API key");
            }
            Merchant merchant = credOpt.get().getMerchant();
            verifyMerchantApproved(merchant);
            return merchant;
        }

        if (currentUserId != null) {
            Merchant merchant = merchantRepository.findByUserId(currentUserId)
                    .orElseThrow(() -> new UnauthorizedException("No merchant profile associated with authenticated user"));
            verifyMerchantApproved(merchant);
            return merchant;
        }

        throw new UnauthenticatedException("Authentication required: provide an X-API-Key or Bearer token");
    }

    /**
     * The recipient's email is required on every new order: the delivery code is emailed there, and without it
     * the courier cannot complete the delivery. Idempotent replays of existing orders are not re-checked.
     */
    /**
     * D36/D20: every detail the parcel needs comes from the merchant. Missing fields are listed in one 400, and an
     * address's district must be a Sri Lankan district (it decides the price and the dispatch zone).
     */
    private static void requireOrderDetails(MerchantOrderCreateRequest request) {
        List<String> missing = request.missingRequiredFields();
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Missing required order details: " + String.join(", ", missing));
        }
        if (request.getCodAmount() != null && !"COD".equals(request.getEffectivePaymentMethod())) {
            throw new IllegalArgumentException("codAmount needs paymentMethod COD");
        }
        ServiceZones.codeFor("pickupAddress", request.getEffectivePickupDistrict());
        ServiceZones.codeFor("deliveryAddress", request.getEffectiveDeliveryDistrict());
        requirePinInSriLanka("pickupAddress", request.getPickupAddress().point());
        requirePinInSriLanka("deliveryAddress", request.getDeliveryAddress().point());
    }

    private static void requirePinInSriLanka(String field, GeoPoint point) {
        if (point != null && !point.isInSriLanka()) {
            throw new IllegalArgumentException(field + ".latitude and " + field + ".longitude must be given together and lie in "
                    + "Sri Lanka (latitude 5.8 to 10.0, longitude 79.4 to 82.0)");
        }
    }

    private static void requireRecipientEmail(MerchantOrderCreateRequest request) {
        if (request.getEffectiveRecipientEmail() == null) {
            throw new IllegalArgumentException("recipientEmail (or recipient.email) is required: the delivery code "
                    + "is emailed to the recipient, and the parcel cannot be delivered without it");
        }
    }

    private void verifyMerchantApproved(Merchant merchant) {
        if (merchant.getStatus() != MerchantStatus.APPROVED && merchant.getStatus() != MerchantStatus.ACTIVE) {
            throw new UnauthorizedException("Merchant account is not active or approved (current status: "
                    + merchant.getStatus() + ")");
        }
    }

    /**
     * Not transactional as a whole: the parcel is booked over HTTP, and no database connection should be held while
     * waiting for it. The single write at the end runs in its own transaction.
     */
    public MerchantOrderResponse createOrder(Merchant merchant, MerchantOrderCreateRequest request, String idempotencyKey) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<MerchantOrder> existingByIdempotency = merchantOrderRepository
                    .findByMerchantIdAndIdempotencyKey(merchant.getId(), idempotencyKey.trim());
            if (existingByIdempotency.isPresent()) {
                log.info("Idempotent order playback for merchant [{}] and key [{}]", merchant.getId(), idempotencyKey);
                return toResponse(existingByIdempotency.get());
            }
        }

        if (request.getMerchantOrderRef() != null && !request.getMerchantOrderRef().isBlank()) {
            Optional<MerchantOrder> existingByRef = merchantOrderRepository
                    .findByMerchantIdAndMerchantOrderRef(merchant.getId(), request.getMerchantOrderRef().trim());
            if (existingByRef.isPresent()) {
                log.info("Existing order reference [{}] returned for merchant [{}]",
                        request.getMerchantOrderRef(), merchant.getId());
                return toResponse(existingByRef.get());
            }
        }

        requireRecipientEmail(request);
        requireOrderDetails(request);
        String senderId = merchant.getUserId() != null ? merchant.getUserId().toString() : merchant.getId().toString();
        ParcelServiceClient.BookParcelResult bookResult = parcelServiceClient.bookParcel(
                senderId,
                request.getEffectiveRecipientName(),
                request.getEffectiveRecipientPhone(),
                request.getEffectiveDeliveryAddress(),
                request.getEffectivePickupAddress(),
                request.getDescription(),
                request.getWeightKg(),
                request.getEffectiveSize(),
                request.getEffectiveFragile(),
                request.getEffectivePaymentMethod(),
                ServiceZones.codeFor("pickupAddress", request.getEffectivePickupDistrict()),
                ServiceZones.codeFor("deliveryAddress", request.getEffectiveDeliveryDistrict()),
                request.getEffectiveRecipientEmail(),
                request.getPickupAddress().point(),
                request.getDeliveryAddress().point(),
                request.getCodAmount()
        );
        // Parcel-service prices the booking with pricing-service; its fee is the authoritative one.
        BigDecimal calculatedFee = bookResult.totalFee();

        MerchantOrder order = new MerchantOrder();
        order.setMerchant(merchant);
        order.setMerchantOrderRef(request.getMerchantOrderRef() != null && !request.getMerchantOrderRef().isBlank()
                ? request.getMerchantOrderRef().trim()
                : "ORD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT));
        order.setTrackingNumber(bookResult.trackingNumber());
        order.setParcelId(bookResult.parcelId());
        // Same vocabulary as the status updates that follow (D22); a new booking has not started yet.
        order.setStatus(MerchantOrderStatusSync.orderStatusFor(bookResult.status(), null).orElse("PENDING"));
        order.setStatusUpdatedAt(Instant.now());
        order.setRecipientName(request.getEffectiveRecipientName());
        order.setRecipientPhone(request.getEffectiveRecipientPhone());
        order.setRecipientAddress(request.getEffectiveDeliveryAddress());
        order.setRecipientCity(request.getEffectiveDeliveryCity());
        order.setRecipientDistrict(request.getEffectiveDeliveryDistrict());
        order.setRecipientPostalCode(request.getDeliveryAddress() != null ? request.getDeliveryAddress().postalCode() : null);
        order.setPickupAddress(request.getEffectivePickupAddress());
        order.setPickupCity(request.getEffectivePickupCity());
        order.setPickupDistrict(request.getEffectivePickupDistrict());
        order.setPickupPostalCode(request.getPickupAddress() != null ? request.getPickupAddress().postalCode() : null);
        order.setDescription(request.getDescription());
        order.setWeightKg(request.getWeightKg());
        order.setParcelSize(request.getEffectiveSize());
        order.setDeclaredValue(request.getDeclaredValue());
        order.setFragile(request.getEffectiveFragile());
        order.setSpecialInstructions(request.getSpecialInstructions());
        order.setPaymentMethod(request.getEffectivePaymentMethod());
        order.setCodAmount(request.getCodAmount());
        order.setDeliveryFee(calculatedFee);
        order.setTotalFee(calculatedFee);
        order.setCurrency("LKR");
        order.setIdempotencyKey(idempotencyKey != null && !idempotencyKey.isBlank() ? idempotencyKey.trim() : null);

        MerchantOrder saved = merchantOrderRepository.save(order);
        log.info("Created merchant order [id={}, ref={}, tracking={}] for merchant [{}]",
                saved.getId(), saved.getMerchantOrderRef(), saved.getTrackingNumber(), merchant.getId());

        return toResponse(saved);
    }

    /** Each order is saved on its own, so one that fails cannot undo others whose parcels are already booked. */
    public BulkMerchantOrderResponse createBulkOrders(Merchant merchant, BulkMerchantOrderRequest bulkRequest) {
        List<MerchantOrderResponse> successfulOrders = new ArrayList<>();
        List<BulkOrderErrorItem> failedOrders = new ArrayList<>();

        List<MerchantOrderCreateRequest> orders = bulkRequest.getOrders();
        for (int i = 0; i < orders.size(); i++) {
            MerchantOrderCreateRequest req = orders.get(i);
            try {
                MerchantOrderResponse created = createOrder(merchant, req, null);
                successfulOrders.add(created);
            } catch (IllegalArgumentException | UpstreamServiceException ex) {
                log.warn("Failed to create bulk order at index [{}]: {}", i, ex.getMessage());
                failedOrders.add(new BulkOrderErrorItem(
                        i,
                        req.getMerchantOrderRef(),
                        "CREATION_FAILED",
                        ex.getMessage()
                ));
            } catch (RuntimeException ex) {
                // Unexpected: the cause goes to the log, not to the merchant.
                log.error("Unexpected failure creating bulk order at index [{}]", i, ex);
                failedOrders.add(new BulkOrderErrorItem(
                        i,
                        req.getMerchantOrderRef(),
                        "CREATION_FAILED",
                        "The order could not be created"
                ));
            }
        }

        return new BulkMerchantOrderResponse(
                orders.size(),
                successfulOrders.size(),
                failedOrders.size(),
                successfulOrders,
                failedOrders
        );
    }

    @Transactional(readOnly = true)
    public MerchantOrderPageResponse listOrders(
            Merchant merchant,
            String status,
            String merchantOrderRef,
            String trackingNumber,
            Instant createdFrom,
            Instant createdTo,
            Pageable pageable) {
        String cleanStatus = status != null && !status.isBlank() ? status.trim().toUpperCase(Locale.ROOT) : null;
        String cleanRef = merchantOrderRef != null && !merchantOrderRef.isBlank() ? merchantOrderRef.trim() : null;
        String cleanTracking = trackingNumber != null && !trackingNumber.isBlank() ? trackingNumber.trim() : null;

        Page<MerchantOrder> orderPage;
        if (cleanStatus == null && cleanRef == null && cleanTracking == null && createdFrom == null && createdTo == null) {
            orderPage = merchantOrderRepository.findByMerchantIdOrderByCreatedAtDesc(merchant.getId(), pageable);
        } else {
            orderPage = merchantOrderRepository.searchOrders(
                    merchant.getId(),
                    cleanStatus,
                    cleanRef,
                    cleanTracking,
                    createdFrom,
                    createdTo,
                    pageable
            );
        }

        List<MerchantOrderResponse> items = orderPage.getContent().stream()
                .map(this::toResponse)
                .toList();

        return new MerchantOrderPageResponse(
                items,
                orderPage.getTotalElements(),
                orderPage.getNumber(),
                orderPage.getSize(),
                orderPage.getTotalPages()
        );
    }

    @Transactional(readOnly = true)
    public MerchantOrderResponse getOrder(Merchant merchant, String orderIdentifier) {
        if (orderIdentifier == null || orderIdentifier.isBlank()) {
            throw new ResourceNotFoundException("Order identifier is required");
        }

        String trimmed = orderIdentifier.trim();
        Optional<MerchantOrder> found = Optional.empty();

        try {
            UUID orderUuid = UUID.fromString(trimmed);
            found = merchantOrderRepository.findByIdAndMerchantId(orderUuid, merchant.getId());
        } catch (IllegalArgumentException ignored) {
        }

        if (found.isEmpty()) {
            found = merchantOrderRepository.findByMerchantIdAndTrackingNumber(merchant.getId(), trimmed);
        }

        if (found.isEmpty()) {
            found = merchantOrderRepository.findByMerchantIdAndParcelId(merchant.getId(), trimmed);
        }

        if (found.isEmpty()) {
            found = merchantOrderRepository.findByMerchantIdAndMerchantOrderRef(merchant.getId(), trimmed);
        }

        return found.map(this::toResponse)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with identifier: " + orderIdentifier));
    }

    public MerchantOrderResponse toResponse(MerchantOrder o) {
        MerchantRecipientRequest recipient = new MerchantRecipientRequest(
                o.getRecipientName(),
                o.getRecipientPhone()
        );

        MerchantOrderAddressRequest pickup = new MerchantOrderAddressRequest(
                o.getPickupAddress(),
                o.getPickupCity(),
                o.getPickupDistrict(),
                o.getPickupPostalCode()
        );

        MerchantOrderAddressRequest delivery = new MerchantOrderAddressRequest(
                o.getRecipientAddress(),
                o.getRecipientCity(),
                o.getRecipientDistrict(),
                o.getRecipientPostalCode()
        );

        MerchantOrderDetailsDto details = new MerchantOrderDetailsDto(
                o.getMerchantOrderRef(),
                recipient,
                pickup,
                delivery,
                o.getDescription(),
                o.getWeightKg(),
                o.getParcelSize(),
                o.getDeclaredValue(),
                o.getFragile(),
                o.getSpecialInstructions(),
                o.getPaymentMethod(),
                o.getCodAmount()
        );

        return new MerchantOrderResponse(
                o.getId(),
                o.getMerchantOrderRef(),
                o.getTrackingNumber(),
                o.getParcelId(),
                o.getStatus(),
                details,
                o.getDeliveryFee(),
                o.getTotalFee(),
                o.getCurrency(),
                o.getCreatedAt(),
                o.getUpdatedAt()
        );
    }
}
