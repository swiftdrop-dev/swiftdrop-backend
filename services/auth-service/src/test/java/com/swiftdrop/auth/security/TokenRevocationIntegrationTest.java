package com.swiftdrop.auth.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.auth.entity.Role;
import com.swiftdrop.auth.entity.User;
import com.swiftdrop.auth.exception.TokenRefreshRefusedException;
import com.swiftdrop.auth.repository.UserRepository;
import com.swiftdrop.auth.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** D25: token versions, refresh, and the gateway's token-state endpoint. */
@SpringBootTest(properties = {
        "DB_URL=jdbc:h2:mem:auth-revocation-tests;DB_CLOSE_DELAY=-1;USER=sa;PASSWORD=test-only-h2-password",
        "DB_USERNAME=sa",
        "DB_PASSWORD=test-only-h2-password",
        "JWT_SECRET=test-only-not-a-production-secret-with-32-bytes-minimum",
        "GATEWAY_SERVICE_TOKEN=test-only-gateway-service-credential",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TokenRevocationIntegrationTest {

    private static final String GATEWAY_CREDENTIAL = "test-only-gateway-service-credential";

    @Autowired MockMvc mockMvc;
    @Autowired UserRepository users;
    @Autowired AuthService authService;
    @Autowired JwtUtil jwtUtil;
    @Autowired ObjectMapper json;

    private User admin, customer;
    private String adminToken, customerToken;

    @BeforeEach
    void setUp() {
        users.deleteAll();
        admin = users.save(new User("Admin", "admin@revoke.lk", "x", "0110000000", Role.admin, true));
        customer = users.save(new User("Customer", "customer@revoke.lk", "x", "0770000000", Role.customer, true));
        adminToken = jwtUtil.generateToken(admin.getId(), admin.getEmail(), "admin", 0, Instant.now());
        customerToken = jwtUtil.generateToken(customer.getId(), customer.getEmail(), "customer", 0, Instant.now());
    }

    private JsonNode refresh(String token, int expectedStatus) throws Exception {
        var body = mockMvc.perform(post("/api/v1/auth/refresh").header("Authorization", "Bearer " + token))
                .andExpect(status().is(expectedStatus)).andReturn().getResponse().getContentAsString();
        return body.isBlank() ? null : json.readTree(body);
    }

    private int version(User u) {
        return users.findById(u.getId()).orElseThrow().getTokenVersion();
    }

    @Test
    void refreshGivesAnActiveUserAFreshTokenWithTheSameSessionStart() throws Exception {
        Instant signedIn = Instant.now().minus(Duration.ofHours(3)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        String old = jwtUtil.generateToken(customer.getId(), customer.getEmail(), "customer", 0, signedIn);
        JsonNode r = refresh(old, 200);
        String fresh = r.get("token").asText();
        assertThat(jwtUtil.isTokenValid(fresh)).isTrue();
        assertThat(jwtUtil.extractUserId(fresh)).isEqualTo(customer.getId());
        assertThat(jwtUtil.extractRole(fresh)).isEqualTo("customer");
        assertThat(jwtUtil.extractTokenVersion(fresh)).isZero();
        assertThat(jwtUtil.extractAuthTime(fresh)).as("session cap counts from the original sign-in").isEqualTo(signedIn);
    }

    @Test
    void refreshIsRefusedWithoutAValidToken() throws Exception {
        mockMvc.perform(post("/api/v1/auth/refresh")).andExpect(status().is4xxClientError());
        mockMvc.perform(post("/api/v1/auth/refresh").header("Authorization", "Bearer not.a.token")).andExpect(status().is4xxClientError());
    }

    @Test
    void refreshIsRefusedOnceTheSessionIsOlderThanSevenDays() {
        Instant eightDaysAgo = Instant.now().minus(Duration.ofDays(8));
        assertThatThrownBy(() -> authService.refresh(customer.getId(), 0, eightDaysAgo))
                .isInstanceOf(TokenRefreshRefusedException.class).hasMessageContaining("expired");
    }

    @Test
    void deactivationRevokesIssuedTokensAndReactivationDoesNotBringThemBack() throws Exception {
        mockMvc.perform(patch("/api/v1/auth/admin/users/" + customer.getId() + "/status")
                        .header("Authorization", "Bearer " + adminToken).contentType("application/json").content("{\"active\":false}"))
                .andExpect(status().isOk());
        assertThat(version(customer)).isEqualTo(1);
        refresh(customerToken, 403); // inactive account: refused before the refresh is considered

        mockMvc.perform(patch("/api/v1/auth/admin/users/" + customer.getId() + "/status")
                        .header("Authorization", "Bearer " + adminToken).contentType("application/json").content("{\"active\":true}"))
                .andExpect(status().isOk());
        assertThat(version(customer)).as("reactivation moves the version on again").isEqualTo(2);
        refresh(customerToken, 401);
        String afterReactivation = jwtUtil.generateToken(customer.getId(), customer.getEmail(), "customer", 2, Instant.now());
        refresh(afterReactivation, 200);
        mockMvc.perform(get("/api/v1/auth/admin/users").header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aRoleChangeRevokesTokensNamingTheOldRole() throws Exception {
        User dispatcher = users.save(new User("Disp", "disp@revoke.lk", "x", "0771111111", Role.admin, true));
        String oldAdminToken = jwtUtil.generateToken(dispatcher.getId(), dispatcher.getEmail(), "admin", 0, Instant.now());
        mockMvc.perform(get("/api/v1/auth/admin/users").header("Authorization", "Bearer " + oldAdminToken)).andExpect(status().isOk());

        mockMvc.perform(put("/api/v1/auth/admin/users/" + dispatcher.getId() + "/role")
                        .header("Authorization", "Bearer " + adminToken).contentType("application/json").content("{\"role\":\"dispatcher\"}"))
                .andExpect(status().isOk());
        assertThat(version(dispatcher)).isEqualTo(1);
        mockMvc.perform(get("/api/v1/auth/admin/users").header("Authorization", "Bearer " + oldAdminToken))
                .andExpect(status().isUnauthorized());
        refresh(oldAdminToken, 401);

        // Setting the same role again changes nothing and revokes nothing.
        String current = jwtUtil.generateToken(dispatcher.getId(), dispatcher.getEmail(), "dispatcher", 1, Instant.now());
        mockMvc.perform(put("/api/v1/auth/admin/users/" + dispatcher.getId() + "/role")
                        .header("Authorization", "Bearer " + adminToken).contentType("application/json").content("{\"role\":\"dispatcher\"}"))
                .andExpect(status().isOk());
        assertThat(version(dispatcher)).isEqualTo(1);
        assertThat(refresh(current, 200).get("role").asText()).isEqualTo("dispatcher");
    }

    @Test
    void tokenStateAnswersTheGatewayOnly() throws Exception {
        String path = "/internal/users/" + customer.getId() + "/token-state";
        mockMvc.perform(get(path).header(GatewayServiceAuthenticationFilter.HEADER, GATEWAY_CREDENTIAL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.tokenVersion").value(0));
        mockMvc.perform(get("/internal/users/no-such-user/token-state").header(GatewayServiceAuthenticationFilter.HEADER, GATEWAY_CREDENTIAL))
                .andExpect(status().isNotFound());

        mockMvc.perform(get(path)).andExpect(status().isForbidden());
        mockMvc.perform(get(path).header("Authorization", "Bearer " + adminToken)).andExpect(status().isForbidden());
        mockMvc.perform(get(path).header(GatewayServiceAuthenticationFilter.HEADER, "wrong-credential")).andExpect(status().isUnauthorized());
    }

    @Test
    void anOldTokenWithoutTheNewClaimsCountsAsVersionZero() {
        String legacy = jwtUtil.generateToken(customer.getId(), customer.getEmail(), "customer");
        assertThat(jwtUtil.extractTokenVersion(legacy)).isZero();
    }
}
