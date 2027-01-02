package com.swiftdrop.dispatch.service;

import org.springframework.amqp.AmqpAuthenticationException;
import org.springframework.amqp.AmqpTimeoutException;
import org.springframework.amqp.AmqpIOException;
import org.springframework.amqp.AmqpConnectException;
import com.swiftdrop.dispatch.config.RabbitMqConfig;
import com.swiftdrop.dispatch.entity.OutboxEvent;
import com.swiftdrop.dispatch.entity.enums.OutboxStatus;
import com.swiftdrop.dispatch.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

@Component
@ConditionalOnBean(RabbitTemplate.class)
public class OutboxPublisherWorker {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisherWorker.class);
    private static final int MAX_RETRIES = 5;

    /** Rows read per batch (the repository query's limit). */
    static final int BATCH_SIZE = 50;
    /**
     * D39: while batches come back full, keep publishing in the same cycle, up to this many batches (500 events),
     * then yield until the next cycle. A burst no longer holds back live events by a minute or more.
     */
    static final int MAX_BATCHES_PER_CYCLE = 10;

    private final OutboxEventRepository outboxEventRepository;
    private final RabbitTemplate rabbitTemplate;
    private final TransactionOperations transactions;

    @Autowired
    public OutboxPublisherWorker(OutboxEventRepository outboxEventRepository, RabbitTemplate rabbitTemplate,
                                 PlatformTransactionManager transactionManager) {
        this(outboxEventRepository, rabbitTemplate, new TransactionTemplate(transactionManager));
    }

    OutboxPublisherWorker(OutboxEventRepository outboxEventRepository, RabbitTemplate rabbitTemplate,
                          TransactionOperations transactions) {
        this.outboxEventRepository = outboxEventRepository;
        this.rabbitTemplate = rabbitTemplate;
        this.transactions = transactions;
    }

    @Scheduled(fixedDelayString = "${outbox.publisher.delay-ms:5000}", initialDelayString = "${outbox.publisher.initial-delay-ms:5000}")
    public void publishPendingEvents() {
        for (int batch = 0; batch < MAX_BATCHES_PER_CYCLE; batch++) {
            // Each batch commits on its own, so a long drain does not hold one transaction open.
            Boolean more = transactions.execute(status -> publishBatch());
            if (!Boolean.TRUE.equals(more)) {
                return;
            }
        }
        log.info("Outbox still has pending events after {} batches; continuing next cycle", MAX_BATCHES_PER_CYCLE);
    }

    /** Publishes up to BATCH_SIZE pending events, oldest first; true if the batch was full and fully published. */
    boolean publishBatch() {
        List<OutboxEvent> pending = outboxEventRepository.findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING);
        if (pending.isEmpty()) {
            return false;
        }

        log.debug("Found {} pending dispatch outbox events to publish", pending.size());

        for (OutboxEvent event : pending) {
            String routingKey = "dispatch." + event.getEventType().toLowerCase().replace('_', '.');
            try {
                rabbitTemplate.convertAndSend(RabbitMqConfig.EXCHANGE_NAME, routingKey, event.getPayload());
                if ("DispatchJobAcceptedEvent".equalsIgnoreCase(event.getEventType())) {
                    rabbitTemplate.convertAndSend(RabbitMqConfig.EXCHANGE_NAME, "courier.accepted", event.getPayload());
                } else if ("DispatchJobAssignedEvent".equalsIgnoreCase(event.getEventType())) {
                    rabbitTemplate.convertAndSend(RabbitMqConfig.EXCHANGE_NAME, "dispatch.assigned", event.getPayload());
                } else if ("DispatchJobDeclinedEvent".equalsIgnoreCase(event.getEventType())) {
                    rabbitTemplate.convertAndSend(RabbitMqConfig.EXCHANGE_NAME, "courier.declined", event.getPayload());
                }
                event.setStatus(OutboxStatus.PUBLISHED);
                event.setPublishedAt(Instant.now());
                event.setLastError(null);
                log.info("Published dispatch outbox event [id={}, type={}, routingKey={}]", event.getId(), event.getEventType(), routingKey);
            } catch (AmqpConnectException | AmqpIOException | AmqpTimeoutException | AmqpAuthenticationException ex) {
                // The broker is unreachable, which says nothing about this event: keep it pending without using up
                // its retries, or an outage longer than MAX_RETRIES cycles would drop events for good.
                event.setLastError(ex.getMessage());
                log.warn("Message broker unavailable; outbox event [id={}] stays pending: {}", event.getId(), ex.getMessage());
                outboxEventRepository.saveAll(pending);
                return false;
            } catch (Exception ex) {
                int retries = (event.getRetryCount() != null ? event.getRetryCount() : 0) + 1;
                event.setRetryCount(retries);
                event.setLastError(ex.getMessage());
                if (retries >= MAX_RETRIES) {
                    event.setStatus(OutboxStatus.FAILED);
                    log.error("Dispatch outbox event exceeded max retries [id={}, type={}], marked as FAILED: {}",
                            event.getId(), event.getEventType(), ex.getMessage());
                } else {
                    log.warn("Failed to publish dispatch outbox event [id={}, retry={}/{}]: {}",
                            event.getId(), retries, MAX_RETRIES, ex.getMessage());
                }
                outboxEventRepository.saveAll(pending);
                return false; // Stop on broker failure; the next scheduled cycle retries
            }
        }
        outboxEventRepository.saveAll(pending);
        return pending.size() >= BATCH_SIZE;
    }
}
