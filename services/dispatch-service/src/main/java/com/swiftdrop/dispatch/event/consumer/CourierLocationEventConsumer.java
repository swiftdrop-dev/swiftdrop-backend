package com.swiftdrop.dispatch.event.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.dispatch.config.RabbitMqConfig;
import com.swiftdrop.dispatch.entity.CourierStatusCache;
import com.swiftdrop.dispatch.repository.CourierStatusCacheRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import com.swiftdrop.dispatch.client.CourierDirectoryClient;
import com.swiftdrop.dispatch.client.CourierSnapshot;
import com.swiftdrop.dispatch.service.ProximityMatchingService;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * Keeps {@code courier_status_cache} positions current from tracking-service, so candidate
 * ranking and auto-dispatch can use distance (D13). Only on-duty couriers' positions are kept: the
 * courier directory is asked on each fix, an off-duty courier's fix is dropped and any position held
 * for them is cleared. Positions are best effort: a malformed or older one is dropped, never retried.
 */
@Component
public class CourierLocationEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(CourierLocationEventConsumer.class);

    private final CourierStatusCacheRepository cacheRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    private final CourierDirectoryClient directory;

    @Autowired
    public CourierLocationEventConsumer(CourierStatusCacheRepository cacheRepository, ObjectMapper objectMapper,
                                        CourierDirectoryClient directory) {
        this(cacheRepository, objectMapper, directory, Clock.systemUTC());
    }

    CourierLocationEventConsumer(CourierStatusCacheRepository cacheRepository,
                                 ObjectMapper objectMapper,
                                 CourierDirectoryClient directory,
                                 Clock clock) {
        this.cacheRepository = cacheRepository;
        this.objectMapper = objectMapper;
        this.directory = directory;
        this.clock = clock;
    }

    @RabbitListener(queues = RabbitMqConfig.COURIER_LOCATION_QUEUE)
    @Transactional
    public void handleCourierLocation(Message message) {
        JsonNode payload;
        try {
            payload = objectMapper.readTree(message.getBody());
            if (payload != null && payload.isTextual()) {
                // Tolerate a JSON string that wraps the object.
                payload = objectMapper.readTree(payload.asText());
            }
        } catch (Exception ex) {
            log.warn("Dropping unreadable courier location event: {}", ex.getMessage());
            return;
        }
        apply(payload);
    }

    void apply(JsonNode payload) {
        if (payload == null) {
            return;
        }
        String courierId = payload.path("courierId").asText("").trim();
        JsonNode lat = payload.path("latitude");
        JsonNode lng = payload.path("longitude");
        if (courierId.isEmpty() || !lat.isNumber() || !lng.isNumber()
                || Math.abs(lat.asDouble()) > 90 || Math.abs(lng.asDouble()) > 180) {
            log.warn("Dropping invalid courier location event for courier [{}]", courierId);
            return;
        }

        Instant now = clock.instant();
        Instant recordedAt = parseInstant(payload.path("recordedAt").asText(null));
        // A device clock ahead of ours must not make a position look fresher than it is.
        Instant at = recordedAt == null || recordedAt.isAfter(now) ? now : recordedAt;

        CourierSnapshot onDuty;
        try {
            onDuty = directory.findOnDuty(courierId).orElse(null);
        } catch (RuntimeException ex) {
            log.warn("Dropping courier location for [{}]: courier directory unavailable ({})", courierId, ex.getMessage());
            return;
        }
        Optional<CourierStatusCache> existing = cacheRepository.findById(courierId);
        if (onDuty == null) {
            // Off duty: keep no position for them.
            existing.filter(c -> c.getCurrentLatitude() != null || Boolean.TRUE.equals(c.getIsAvailable())).ifPresent(c -> {
                c.setCurrentLatitude(null);
                c.setCurrentLongitude(null);
                c.setLastLocationUpdatedAt(null);
                c.setIsOnline(false);
                c.setIsAvailable(false);
                cacheRepository.save(c);
            });
            return;
        }
        CourierStatusCache cache = existing.orElseGet(() -> {
            CourierStatusCache created = new CourierStatusCache();
            created.setCourierId(courierId);
            return created;
        });
        if (cache.getLastLocationUpdatedAt() != null && !at.isAfter(cache.getLastLocationUpdatedAt())) {
            return; // out of order
        }
        cache.setIsOnline(true);
        cache.setIsAvailable(true);
        if (onDuty.name() != null) {
            cache.setCourierName(onDuty.name());
        }
        cache.setVehicleType(ProximityMatchingService.capabilityOf(onDuty.vehicleType()));
        cache.setCurrentLatitude(BigDecimal.valueOf(lat.asDouble()).setScale(7, RoundingMode.HALF_UP));
        cache.setCurrentLongitude(BigDecimal.valueOf(lng.asDouble()).setScale(7, RoundingMode.HALF_UP));
        cache.setLastLocationUpdatedAt(at);
        cacheRepository.save(cache);
        log.debug("Updated position for courier [{}]", courierId);
    }

    private static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (Exception ex) {
            return null;
        }
    }
}
