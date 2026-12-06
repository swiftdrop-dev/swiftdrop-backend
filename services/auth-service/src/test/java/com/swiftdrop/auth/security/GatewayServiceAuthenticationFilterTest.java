package com.swiftdrop.auth.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayServiceAuthenticationFilterTest {

    @Test
    void anUnsetCredentialMatchesNothing() {
        assertThat(GatewayServiceAuthenticationFilter.matches("", "")).isFalse();
        assertThat(GatewayServiceAuthenticationFilter.matches(null, "x")).isFalse();
        assertThat(GatewayServiceAuthenticationFilter.matches("secret", "")).isFalse();
        assertThat(GatewayServiceAuthenticationFilter.matches("secret", "Secret")).isFalse();
        assertThat(GatewayServiceAuthenticationFilter.matches("secret", "secret")).isTrue();
    }
}
