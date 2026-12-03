package com.swiftdrop.tracking.controller;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.swiftdrop.tracking.dto.request.CourierLocationUpdateRequest;
import com.swiftdrop.tracking.dto.response.CourierLocationUpdateResponse;
import com.swiftdrop.tracking.exception.LocationRateLimitedException;
import com.swiftdrop.tracking.exception.UnauthorizedException;
import com.swiftdrop.tracking.security.UserPrincipal;
import com.swiftdrop.tracking.service.CourierLocationService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/tracking/couriers/me")
public class CourierLocationController {

    private final CourierLocationService courierLocationService;

    public CourierLocationController(CourierLocationService courierLocationService) {
        this.courierLocationService = courierLocationService;
    }

   
    @PostMapping("/location")
    @PreAuthorize("hasRole('COURIER')")
    public ResponseEntity<CourierLocationUpdateResponse> updateLocation(
            @Valid @RequestBody CourierLocationUpdateRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof UserPrincipal principal) || principal.getId() == null) {
            throw new UnauthorizedException("Courier identity required");
        }
        CourierLocationUpdateResponse response =
                courierLocationService.recordLocation(principal.getId().toString(), request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @ExceptionHandler(LocationRateLimitedException.class)
    ResponseEntity<ProblemDetail> handleRateLimited(LocationRateLimitedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
                .body(problem);
    }
}
