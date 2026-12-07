package com.swiftdrop.courier.service;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.Optional;
import com.swiftdrop.courier.dto.response.CourierResponse;
import com.swiftdrop.courier.entity.Courier;
import com.swiftdrop.courier.exception.CourierNotFoundException;
import com.swiftdrop.courier.repository.CourierRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

@Service
@Transactional(readOnly = true)
public class CourierService {
    private final CourierRepository courierRepository;

    public CourierService(CourierRepository courierRepository) {
        this.courierRepository = courierRepository;
    }

    /**
     * Resolves a courier by directory id or by Auth user id. Dispatch refers to couriers by user id,
     * the identity Parcel checks when a courier acts; the dispatcher UI may still send a directory id.
     */
    public CourierResponse getCourierById(String id) {
        Courier courier = courierRepository.findById(id)
                .or(() -> courierRepository.findByUserId(id))
                .orElseThrow(() -> new CourierNotFoundException(id));
        return toResponse(courier);
    }

    public CourierResponse getCourierByUserId(String userId) {
        Courier courier = courierRepository.findByUserId(userId)
                .or(() -> courierRepository.findByEmail(userId))
                .or(() -> courierRepository.findById(userId))
                .orElseThrow(() -> new CourierNotFoundException(userId));
        return toResponse(courier);
    }

    /**
     * Returns the signed-in courier's directory entry, creating it on first use. Without this a
     * newly registered courier has no profile, cannot go online, and is never offered work.
     * The id is derived from the user id, so concurrent first requests create one row.
     */
    @Transactional
    public CourierResponse getOrProvisionCourier(String userId, String email) {
        Optional<Courier> existing = courierRepository.findByUserId(userId);
        if (existing.isPresent()) {
            return toResponse(existing.get());
        }
        String id = directoryIdFor(userId);
        courierRepository.insertIfAbsent(id, userId, displayName(email), email);
        return courierRepository.findById(id)
                .map(this::toResponse)
                .orElseThrow(() -> new CourierNotFoundException(userId));
    }

    static String directoryIdFor(String userId) {
        String hex = UUID.nameUUIDFromBytes(userId.getBytes(StandardCharsets.UTF_8)).toString().replace("-", "");
        return "cou_" + hex.substring(0, 16);
    }

    private static String displayName(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) {
            return "Courier";
        }
        return email.substring(0, email.indexOf('@'));
    }

    @Transactional
    public CourierResponse updateAvailability(String userId, boolean isAvailable) {
        Courier courier = courierRepository.findByUserId(userId)
                .or(() -> courierRepository.findByEmail(userId))
                .or(() -> courierRepository.findById(userId))
                .orElseThrow(() -> new CourierNotFoundException(userId));
        courier.setAvailable(isAvailable);
        Courier saved = courierRepository.save(courier);
        return toResponse(saved);
    }

    public java.util.List<CourierResponse> getAllCouriers() {
        return courierRepository.findAll().stream()
                .map(this::toListEntry)
                .toList();
    }

    public java.util.Map<String, Long> getCourierSummary() {
        java.util.List<Courier> all = courierRepository.findAll();
        long total = all.size();
        long available = all.stream().filter(c -> Boolean.TRUE.equals(c.getAvailable())).count();
        return java.util.Map.of("totalCouriers", total, "availableCouriers", available);
    }

    /** Directory list entry: no phone (D42, need-to-know); a single courier's entry has it. */
    private CourierResponse toListEntry(Courier courier) {
        CourierResponse full = toResponse(courier);
        return new CourierResponse(full.id(), full.name(), full.vehicleType(), full.vehiclePlate(), full.rating(),
                full.available(), full.deliveriesToday(), full.totalDeliveries(), full.userId(), null);
    }

    private CourierResponse toResponse(Courier courier) {
        return new CourierResponse(
                courier.getId(), courier.getName(), courier.getVehicleType(),
                courier.getVehiclePlate(), toApiRating(courier.getRating()),
                courier.getAvailable(), courier.getDeliveriesToday(), courier.getTotalDeliveries(),
                courier.getUserId(), courier.getPhone());
    }

    /**
     * The database stores rating as numeric(3, 2). The API continues to return a JSON number.
     */
    static Double toApiRating(BigDecimal rating) {
        return rating == null ? null : rating.doubleValue();
    }
}

