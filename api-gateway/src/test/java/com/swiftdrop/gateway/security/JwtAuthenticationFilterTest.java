package com.swiftdrop.gateway.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtAuthenticationFilterTest {

    private static final String SECRET = "test-only-gateway-key-material-with-at-least-32-bytes";

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void clientIdentityHeadersDoNotAuthenticateRequest() throws Exception {
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(new JwtTokenValidator(SECRET), allowAll());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-User-Id", "caller-chosen-id");
        request.addHeader("X-User-Roles", "ROLE_ADMIN");
        request.addHeader("X-User-Email", "attacker@example.test");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean();
        FilterChain chain = (req, res) -> chainCalled.set(true);

        filter.doFilter(request, response, chain);

        assertTrue(chainCalled.get());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void validBearerTokenCreatesAuthenticatedPrincipalAndRole() throws Exception {
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(new JwtTokenValidator(SECRET), allowAll());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + JwtTokenValidatorTestToken.create(SECRET));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        var authentication = SecurityContextHolder.getContext().getAuthentication();
        assertTrue(authentication.isAuthenticated());
        assertEquals("courier@example.test", authentication.getName());
        assertTrue(authentication.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_COURIER")));
    }

    @Test
    void malformedSuppliedAuthorizationHeaderIsRejected() throws Exception {
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(new JwtTokenValidator(SECRET), allowAll());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Basic something");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertEquals(401, response.getStatus());
        assertFalse(SecurityContextHolder.getContext().getAuthentication() != null);
    }

    @Test
    void multipleAuthorizationHeaderValuesAreRejectedAsAmbiguous() throws Exception {
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(new JwtTokenValidator(SECRET), allowAll());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + JwtTokenValidatorTestToken.create(SECRET));
        request.addHeader("Authorization", "Bearer another-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertEquals(401, response.getStatus());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    private static TokenRevocationCheck allowAll() {
        return check(id -> java.util.Optional.of(new TokenState(true, 0)));
    }

    private static TokenRevocationCheck check(TokenStateSource source) {
        return new TokenRevocationCheck(source, java.time.Clock.systemUTC(), java.time.Duration.ofSeconds(30), java.time.Duration.ofMinutes(5), 100);
    }

    private static MockHttpServletResponse send(TokenRevocationCheck check, String token, MockFilterChain chain) throws Exception {
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(new JwtTokenValidator(SECRET), check);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Test
    void d25_aTokenOfADeactivatedAccountIsRefused() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        var response = send(check(id -> java.util.Optional.of(new TokenState(false, 1))), JwtTokenValidatorTestToken.create(SECRET), chain);
        assertEquals(401, response.getStatus());
        assertNull(chain.getRequest(), "request not passed on");
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void d25_aTokenOlderThanTheAccountsVersionIsRefusedAndTheCurrentOneAccepted() throws Exception {
        TokenRevocationCheck afterRoleChange = check(id -> java.util.Optional.of(new TokenState(true, 2)));
        assertEquals(401, send(afterRoleChange, JwtTokenValidatorTestToken.create(SECRET, 1), new MockFilterChain()).getStatus());
        MockFilterChain chain = new MockFilterChain();
        assertEquals(200, send(afterRoleChange, JwtTokenValidatorTestToken.create(SECRET, 2), chain).getStatus());
        assertTrue(chain.getRequest() != null, "current token passes");
    }

    @Test
    void d25_aTokenOfAnUnknownAccountIsRefused() throws Exception {
        assertEquals(401, send(check(id -> java.util.Optional.empty()), JwtTokenValidatorTestToken.create(SECRET), new MockFilterChain()).getStatus());
    }

    @Test
    void d25_whenTheCheckCannotBeMadeTheRequestIsRefusedWith503NotLetThrough() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        var response = send(check(id -> { throw new TokenStateUnavailableException("down"); }), JwtTokenValidatorTestToken.create(SECRET), chain);
        assertEquals(503, response.getStatus());
        assertEquals("5", response.getHeader("Retry-After"));
        assertTrue(response.getContentAsString().contains("AUTH_CHECK_UNAVAILABLE"));
        assertNull(chain.getRequest());
    }

    @Test
    void d25_aNonNumericTokenVersionIsInvalid() throws Exception {
        var key = io.jsonwebtoken.security.Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        String token = io.jsonwebtoken.Jwts.builder().subject("c").claim("role", "courier").claim("tv", "9")
                .issuedAt(new java.util.Date()).expiration(new java.util.Date(System.currentTimeMillis() + 60_000)).signWith(key).compact();
        assertEquals(401, send(allowAll(), token, new MockFilterChain()).getStatus());
    }

    /** Small test token helper keeps token construction out of production classes. */
    private static final class JwtTokenValidatorTestToken {
        static String create(String secret) {
            return create(secret, null);
        }

        static String create(String secret, Integer tokenVersion) {
            var key = io.jsonwebtoken.security.Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
            var builder = io.jsonwebtoken.Jwts.builder();
            if (tokenVersion != null) builder.claim("tv", tokenVersion);
            return builder
                    .subject("courier@example.test")
                    .claim("role", "courier")
                    .issuedAt(new java.util.Date())
                    .expiration(new java.util.Date(System.currentTimeMillis() + 60_000))
                    .signWith(key)
                    .compact();
        }
    }
}
