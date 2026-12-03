package com.swiftdrop.courier.controller;

import com.swiftdrop.courier.dto.response.CourierResponse;
import com.swiftdrop.courier.exception.ApiExceptionHandler;
import com.swiftdrop.courier.exception.CourierNotFoundException;
import com.swiftdrop.courier.service.CourierService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CourierController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(ApiExceptionHandler.class)
class CourierControllerTest {
    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private CourierService courierService;

    @Test
    void returns200AndCourierDetailsWhenFound() throws Exception {
        when(courierService.getCourierById("cou_001")).thenReturn(new CourierResponse(
                "cou_001", "Nimal Senanayake", "motorcycle", "ABC-1234",
                4.8, true, 3, 120));

        mockMvc.perform(get("/api/v1/couriers/cou_001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("cou_001"))
                .andExpect(jsonPath("$.name").value("Nimal Senanayake"))
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.rating").value(4.8))
                .andExpect(jsonPath("$.totalDeliveries").value(120));
    }

    @Test
    void returns404WithConsistentErrorBodyWhenMissing() throws Exception {
        when(courierService.getCourierById("missing"))
                .thenThrow(new CourierNotFoundException("missing"));

        mockMvc.perform(get("/api/v1/couriers/missing"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message").value("Courier not found: missing"))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    private static final java.util.UUID COURIER_USER = java.util.UUID.fromString("42c7e74e-3bf3-45fb-8423-6818000b32bf");

    private static org.springframework.test.web.servlet.request.RequestPostProcessor signedIn(String role) {
        com.swiftdrop.courier.security.UserPrincipal principal =
                new com.swiftdrop.courier.security.UserPrincipal(COURIER_USER, "nimal@example.com", role);
        return request -> {
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                    new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                            principal, null, principal.getAuthorities()));
            return request;
        };
    }

    @org.junit.jupiter.api.AfterEach
    void clearSecurityContext() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    void courierProfileComesFromTheSignedInUserAndIsProvisionedOnFirstUse() throws Exception {
        when(courierService.getOrProvisionCourier(COURIER_USER.toString(), "nimal@example.com")).thenReturn(new CourierResponse(
                "cou_001", "Nimal Senanayake", "motorcycle", "ABC-1234",
                4.8, true, 3, 120));

        mockMvc.perform(get("/api/v1/couriers/me").with(signedIn("courier")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("cou_001"))
                .andExpect(jsonPath("$.name").value("Nimal Senanayake"));
    }

    @Test
    void identityHeadersAreIgnoredWithoutAnAuthenticatedUser() throws Exception {
        mockMvc.perform(get("/api/v1/couriers/me").header("X-User-Id", "someone-else"))
                .andExpect(status().isUnauthorized());
        org.mockito.Mockito.verifyNoInteractions(courierService);
    }

    @Test
    void updatesMyAvailability() throws Exception {
        when(courierService.updateAvailability(COURIER_USER.toString(), false)).thenReturn(new CourierResponse(
                "cou_001", "Nimal Senanayake", "motorcycle", "ABC-1234",
                4.8, false, 3, 120));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/couriers/me/availability")
                        .with(signedIn("courier"))
                        .contentType("application/json")
                        .content("{\"isAvailable\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false));
        org.mockito.Mockito.verify(courierService).getOrProvisionCourier(COURIER_USER.toString(), "nimal@example.com");
    }
}
