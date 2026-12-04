package com.swiftdrop.gateway.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;


@Service
public class TrackingLookupService {

    private static final Logger logger = LoggerFactory.getLogger(TrackingLookupService.class);

    public enum Outcome { FOUND, NOT_FOUND, UNAVAILABLE }

    public record Result(Outcome outcome, JsonNode tracking) {
        static Result notFound() { return new Result(Outcome.NOT_FOUND, null); }
        static Result unavailable() { return new Result(Outcome.UNAVAILABLE, null); }
    }

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final String trackingServiceUrl;

    public TrackingLookupService(
            ObjectMapper objectMapper,
            @Value("${services.tracking.url:http://localhost:8087}") String trackingServiceUrl,
            @Value("${chatbot.tracking-lookup.timeout-ms:5000}") int timeoutMs) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(timeoutMs);
        requestFactory.setReadTimeout(timeoutMs);
        this.restTemplate = new RestTemplate(requestFactory);
        this.objectMapper = objectMapper;
        this.trackingServiceUrl = trackingServiceUrl;
    }

    /**
     * @param trackingNumber must already be validated by the caller to contain only
     *                       letters, digits and hyphens.
     */
    public Result lookup(String trackingNumber) {
        try {
            String body = restTemplate.getForObject(
                    trackingServiceUrl + "/api/v1/tracking/public/{trackingNumber}",
                    String.class,
                    trackingNumber);
            if (body == null || body.isBlank()) {
                return Result.notFound();
            }
            return new Result(Outcome.FOUND, objectMapper.readTree(body));
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Result.notFound();
            }
            logger.warn("Chatbot tracking lookup rejected [status={}]", e.getStatusCode().value());
            return Result.unavailable();
        } catch (Exception e) {
            logger.warn("Chatbot tracking lookup failed [errorType={}]", e.getClass().getSimpleName());
            return Result.unavailable();
        }
    }
}
