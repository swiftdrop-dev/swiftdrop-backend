package com.swiftdrop.merchant.service;

import com.swiftdrop.merchant.entity.MerchantOrder;
import com.swiftdrop.merchant.repository.MerchantOrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Keeps a merchant order's status in step with its parcel (D22), from the parcel.* events merchant-service
 * already receives. Idempotent: a redelivered event, an event older than the one already applied, or anything
 * after the order is closed (delivered, cancelled, returned) changes nothing.
 */
@Service
public class MerchantOrderStatusSync {

    private static final Logger log = LoggerFactory.getLogger(MerchantOrderStatusSync.class);

    /** Parcel status names (event "status" or eventType) to the order statuses of the merchant API. */
    private static final Map<String, String> ORDER_STATUS = Map.ofEntries(
            Map.entry("created", "PENDING"),
            Map.entry("pending", "PENDING"),
            Map.entry("assigned", "ASSIGNED"),
            Map.entry("picked_up", "PICKED_UP"),
            Map.entry("in_transit", "IN_TRANSIT"),
            Map.entry("out_for_delivery", "OUT_FOR_DELIVERY"),
            Map.entry("delivered", "DELIVERED"),
            Map.entry("failed", "FAILED"),
            Map.entry("delivery_failed", "FAILED"),
            Map.entry("cancelled", "CANCELLED"),
            Map.entry("returned", "RETURNED"));

    static final Set<String> CLOSED = Set.of("DELIVERED", "CANCELLED", "RETURNED");

    public enum Outcome { UPDATED, NOT_A_MERCHANT_ORDER, UNKNOWN_STATUS, DUPLICATE, STALE, CLOSED, UNCHANGED }

    private final MerchantOrderRepository orderRepository;

    public MerchantOrderStatusSync(MerchantOrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    /** The order status for a parcel status or event type (PARCEL_OUT_FOR_DELIVERY), if it is one. */
    public static Optional<String> orderStatusFor(String status, String eventType) {
        if (status != null && !status.isBlank()) {
            String mapped = ORDER_STATUS.get(status.trim().toLowerCase(Locale.ROOT));
            if (mapped != null) return Optional.of(mapped);
        }
        if (eventType != null && eventType.toUpperCase(Locale.ROOT).startsWith("PARCEL_")) {
            return Optional.ofNullable(ORDER_STATUS.get(eventType.substring("PARCEL_".length()).toLowerCase(Locale.ROOT)));
        }
        return Optional.empty();
    }

    /** Applies one parcel event; joins the caller's transaction so the order row stays locked until it commits. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Outcome apply(Map<String, Object> event) {
        Optional<String> next = orderStatusFor(text(event, "status"), text(event, "eventType"));
        if (next.isEmpty()) return Outcome.UNKNOWN_STATUS;

        Optional<MerchantOrder> found = first(text(event, "parcelId"), orderRepository::lockByParcelId)
                .or(() -> first(text(event, "trackingNumber"), orderRepository::lockByTrackingNumber));
        if (found.isEmpty()) return Outcome.NOT_A_MERCHANT_ORDER;
        MerchantOrder order = found.get();

        String eventId = text(event, "eventId");
        if (eventId != null && eventId.equals(order.getLastStatusEventId())) return Outcome.DUPLICATE;
        Instant occurredAt = instant(text(event, "occurredAt"));
        if (occurredAt != null && order.getStatusUpdatedAt() != null && occurredAt.isBefore(order.getStatusUpdatedAt())) {
            log.info("Ignoring out-of-order {} for order {} (applied event is newer)", next.get(), order.getId());
            return Outcome.STALE;
        }
        String current = order.getStatus() == null ? "" : order.getStatus().toUpperCase(Locale.ROOT);
        if (CLOSED.contains(current)) {
            if (!current.equals(next.get())) {
                log.warn("Order {} is {}; ignoring a later {} event", order.getId(), current, next.get());
            }
            return Outcome.CLOSED;
        }
        if (current.equals(next.get())) return Outcome.UNCHANGED;

        order.setStatus(next.get());
        order.setStatusUpdatedAt(occurredAt != null ? occurredAt : Instant.now());
        order.setLastStatusEventId(eventId);
        orderRepository.save(order);
        log.info("Order {} status {} -> {} (parcel event {})", order.getId(), current, next.get(), eventId);
        return Outcome.UPDATED;
    }

    private static Optional<MerchantOrder> first(String key, Function<String, List<MerchantOrder>> lookup) {
        if (key == null || key.isBlank()) return Optional.empty();
        List<MerchantOrder> orders = lookup.apply(key.trim());
        return orders.isEmpty() ? Optional.empty() : Optional.of(orders.get(0));
    }

    private static String text(Map<String, Object> event, String key) {
        Object value = event.get(key);
        return value == null ? null : value.toString();
    }

    private static Instant instant(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Instant.parse(value.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
