package com.swiftdrop.notification.security;

import com.swiftdrop.notification.service.NotificationService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class NotificationStreamSecurityTest {

    private static final String TEST_SECRET = "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(TEST_SECRET.getBytes(StandardCharsets.UTF_8));

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private NotificationService notificationService;

    private static String token(String userId) {
        return "Bearer " + Jwts.builder()
                .subject(userId)
                .claim("userId", userId)
                .claim("email", "customer@swiftdrop.lk")
                .claim("role", "customer")
                .issuedAt(Date.from(Instant.now().minus(1, ChronoUnit.MINUTES)))
                .expiration(Date.from(Instant.now().plus(1, ChronoUnit.HOURS)))
                .signWith(KEY)
                .compact();
    }

    @Test
    @DisplayName("Stream without a token is rejected with 401")
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/notifications/stream").accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Stream opens with a snapshot of the caller's own unread count")
    void opensWithUnreadSnapshot() throws Exception {
        String userId = UUID.randomUUID().toString();
        when(notificationService.getUnreadCount(userId)).thenReturn(4L);

        MvcResult result = mockMvc.perform(get("/api/v1/notifications/stream")
                        .header("Authorization", token(userId))
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).contains("event:snapshot").contains("\"unreadCount\":4");
    }

    @Test
    @DisplayName("Opening more streams than allowed per user returns 429, not 500")
    void perUserStreamCap() throws Exception {
        String userId = UUID.randomUUID().toString();
        when(notificationService.getUnreadCount(anyString())).thenReturn(0L);
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(get("/api/v1/notifications/stream").header("Authorization", token(userId)))
                    .andExpect(request().asyncStarted());
        }

        mockMvc.perform(get("/api/v1/notifications/stream").header("Authorization", token(userId)))
                .andExpect(status().isTooManyRequests());
    }
}
