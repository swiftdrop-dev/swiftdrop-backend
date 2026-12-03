package com.swiftdrop.dispatch.event.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.dispatch.service.DispatchJobService;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class ParcelStatusEventConsumerTest {

    private final DispatchJobService jobService = mock(DispatchJobService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ParcelStatusEventConsumer consumer = new ParcelStatusEventConsumer(jobService, objectMapper);

    @Test
    void appliesTheParcelOutboxPayloadWhichArrivesAsAJsonString() throws Exception {
        String payload = "{\"parcelId\":\"prc_abc\",\"trackingNumber\":\"SWF-1\",\"status\":\"delivered\"}";

        consumer.handle(message(objectMapper.writeValueAsString(payload), "parcel.delivered"));

        verify(jobService).applyParcelStatus("SWF-1",
                UUID.nameUUIDFromBytes("prc_abc".getBytes(StandardCharsets.UTF_8)), "delivered");
    }

    @Test
    void fallsBackToTheRoutingKeyForStatus() {
        consumer.handle(message("{\"trackingNumber\":\"SWF-2\"}", "parcel.in_transit"));

        verify(jobService).applyParcelStatus("SWF-2", null, "in_transit");
    }

    @Test
    void malformedMessagesGoToTheDeadLetterQueue() {
        assertThatThrownBy(() -> consumer.handle(message("not json", "parcel.delivered")))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> consumer.handle(message("{\"status\":\"delivered\"}", "parcel.delivered")))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        verifyNoInteractions(jobService);
    }

    @Test
    void processingFailuresPropagateSoTheMessageIsNotLost() {
        org.mockito.Mockito.doThrow(new IllegalStateException("db down"))
                .when(jobService).applyParcelStatus(any(), any(), any());

        assertThatThrownBy(() -> consumer.handle(message("{\"trackingNumber\":\"SWF-3\",\"status\":\"delivered\"}", "parcel.delivered")))
                .isInstanceOf(IllegalStateException.class);
    }

    private static Message message(String body, String routingKey) {
        MessageProperties properties = new MessageProperties();
        properties.setReceivedRoutingKey(routingKey);
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }
}
