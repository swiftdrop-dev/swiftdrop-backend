package com.swiftdrop.merchant.service;

import com.swiftdrop.merchant.entity.MerchantOrder;
import com.swiftdrop.merchant.repository.MerchantOrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantOrderStatusSyncTest {

    @Mock MerchantOrderRepository repository;
    MerchantOrderStatusSync sync;
    MerchantOrder order;

    @BeforeEach
    void setUp() {
        sync = new MerchantOrderStatusSync(repository);
        order = new MerchantOrder();
        order.setParcelId("p-1");
        order.setTrackingNumber("SWF-1");
        order.setStatus("PENDING");
        lenient().when(repository.lockByParcelId("p-1")).thenReturn(List.of(order));
        lenient().when(repository.lockByParcelId(anyString())).thenAnswer(i -> "p-1".equals(i.getArgument(0)) ? List.of(order) : List.of());
        lenient().when(repository.lockByTrackingNumber(anyString())).thenReturn(List.of());
    }

    static Map<String, Object> event(String id, String type, String status, String at) {
        Map<String, Object> e = new HashMap<>();
        e.put("eventId", id);
        e.put("eventType", type);
        e.put("status", status);
        e.put("occurredAt", at);
        e.put("parcelId", "p-1");
        e.put("trackingNumber", "SWF-1");
        return e;
    }

    @Test
    void followsTheParcelThroughItsLifecycle() {
        String[][] steps = {
                {"e1", "PARCEL_ASSIGNED", "assigned", "ASSIGNED"},
                {"e2", "PARCEL_PICKED_UP", "picked_up", "PICKED_UP"},
                {"e3", "PARCEL_IN_TRANSIT", "in_transit", "IN_TRANSIT"},
                {"e4", "PARCEL_OUT_FOR_DELIVERY", "out_for_delivery", "OUT_FOR_DELIVERY"},
                {"e5", "PARCEL_DELIVERED", "delivered", "DELIVERED"},
        };
        int minute = 0;
        for (String[] s : steps) {
            assertThat(sync.apply(event(s[0], s[1], s[2], "2026-12-05T10:0" + (minute++) + ":00Z"))).isEqualTo(MerchantOrderStatusSync.Outcome.UPDATED);
            assertThat(order.getStatus()).isEqualTo(s[3]);
        }
        assertThat(order.getLastStatusEventId()).isEqualTo("e5");
        assertThat(order.getStatusUpdatedAt()).isEqualTo(Instant.parse("2026-12-05T10:04:00Z"));
    }

    @Test
    void aRedeliveredEventChangesNothing() {
        sync.apply(event("e1", "PARCEL_PICKED_UP", "picked_up", "2026-12-05T10:00:00Z"));
        assertThat(sync.apply(event("e1", "PARCEL_PICKED_UP", "picked_up", "2026-12-05T10:00:00Z"))).isEqualTo(MerchantOrderStatusSync.Outcome.DUPLICATE);
        verify(repository, times(1)).save(order);
    }

    @Test
    void anOlderEventArrivingLateDoesNotMoveTheOrderBack() {
        sync.apply(event("e4", "PARCEL_OUT_FOR_DELIVERY", "out_for_delivery", "2026-12-05T10:04:00Z"));
        assertThat(sync.apply(event("e3", "PARCEL_IN_TRANSIT", "in_transit", "2026-12-05T10:03:00Z"))).isEqualTo(MerchantOrderStatusSync.Outcome.STALE);
        assertThat(order.getStatus()).isEqualTo("OUT_FOR_DELIVERY");
    }

    @Test
    void aFailedAttemptAndTheRetryAreBothFollowed() {
        sync.apply(event("e1", "PARCEL_FAILED", "failed", "2026-12-05T10:01:00Z"));
        assertThat(order.getStatus()).isEqualTo("FAILED");
        sync.apply(event("e2", "PARCEL_OUT_FOR_DELIVERY", "out_for_delivery", "2026-12-05T10:02:00Z"));
        assertThat(order.getStatus()).isEqualTo("OUT_FOR_DELIVERY");
        sync.apply(event("e3", "PARCEL_RETURNED", "returned", "2026-12-05T10:03:00Z"));
        assertThat(order.getStatus()).isEqualTo("RETURNED");
    }

    @Test
    void aClosedOrderStaysClosed() {
        order.setStatus("DELIVERED");
        assertThat(sync.apply(event("e9", "PARCEL_IN_TRANSIT", "in_transit", null))).isEqualTo(MerchantOrderStatusSync.Outcome.CLOSED);
        assertThat(order.getStatus()).isEqualTo("DELIVERED");
        verify(repository, never()).save(order);
    }

    @Test
    void parcelsThatAreNotMerchantOrdersAndUnknownEventsAreIgnored() {
        Map<String, Object> other = event("e1", "PARCEL_PICKED_UP", "picked_up", null);
        other.put("parcelId", "someone-else");
        other.put("trackingNumber", "SWF-9");
        assertThat(sync.apply(other)).isEqualTo(MerchantOrderStatusSync.Outcome.NOT_A_MERCHANT_ORDER);
        assertThat(sync.apply(event("e2", "COURIER_LOCATION", null, null))).isEqualTo(MerchantOrderStatusSync.Outcome.UNKNOWN_STATUS);
        verify(repository, never()).save(order);
    }

    @Test
    void theEventTypeIsUsedWhenThereIsNoStatusAndDeliveryFailedMapsToFailed() {
        assertThat(MerchantOrderStatusSync.orderStatusFor(null, "PARCEL_DELIVERY_FAILED")).contains("FAILED");
        assertThat(MerchantOrderStatusSync.orderStatusFor("DELIVERY_FAILED", null)).contains("FAILED");
        assertThat(MerchantOrderStatusSync.orderStatusFor("created", null)).contains("PENDING");
    }
}
