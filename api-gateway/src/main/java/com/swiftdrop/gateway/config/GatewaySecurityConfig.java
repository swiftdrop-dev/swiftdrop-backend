package com.swiftdrop.gateway.config;

import com.swiftdrop.gateway.security.JwtAuthenticationFilter;
import com.swiftdrop.gateway.security.JwtTokenValidator;
import com.swiftdrop.gateway.security.AuthServiceTokenStateSource;
import com.swiftdrop.gateway.security.TokenRevocationCheck;
import com.swiftdrop.gateway.security.TokenStateSource;
import org.springframework.beans.factory.annotation.Value;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class GatewaySecurityConfig {

    /** D25: auth-service's token-state endpoint, called with the gateway's own credential. */
    @Bean
    TokenStateSource tokenStateSource(@Value("${services.auth.url:http://localhost:8081}") String authServiceUrl,
                                      @Value("${gateway.security.service-token:}") String serviceToken) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        return new AuthServiceTokenStateSource(client, authServiceUrl, serviceToken);
    }

    @Bean
    TokenRevocationCheck tokenRevocationCheck(TokenStateSource source,
                                              @Value("${gateway.security.token-state.ttl:30s}") Duration ttl,
                                              @Value("${gateway.security.token-state.stale-for:5m}") Duration staleFor,
                                              @Value("${gateway.security.token-state.max-entries:10000}") int maxEntries) {
        return new TokenRevocationCheck(source, Clock.systemUTC(), ttl, staleFor, maxEntries);
    }

    @Bean
    JwtAuthenticationFilter jwtAuthenticationFilter(JwtTokenValidator tokenValidator, TokenRevocationCheck revocationCheck) {
        return new JwtAuthenticationFilter(tokenValidator, revocationCheck);
    }

    @Bean
    FilterRegistrationBean<JwtAuthenticationFilter> disableContainerRegistration(
            JwtAuthenticationFilter jwtAuthenticationFilter) {
        FilterRegistrationBean<JwtAuthenticationFilter> registration =
                new FilterRegistrationBean<>(jwtAuthenticationFilter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    SecurityFilterChain gatewaySecurityFilterChain(HttpSecurity http,
                                                   JwtAuthenticationFilter jwtAuthenticationFilter) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        // No admin role or approved quota-reset identity contract exists in Auth JWTs.
                        .requestMatchers("/api/v1/chatbot/reset").denyAll()
                        // Existing route allowlist remains temporary. User-specific chatbot operations
                        // enforce their validated-principal requirement in the controller.
                        .anyRequest().permitAll())
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
