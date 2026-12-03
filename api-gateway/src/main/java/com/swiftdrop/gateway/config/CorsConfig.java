package com.swiftdrop.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.ArrayList;
import java.util.List;

@Configuration
public class CorsConfig implements WebMvcConfigurer {

    private final String extraOrigins;
    private final boolean allowLocalhost;

    public CorsConfig(
            @Value("${cors.allowed-origins:}") String extraOrigins,
            @Value("${cors.allow-localhost:true}") boolean allowLocalhost) {
        this.extraOrigins = extraOrigins;
        this.allowLocalhost = allowLocalhost;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        List<String> patterns = new ArrayList<>();
        if (allowLocalhost) {
            patterns.add("http://localhost:[*]");
            patterns.add("http://127.0.0.1:[*]");
        }
        if (extraOrigins != null && !extraOrigins.isBlank()) {
            for (String origin : extraOrigins.split(",")) {
                String trimmed = origin.trim();
                if (!trimmed.isEmpty() && !trimmed.contains("*")) {
                    patterns.add(trimmed);
                }
            }
        }
        if (patterns.isEmpty()) {
            return;
        }
        registry.addMapping("/**")
                .allowedOriginPatterns(patterns.toArray(String[]::new))
                .allowedMethods("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS")
                .allowedHeaders("Authorization", "Content-Type", "Accept", "Idempotency-Key", "X-API-Key")
                .exposedHeaders("Authorization")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
