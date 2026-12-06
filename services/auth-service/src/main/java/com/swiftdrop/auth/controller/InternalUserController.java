package com.swiftdrop.auth.controller;

import com.swiftdrop.auth.dto.response.TokenStateResponse;
import com.swiftdrop.auth.service.AuthService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * D25: service-to-service endpoints for the API gateway only (GATEWAY_SERVICE_TOKEN). Not routed by the gateway, so
 * not reachable from outside the cluster.
 */
@RestController
@RequestMapping("/internal/users")
public class InternalUserController {

    private final AuthService authService;

    public InternalUserController(AuthService authService) {
        this.authService = authService;
    }

    /** {active, tokenVersion} for a user; 404 when the account does not exist (the gateway then refuses its tokens). */
    @GetMapping("/{userId}/token-state")
    public ResponseEntity<TokenStateResponse> tokenState(@PathVariable String userId) {
        return authService.tokenState(userId).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }
}
