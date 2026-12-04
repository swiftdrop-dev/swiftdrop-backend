package com.swiftdrop.dispatch.event.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.repository.CourierStatusCacheRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CourierLocationEventConsumerTest {

    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");

    private final CourierStatusCacheRepository repository = mock(CourierStatusCacheRepository.class);
    private final CourierLocationEventConsumer consumer = new CourierLocationEventConsumer(
            repository, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));

    private static Message message(String json) {
        return new Message(json.getBytes(StandardCharsets.UTF_8), new MessageProperties());
    }

    @Test
    void storesPositionForNewCourier() {
        when(repository.findById("courier-1")).thenReturn(Optional.empty());

        consumer.handleCourierLocation(message(
                "{\"courierId\":\"courier-1\",\"latitude\":6.9270786,\"longitude\":79.8612430,"
                        + "\"recordedAt\":\"2026-12-04T09:59:50Z\"}"));

        ArgumentCaptor<CourierStatusCache> saved = ArgumentCaptor.forClass(CourierStatusCache.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getCourierId()).isEqualTo("courier-1");
        assertThat(saved.getValue().getCurrentLatitude()).isEqualByComparingTo(new BigDecimal("6.9270786"));
        assertThat(saved.getValue().getCurrentLongitude()).isEqualByComparingTo(new BigDecimal("79.8612430"));
        assertThat(saved.getValue().getLastLocationUpdatedAt()).isEqualTo(Instant.parse("2026-12-04T09:59:50Z"));
    }

    @Test
    void futureDeviceTimeIsCappedAtNow() {
        when(repository.findById("courier-1")).thenReturn(Optional.empty());

        consumer.handleCourierLocation(message(
                "{\"courierId\":\"courier-1\",\"latitude\":6.9,\"longitude\":79.8,\"recordedAt\":\"2026-12-04T11:00:00Z\"}"));

        ArgumentCaptor<CourierStatusCache> saved = ArgumentCaptor.forClass(CourierStatusCache.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getLastLocationUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void ignoresOlderPosition() {
        CourierStatusCache existing = new CourierStatusCache();
        existing.setCourierId("courier-1");
        existing.setLastLocationUpdatedAt(Instant.parse("2026-12-04T09:59:55Z"));
        when(repository.findById("courier-1")).thenReturn(Optional.of(existing));

        consumer.handleCourierLocation(message(
                "{\"courierId\":\"courier-1\",\"latitude\":6.9,\"longitude\":79.8,\"recordedAt\":\"2026-12-04T09:59:50Z\"}"));

        verify(repository, never()).save(any());
    }

    @Test
    void dropsInvalidOrUnreadablePayloads() {
        consumer.handleCourierLocation(message("not json"));
        consumer.handleCourierLocation(message("{\"courierId\":\"courier-1\",\"latitude\":200,\"longitude\":79.8}"));
        consumer.handleCourierLocation(message("{\"latitude\":6.9,\"longitude\":79.8}"));

        verify(repository, never()).save(any());
    }
}
