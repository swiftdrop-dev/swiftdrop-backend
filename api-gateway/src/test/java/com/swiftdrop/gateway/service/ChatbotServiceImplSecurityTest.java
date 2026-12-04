package com.swiftdrop.gateway.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.gateway.exception.RateLimitExceededException;
import com.swiftdrop.gateway.service.impl.ChatbotServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ChatbotServiceImplSecurityTest {

    private static JsonNode json(String raw) throws Exception {
        return new ObjectMapper().readTree(raw);
    }

    @Test
    void trackingNumberQueriesUsePublicTrackingAndNeverCallGemini() throws Exception {
        GeminiService geminiService = mock(GeminiService.class);
        TrackingLookupService lookup = mock(TrackingLookupService.class);
        when(lookup.lookup("SD-2026-10000")).thenReturn(new TrackingLookupService.Result(
                TrackingLookupService.Outcome.FOUND,
                json("{\"trackingNumber\":\"SD-2026-10000\",\"currentStatus\":\"in_transit\","
                        + "\"timeline\":[{\"title\":\"Parcel Registered\",\"timestamp\":\"2026-10-26T01:46:37Z\"},"
                        + "{\"title\":\"In Transit\",\"location\":\"Colombo Hub\",\"timestamp\":\"2026-10-26T07:46:37Z\"}]}")));
        ChatbotServiceImpl service = new ChatbotServiceImpl(geminiService, lookup);

        var response = service.processMessage("remote-ip:test", "where is sd-2026-10000 now?");

        assertThat(response.getReply())
                .contains("SD-2026-10000")
                .contains("Status: In transit")
                .contains("Latest update: In Transit (Colombo Hub)");
        verify(geminiService, never()).generateResponse(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void unknownTrackingNumberSaysNotFound() {
        GeminiService geminiService = mock(GeminiService.class);
        TrackingLookupService lookup = mock(TrackingLookupService.class);
        when(lookup.lookup("SWF-2026-DEADBEEF")).thenReturn(new TrackingLookupService.Result(
                TrackingLookupService.Outcome.NOT_FOUND, null));
        ChatbotServiceImpl service = new ChatbotServiceImpl(geminiService, lookup);

        var response = service.processMessage("remote-ip:test", "Track SWF-2026-DEADBEEF");

        assertThat(response.getReply()).contains("couldn't find a parcel").contains("SWF-2026-DEADBEEF");
        verify(geminiService, never()).generateResponse(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void parcelQuestionWithoutNumberAsksForTrackingNumber() {
        GeminiService geminiService = mock(GeminiService.class);
        TrackingLookupService lookup = mock(TrackingLookupService.class);
        ChatbotServiceImpl service = new ChatbotServiceImpl(geminiService, lookup);

        var response = service.processMessage("remote-ip:test", "Where is my parcel?");

        assertThat(response.getReply()).isEqualTo(ChatbotServiceImpl.ASK_FOR_TRACKING_NUMBER);
        verifyNoInteractions(geminiService, lookup);
    }

    @Test
    void zeroLimitMeansUnlimited() {
        GeminiService geminiService = mock(GeminiService.class);
        when(geminiService.generateResponse(org.mockito.ArgumentMatchers.anyString())).thenReturn(Optional.empty());
        ChatbotServiceImpl service = new ChatbotServiceImpl(geminiService, mock(TrackingLookupService.class));
        ReflectionTestUtils.setField(service, "freeLimit", 0);

        for (int i = 0; i < 50; i++) {
            var response = service.processMessage("remote-ip:test", "Hello SwiftBot");
            assertThat(response.getTotalLimit()).isZero();
            assertThat(response.getRemainingUses()).isEqualTo(-1);
        }
        assertThat(service.getUsage("remote-ip:test").isLimitReached()).isFalse();
    }

    @Test
    void concurrentMessagesCannotExceedInMemoryPerKeyLimit() throws Exception {
        GeminiService geminiService = mock(GeminiService.class);
        when(geminiService.generateResponse(org.mockito.ArgumentMatchers.anyString())).thenReturn(Optional.empty());
        ChatbotServiceImpl service = new ChatbotServiceImpl(geminiService, mock(TrackingLookupService.class));
        ReflectionTestUtils.setField(service, "freeLimit", 4);

        int calls = 20;
        CountDownLatch ready = new CountDownLatch(calls);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger limited = new AtomicInteger();
        try (var executor = Executors.newFixedThreadPool(calls)) {
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < calls; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("start barrier timed out");
                    try {
                        service.processMessage("remote-ip:test-client", "Hello SwiftBot");
                        succeeded.incrementAndGet();
                    } catch (RateLimitExceededException expected) {
                        limited.incrementAndGet();
                    }
                    return null;
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (var future : futures) future.get(5, TimeUnit.SECONDS);
        }

        assertThat(succeeded.get()).isEqualTo(4);
        assertThat(limited.get()).isEqualTo(calls - 4);
        assertThat(service.getUsage("remote-ip:test-client").getUsedCount()).isEqualTo(4);
    }
}
