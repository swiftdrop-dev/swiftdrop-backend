package com.swiftdrop.dispatch.event.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.dispatch.config.RabbitMqConfig;
import com.swiftdrop.dispatch.service.DispatchJobService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Keeps dispatch jobs in step with the parcel lifecycle. Events are applied forward-only, so
 * duplicates and replays are no-ops. Malformed messages and processing failures go to the DLQ.
 */
@Component
@ConditionalOnClass(RabbitListener.class)
public class ParcelStatusEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(ParcelStatusEventConsumer.class);

    private final DispatchJobService jobService;
    private final ObjectMapper objectMapper;

    public ParcelStatusEventConsumer(DispatchJobService jobService, ObjectMapper objectMapper) {
        this.jobService = jobService;
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = RabbitMqConfig.PARCEL_STATUS_QUEUE)
    public void handle(Message message) {
        JsonNode event = parse(message);
        String trackingNumber = text(event, "trackingNumber");
        String parcelId = text(event, "parcelId");
        String status = text(event, "status");
        if (status == null && message.getMessageProperties() != null) {
            status = statusFromRoutingKey(message.getMessageProperties().getReceivedRoutingKey());
        }
        if (status == null || (trackingNumber == null && parcelId == null)) {
            throw new AmqpRejectAndDontRequeueException("Parcel status event is missing status or parcel identity");
        }
        jobService.applyParcelStatus(trackingNumber, parcelUuid(parcelId), status);
    }

    private JsonNode parse(Message message) {
        try {
            JsonNode node = objectMapper.readTree(new String(message.getBody(), StandardCharsets.UTF_8));
            if (node != null && node.isTextual()) {
                node = objectMapper.readTree(node.asText());
            }
            if (node == null || !node.isObject()) {
                throw new AmqpRejectAndDontRequeueException("Parcel status event is not a JSON object");
            }
            return node;
        } catch (AmqpRejectAndDontRequeueException rejected) {
            throw rejected;
        } catch (Exception malformed) {
            log.warn("Discarding malformed parcel status event to DLQ: {}", malformed.getMessage());
            throw new AmqpRejectAndDontRequeueException("Malformed parcel status event", malformed);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || value.asText().isBlank() ? null : value.asText();
    }

    static String statusFromRoutingKey(String routingKey) {
        if (routingKey == null || !routingKey.startsWith("parcel.")) {
            return null;
        }
        return routingKey.substring("parcel.".length());
    }

    /** Same mapping ParcelCreatedEventConsumer used when it created the job. */
    static UUID parcelUuid(String parcelId) {
        if (parcelId == null) {
            return null;
        }
        try {
            return UUID.fromString(parcelId);
        } catch (IllegalArgumentException notUuid) {
            return UUID.nameUUIDFromBytes(parcelId.getBytes(StandardCharsets.UTF_8));
        }
    }
}
