package com.swiftdrop.courier.controller;

import com.swiftdrop.courier.dto.response.CourierResponse;
import com.swiftdrop.courier.security.UserPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;
import com.swiftdrop.courier.dto.response.CourierResponse;
import com.swiftdrop.courier.service.CourierService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.swiftdrop.courier.dto.request.CourierAvailabilityRequest;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

@RestController
@RequestMapping("/api/v1/couriers")
public class CourierController {
    private final CourierService courierService;

    public CourierController(CourierService courierService) {
        this.courierService = courierService;
    }

    private static UserPrincipal currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal principal && principal.getId() != null) {
            return principal;
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
    }

    /** Couriers get a directory entry on first use; an admin looking up "me" does not create one. */
    private CourierResponse myProfile(UserPrincipal user) {
        String userId = user.getId().toString();
        return "courier".equals(user.getRole())
                ? courierService.getOrProvisionCourier(userId, user.getEmail())
                : courierService.getCourierByUserId(userId);
    }

    @GetMapping("/me")
    public ResponseEntity<CourierResponse> getMyProfile() {
        return ResponseEntity.ok(myProfile(currentUser()));
    }

    @PutMapping("/me/availability")
    public ResponseEntity<CourierResponse> updateMyAvailability(@RequestBody CourierAvailabilityRequest request) {
        UserPrincipal user = currentUser();
        myProfile(user);
        return ResponseEntity.ok(courierService.updateAvailability(user.getId().toString(), request.isAvailable()));
    }

    @GetMapping("/{id}")
    public ResponseEntity<CourierResponse> getCourierById(@PathVariable String id) {
        return ResponseEntity.ok(courierService.getCourierById(id));
    }

    @GetMapping
    public ResponseEntity<java.util.List<CourierResponse>> getAllCouriers() {
        return ResponseEntity.ok(courierService.getAllCouriers());
    }

    @GetMapping("/summary")
    public ResponseEntity<java.util.Map<String, Long>> getSummary() {
        return ResponseEntity.ok(courierService.getCourierSummary());
    }
}

