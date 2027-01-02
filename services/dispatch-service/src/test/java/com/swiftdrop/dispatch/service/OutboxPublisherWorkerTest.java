package com.swiftdrop.dispatch.service;

import com.swiftdrop.dispatch.config.RabbitMqConfig;
import com.swiftdrop.dispatch.entity.OutboxEvent;
import com.swiftdrop.dispatch.entity.enums.OutboxStatus;
import com.swiftdrop.dispatch.repository.OutboxEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OutboxPublisherWorkerTest {

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @Mock
    private RabbitTemplate rabbitTemplate;

    private OutboxPublisherWorker worker;

    @BeforeEach
    void setUp() {
        worker = new OutboxPublisherWorker(outboxEventRepository, rabbitTemplate,
                org.springframework.transaction.support.TransactionOperations.withoutTransaction());
    }

    @Test
    void publishPendingEvents_successfullyPublishesAndMarksPublished() {
        OutboxEvent event = new OutboxEvent("DISPATCH_JOB", "job-101", "JOB_CREATED", "{\"jobId\":\"job-101\"}");
        event.setId(UUID.randomUUID());
        when(outboxEventRepository.findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING))
                .thenReturn(List.of(event));

        worker.publishPendingEvents();

        verify(rabbitTemplate).convertAndSend(
                eq(RabbitMqConfig.EXCHANGE_NAME),
                eq("dispatch.job.created"),
                eq("{\"jobId\":\"job-101\"}")
        );
        assertEquals(OutboxStatus.PUBLISHED, event.getStatus());
        assertNotNull(event.getPublishedAt());
        verify(outboxEventRepository).saveAll(List.of(event));
    }

    @Test
    void publishPendingEvents_handlesBrokerExceptionAndIncrementsRetry() {
        OutboxEvent event = new OutboxEvent("DISPATCH_JOB", "job-101", "COURIER_ASSIGNED", "{\"jobId\":\"job-101\"}");
        event.setId(UUID.randomUUID());
        when(outboxEventRepository.findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING))
                .thenReturn(List.of(event));
        doThrow(new AmqpException("Broker connection error"))
                .when(rabbitTemplate).convertAndSend(anyString(), anyString(), anyString());

        worker.publishPendingEvents();

        assertEquals(OutboxStatus.PENDING, event.getStatus());
        assertEquals(1, event.getRetryCount());
        assertTrue(event.getLastError().contains("Broker connection error"));
        verify(outboxEventRepository).saveAll(List.of(event));
    }

    // ── D39: a burst is drained in one cycle, up to a cap, instead of 50 events per 5-second cycle ──

    private static java.util.List<OutboxEvent> batch(int n) {
        java.util.List<OutboxEvent> events = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) events.add(new OutboxEvent("DISPATCH_JOB", "burst-" + i, "DispatchJobCancelledEvent", "{\"n\":" + i + "}"));
        return events;
    }

    @org.junit.jupiter.api.Test
    void d39_keepsPublishingWhileBatchesComeBackFullThenStopsAtAPartialOne() {
        when(outboxEventRepository.findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING))
                .thenReturn(batch(50), batch(50), batch(50), batch(7), batch(50));
        worker.publishPendingEvents();
        org.mockito.Mockito.verify(outboxEventRepository, org.mockito.Mockito.times(4)).findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING);
        org.mockito.Mockito.verify(outboxEventRepository, org.mockito.Mockito.times(4)).saveAll(org.mockito.ArgumentMatchers.anyList());
    }

    @org.junit.jupiter.api.Test
    void d39_yieldsAfterTenFullBatchesInOneCycle() {
        when(outboxEventRepository.findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING)).thenAnswer(i -> batch(50));
        worker.publishPendingEvents();
        org.mockito.Mockito.verify(outboxEventRepository, org.mockito.Mockito.times(OutboxPublisherWorker.MAX_BATCHES_PER_CYCLE))
                .findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING);
        org.assertj.core.api.Assertions.assertThat(OutboxPublisherWorker.MAX_BATCHES_PER_CYCLE).isEqualTo(10);
    }

    @org.junit.jupiter.api.Test
    void d39_aPublishFailureEndsTheCycle() {
        java.util.List<OutboxEvent> first = batch(50);
        when(outboxEventRepository.findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING)).thenReturn(first, batch(50));
        org.mockito.Mockito.doThrow(new org.springframework.amqp.AmqpConnectException(new java.net.ConnectException("down")))
                .when(rabbitTemplate).convertAndSend(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(Object.class));
        worker.publishPendingEvents();
        org.mockito.Mockito.verify(outboxEventRepository, org.mockito.Mockito.times(1)).findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING);
        org.assertj.core.api.Assertions.assertThat(first.get(0).getRetryCount()).isZero();
        org.assertj.core.api.Assertions.assertThat(first.get(0).getStatus()).isEqualTo(OutboxStatus.PENDING);
        org.assertj.core.api.Assertions.assertThat(first.get(1).getStatus()).isEqualTo(OutboxStatus.PENDING);
    }
}
