package com.swiftdrop.merchant.event.consumer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.merchant.config.RabbitMqConfig;
import com.swiftdrop.merchant.entity.Merchant;
import com.swiftdrop.merchant.entity.MerchantOrder;
import com.swiftdrop.merchant.entity.WebhookDelivery;
import com.swiftdrop.merchant.entity.WebhookEndpoint;
import com.swiftdrop.merchant.entity.enums.WebhookEventType;
import com.swiftdrop.merchant.repository.MerchantOrderRepository;
import com.swiftdrop.merchant.repository.MerchantRepository;
import com.swiftdrop.merchant.repository.WebhookDeliveryRepository;
import com.swiftdrop.merchant.repository.WebhookEndpointRepository;
import com.swiftdrop.merchant.service.webhook.WebhookDispatcherService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Component
public class MerchantWebhookEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(MerchantWebhookEventConsumer.class);

    private static final Set<String> TERMINAL_ORDER_STATUSES = Set.of("DELIVERED", "RETURNED", "CANCELLED");

    private final MerchantRepository merchantRepository;
    private final MerchantOrderRepository merchantOrderRepository;
    private final WebhookEndpointRepository endpointRepository;
    private final WebhookDeliveryRepository deliveryRepository;
    private final WebhookDispatcherService dispatcherService;
    private final ObjectMapper objectMapper;

    public MerchantWebhookEventConsumer(
            MerchantRepository merchantRepository,
            WebhookEndpointRepository endpointRepository,
            WebhookDeliveryRepository deliveryRepository,
            WebhookDispatcherService dispatcherService,
            ObjectMapper objectMapper) {
        this(merchantRepository, null, endpointRepository, deliveryRepository, dispatcherService, objectMapper);
    }

    @Autowired
    public MerchantWebhookEventConsumer(
            MerchantRepository merchantRepository,
            MerchantOrderRepository merchantOrderRepository,
            WebhookEndpointRepository endpointRepository,
            WebhookDeliveryRepository deliveryRepository,
            WebhookDispatcherService dispatcherService,
            ObjectMapper objectMapper) {
        this.merchantRepository = merchantRepository;
        this.merchantOrderRepository = merchantOrderRepository;
        this.endpointRepository = endpointRepository;
        this.deliveryRepository = deliveryRepository;
        this.dispatcherService = dispatcherService;
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = RabbitMqConfig.WEBHOOK_QUEUE)
    @Transactional
    public void handleLifecycleEvent(Object rawMessage) {
        if (rawMessage == null) {
            log.warn("Received null message on merchant webhook queue, discarding");
            throw new AmqpRejectAndDontRequeueException("Payload cannot be null");
        }

        Map<String, Object> payload;
        try {
            if (rawMessage instanceof org.springframework.amqp.core.Message msg) {
                rawMessage = msg.getBody();
            }
            if (rawMessage instanceof byte[] bytes) {
                rawMessage = new String(bytes, StandardCharsets.UTF_8);
            }
            if (rawMessage instanceof String jsonStr) {
                jsonStr = jsonStr.trim();
                if (jsonStr.startsWith("\"") && jsonStr.endsWith("\"")) {
                    Object unescaped = objectMapper.readValue(jsonStr, Object.class);
                    if (unescaped instanceof String s) {
                        jsonStr = s.trim();
                    }
                }
                payload = objectMapper.readValue(jsonStr, new TypeReference<>() {});
            } else if (rawMessage instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> casted = (Map<String, Object>) map;
                payload = casted;
            } else {
                payload = objectMapper.convertValue(rawMessage, new TypeReference<>() {});
            }
        } catch (Exception ex) {
            log.error("Failed to parse event on merchant webhook queue: {}", ex.getMessage());
            throw new AmqpRejectAndDontRequeueException("Malformed JSON message", ex);
        }

        String trackingNumber = getString(payload, "trackingNumber");
        String parcelId = getString(payload, "parcelId");
        if ((trackingNumber == null || trackingNumber.isBlank()) && (parcelId == null || parcelId.isBlank())) {
            log.warn("Event missing tracking identifiers: {}", payload);
            throw new AmqpRejectAndDontRequeueException("Missing tracking identifier");
        }

        if (trackingNumber == null || trackingNumber.isBlank()) {
            trackingNumber = parcelId;
        }
        if (parcelId == null || parcelId.isBlank()) {
            parcelId = trackingNumber;
        }

        // Match to a registered merchant
        Optional<Merchant> merchantOpt = resolveMerchant(payload, parcelId, trackingNumber);
        if (merchantOpt.isEmpty()) {
            log.debug("Event on parcel [{}] does not belong to any merchant; ignoring", trackingNumber);
            return;
        }

        Merchant merchant = merchantOpt.get();

        String rawEventType = getString(payload, "eventType");
        String targetOrderStatus = resolveOrderStatus(rawEventType, payload);
        if (targetOrderStatus != null) {
            syncMerchantOrderStatus(merchant.getId(), parcelId, trackingNumber, targetOrderStatus);
        }

        String normalizedEventType = resolveWebhookEventType(rawEventType, payload);
        if (normalizedEventType == null) {
            log.info("Ignoring unhandled event type [{}] for merchant [{}]", rawEventType, merchant.getId());
            return;
        }

        String occurredAt = getString(payload, "occurredAt");
        String eventId = getString(payload, "eventId");
        if (eventId == null || eventId.isBlank()) {
            eventId = UUID.nameUUIDFromBytes((normalizedEventType + ":" + trackingNumber + ":" + occurredAt).getBytes(StandardCharsets.UTF_8)).toString();
        }

        List<WebhookEndpoint> endpoints = endpointRepository.findByMerchantIdAndIsActiveTrueAndDeletedAtIsNull(merchant.getId());
        if (endpoints.isEmpty()) {
            log.debug("Merchant [{}] has no active webhook endpoints", merchant.getId());
            return;
        }

        // Build standardized payload for merchant webhooks
        Map<String, Object> webhookData = new LinkedHashMap<>();
        webhookData.put("eventId", eventId);
        webhookData.put("eventType", normalizedEventType);
        webhookData.put("merchantId", merchant.getId().toString());
        webhookData.put("trackingNumber", trackingNumber);
        webhookData.put("parcelId", parcelId);
        webhookData.put("timestamp", Instant.now().toString());
        webhookData.put("data", payload);

        String jsonPayload;
        try {
            jsonPayload = objectMapper.writeValueAsString(webhookData);
        } catch (Exception e) {
            log.error("Failed to serialize webhook payload: {}", e.getMessage());
            throw new IllegalStateException("Failed to serialize webhook payload", e);
        }

        for (WebhookEndpoint endpoint : endpoints) {
            if (!endpoint.subscribesTo(normalizedEventType)) {
                continue;
            }

            if (deliveryRepository.existsByEndpointIdAndEventId(endpoint.getId(), eventId)) {
                log.info("Webhook delivery for endpoint [{}] and eventId [{}] already exists, skipping",
                        endpoint.getId(), eventId);
                continue;
            }

            WebhookDelivery delivery = new WebhookDelivery(
                    endpoint,
                    merchant.getId(),
                    eventId,
                    normalizedEventType,
                    trackingNumber,
                    parcelId,
                    jsonPayload
            );

            try {
                WebhookDelivery saved = deliveryRepository.saveAndFlush(delivery);
                dispatcherService.executeDelivery(saved);
                log.info("Dispatched webhook delivery [{}] for endpoint [{}] on event [{}]",
                        saved.getId(), endpoint.getId(), normalizedEventType);
            } catch (DataIntegrityViolationException ex) {
                log.info("Duplicate delivery attempt prevented by unique constraint for endpoint [{}] and eventId [{}]",
                        endpoint.getId(), eventId);
            } catch (Exception ex) {
                log.error("Failed to process webhook delivery for endpoint [{}]: {}", endpoint.getId(), ex.getMessage());
            }
        }
    }

    private Optional<Merchant> resolveMerchant(Map<String, Object> payload, String parcelId, String trackingNumber) {
        String merchantIdStr = getString(payload, "merchantId");
        boolean hasExplicitIdentity = false;
        if (merchantIdStr != null && !merchantIdStr.isBlank()) {
            hasExplicitIdentity = true;
            try {
                UUID merchantId = UUID.fromString(merchantIdStr.trim());
                Optional<Merchant> m = merchantRepository.findById(merchantId);
                if (m.isPresent()) {
                    return m;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }

        String senderId = getString(payload, "senderId");
        if (senderId != null && !senderId.isBlank()) {
            hasExplicitIdentity = true;
            try {
                UUID senderUuid = UUID.fromString(senderId.trim());
                Optional<Merchant> m = merchantRepository.findByUserId(senderUuid);
                if (m.isPresent()) {
                    return m;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }

        // Only fall back to parcel/tracking lookup when the event omits merchantId and senderId
        // (for example, dispatch-service COURIER_ACCEPTED events).
        if (!hasExplicitIdentity && merchantOrderRepository != null) {
            Optional<MerchantOrder> orderOpt = findOrderWithoutMerchantScope(parcelId, trackingNumber);
            if (orderOpt.isPresent() && orderOpt.get().getMerchant() != null) {
                return Optional.of(orderOpt.get().getMerchant());
            }
        }

        return Optional.empty();
    }

    private Optional<MerchantOrder> findOrderWithoutMerchantScope(String parcelId, String trackingNumber) {
        if (parcelId != null && !parcelId.isBlank()) {
            Optional<MerchantOrder> byParcel = merchantOrderRepository.findFirstByParcelId(parcelId);
            if (byParcel.isPresent()) {
                return byParcel;
            }
        }
        if (trackingNumber != null && !trackingNumber.isBlank()) {
            return merchantOrderRepository.findFirstByTrackingNumber(trackingNumber);
        }
        return Optional.empty();
    }

    private void syncMerchantOrderStatus(UUID merchantId, String parcelId, String trackingNumber, String targetStatus) {
        if (merchantOrderRepository == null || merchantId == null || targetStatus == null) {
            return;
        }

        Optional<MerchantOrder> orderOpt = Optional.empty();
        if (parcelId != null && !parcelId.isBlank()) {
            orderOpt = merchantOrderRepository.findByMerchantIdAndParcelId(merchantId, parcelId);
        }
        if (orderOpt.isEmpty() && trackingNumber != null && !trackingNumber.isBlank()) {
            orderOpt = merchantOrderRepository.findByMerchantIdAndTrackingNumber(merchantId, trackingNumber);
        }
        if (orderOpt.isEmpty()) {
            return;
        }

        MerchantOrder order = orderOpt.get();
        if (order.getMerchant() != null && !merchantId.equals(order.getMerchant().getId())) {
            log.warn("Refusing status sync for order [{}]: merchant ownership mismatch", order.getId());
            return;
        }

        String currentStatus = order.getStatus();
        if (!shouldTransitionOrderStatus(currentStatus, targetStatus)) {
            log.debug("Ignoring duplicate or out-of-order status transition [{} -> {}] for order [{}]",
                    currentStatus, targetStatus, order.getId());
            return;
        }

        order.setStatus(targetStatus);
        merchantOrderRepository.save(order);
        log.info("Synchronized merchant order [id={}, tracking={}] status: {} -> {}",
                order.getId(), order.getTrackingNumber(), currentStatus, targetStatus);
    }

    static boolean shouldTransitionOrderStatus(String currentStatus, String targetStatus) {
        if (targetStatus == null || targetStatus.isBlank()) {
            return false;
        }
        String target = targetStatus.trim().toUpperCase(Locale.ROOT);
        if (currentStatus == null || currentStatus.isBlank()) {
            return true;
        }
        String current = currentStatus.trim().toUpperCase(Locale.ROOT);
        if (current.equals(target)) {
            return false;
        }
        if (TERMINAL_ORDER_STATUSES.contains(current)) {
            return false;
        }
        if (TERMINAL_ORDER_STATUSES.contains(target)) {
            return true;
        }
        if (("FAILED".equals(current) || "DELIVERY_FAILED".equals(current))
                && ("IN_TRANSIT".equals(target) || "OUT_FOR_DELIVERY".equals(target))) {
            return true;
        }
        return statusRank(target) > statusRank(current);
    }

    private static int statusRank(String status) {
        return switch (status) {
            case "CREATED", "PENDING" -> 0;
            case "ASSIGNED" -> 1;
            case "PICKED_UP" -> 2;
            case "IN_TRANSIT" -> 3;
            case "OUT_FOR_DELIVERY" -> 4;
            case "FAILED", "DELIVERY_FAILED" -> 5;
            case "DELIVERED", "RETURNED", "CANCELLED" -> 6;
            default -> -1;
        };
    }

    private String resolveOrderStatus(String rawEventType, Map<String, Object> payload) {
        String eventType = rawEventType != null ? rawEventType.trim().toUpperCase(Locale.ROOT) : "";
        String status = getString(payload, "status");
        if (status != null) {
            status = status.trim().toUpperCase(Locale.ROOT);
        }

        if ("DELIVERED".equals(status) || eventType.contains("DELIVERED") || eventType.contains("COMPLETED")) {
            return "DELIVERED";
        }
        if ("CANCELLED".equals(status) || "CANCELED".equals(status) || eventType.contains("CANCEL")) {
            return "CANCELLED";
        }
        if ("RETURNED".equals(status) || eventType.contains("RETURNED")) {
            return "RETURNED";
        }
        if ("FAILED".equals(status) || "DELIVERY_FAILED".equals(status)
                || eventType.contains("DELIVERY_FAILED") || eventType.contains("FAILED")) {
            return "FAILED";
        }
        if ("OUT_FOR_DELIVERY".equals(status) || eventType.contains("OUT_FOR_DELIVERY")) {
            return "OUT_FOR_DELIVERY";
        }
        if ("IN_TRANSIT".equals(status) || eventType.contains("IN_TRANSIT")) {
            return "IN_TRANSIT";
        }
        if ("PICKED_UP".equals(status) || "PICKEDUP".equals(status)
                || eventType.contains("PICKED_UP") || eventType.contains("PICKEDUP")) {
            return "PICKED_UP";
        }
        if ("ASSIGNED".equals(status) || eventType.contains("ASSIGNED") || eventType.contains("ACCEPTED")) {
            return "ASSIGNED";
        }
        if ("CREATED".equals(status) || eventType.contains("CREATED") || eventType.contains("BOOK")) {
            return "CREATED";
        }
        return null;
    }

    private String resolveWebhookEventType(String rawEventType, Map<String, Object> payload) {
        String eventType = rawEventType != null ? rawEventType.toUpperCase() : "";
        String status = getString(payload, "status");
        if (status != null) {
            status = status.toUpperCase();
        }

        if (eventType.contains("CREATED") || eventType.contains("BOOK") || "CREATED".equals(status)) {
            return WebhookEventType.PARCEL_CREATED.name();
        }
        if (eventType.contains("ASSIGNED") || eventType.contains("ACCEPTED") || "ASSIGNED".equals(status)) {
            return WebhookEventType.PARCEL_ASSIGNED.name();
        }
        if (eventType.contains("PICKED_UP") || eventType.contains("PICKEDUP") || "PICKED_UP".equals(status)) {
            return WebhookEventType.PARCEL_PICKED_UP.name();
        }
        if (eventType.contains("IN_TRANSIT") || "IN_TRANSIT".equals(status)) {
            return WebhookEventType.PARCEL_IN_TRANSIT.name();
        }
        if (eventType.contains("OUT_FOR_DELIVERY") || "OUT_FOR_DELIVERY".equals(status)) {
            return WebhookEventType.PARCEL_OUT_FOR_DELIVERY.name();
        }
        if (eventType.contains("DELIVERY_FAILED") || eventType.contains("FAILED") || "DELIVERY_FAILED".equals(status)) {
            return WebhookEventType.PARCEL_DELIVERY_FAILED.name();
        }
        if (eventType.contains("DELIVERED") || eventType.contains("COMPLETED") || "DELIVERED".equals(status)) {
            return WebhookEventType.PARCEL_DELIVERED.name();
        }

        return null;
    }

    private String getString(Map<String, Object> map, String key) {
        Object val = map.get(key);
        return val != null ? val.toString() : null;
    }
}
