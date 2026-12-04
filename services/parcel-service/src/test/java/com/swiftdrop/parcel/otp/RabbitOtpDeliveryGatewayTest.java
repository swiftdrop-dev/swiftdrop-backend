package com.swiftdrop.parcel.otp;

import com.swiftdrop.parcel.config.RabbitMqConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RabbitOtpDeliveryGatewayTest {

    @Mock
    private RabbitTemplate rabbitTemplate;

    @Mock
    private OtpChallengeWriter writer;

    @Test
    @SuppressWarnings("unchecked")
    void sendOtpPublishesParcelOtpIssuedEventToExchange() {
        RabbitOtpDeliveryGateway gateway = new RabbitOtpDeliveryGateway(rabbitTemplate);
        UUID challengeId = UUID.randomUUID();
        Instant expiresAt = Instant.now().plusSeconds(300);

        OtpDeliveryCommand command = new OtpDeliveryCommand(
                challengeId,
                "parcel-123",
                "SD-TRK-001",
                "cust-42",
                "+94771234567",
                "654321".toCharArray(),
                expiresAt
        );

        gateway.sendOtp(command);

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(rabbitTemplate).convertAndSend(
                eq(RabbitMqConfig.EXCHANGE_NAME),
                eq(RabbitOtpDeliveryGateway.ROUTING_KEY_PARCEL_OTP_ISSUED),
                payloadCaptor.capture()
        );

        Map<String, Object> payload = payloadCaptor.getValue();
        assertEquals(challengeId.toString(), payload.get("eventId"));
        assertEquals(RabbitOtpDeliveryGateway.EVENT_TYPE_PARCEL_OTP_ISSUED, payload.get("eventType"));
        assertEquals(challengeId.toString(), payload.get("challengeId"));
        assertEquals("parcel-123", payload.get("parcelId"));
        assertEquals("SD-TRK-001", payload.get("trackingNumber"));
        assertEquals("cust-42", payload.get("senderId"));
        assertEquals("cust-42", payload.get("customerId"));
        assertEquals("+94771234567", payload.get("recipientPhone"));
        assertEquals("654321", payload.get("otpCode"));
        assertEquals(expiresAt.toString(), payload.get("expiresAt"));
        assertNotNull(payload.get("occurredAt"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void otpChallengeServiceIssuesViaRabbitGatewayAndZeroesCode() {
        RabbitOtpDeliveryGateway gateway = new RabbitOtpDeliveryGateway(rabbitTemplate);
        OtpChallengeService service = new OtpChallengeService(writer, Optional.of(gateway));

        UUID challengeId = UUID.randomUUID();
        Instant expiresAt = Instant.now().plusSeconds(300);
        Instant resendAt = Instant.now().plusSeconds(60);
        OtpChallengeReceipt receipt = new OtpChallengeReceipt(challengeId, expiresAt, resendAt, "+94*****4567");
        char[] rawCode = "987654".toCharArray();

        PreparedOtpDelivery prepared = new PreparedOtpDelivery(
                receipt, "parcel-555", "SD-TRK-555", "cust-99", "+94779994567", rawCode
        );
        when(writer.prepare("parcel-555", "courier-1")).thenReturn(prepared);

        OtpChallengeReceipt returned = service.issue("parcel-555", "courier-1");

        assertEquals(receipt, returned);
        assertArrayEquals(new char[]{'\0', '\0', '\0', '\0', '\0', '\0'}, rawCode);

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(rabbitTemplate).convertAndSend(
                eq(RabbitMqConfig.EXCHANGE_NAME),
                eq(RabbitOtpDeliveryGateway.ROUTING_KEY_PARCEL_OTP_ISSUED),
                payloadCaptor.capture()
        );
        assertEquals("987654", payloadCaptor.getValue().get("otpCode"));
        assertEquals("cust-99", payloadCaptor.getValue().get("senderId"));
    }

    @Test
    void otpChallengeServiceInvalidatesChallengeWhenRabbitDeliveryFails() {
        RabbitOtpDeliveryGateway gateway = new RabbitOtpDeliveryGateway(rabbitTemplate);
        OtpChallengeService service = new OtpChallengeService(writer, Optional.of(gateway));

        UUID challengeId = UUID.randomUUID();
        Instant expiresAt = Instant.now().plusSeconds(300);
        Instant resendAt = Instant.now().plusSeconds(60);
        OtpChallengeReceipt receipt = new OtpChallengeReceipt(challengeId, expiresAt, resendAt, "+94*****4567");
        char[] rawCode = "112233".toCharArray();

        PreparedOtpDelivery prepared = new PreparedOtpDelivery(
                receipt, "parcel-err", "SD-TRK-ERR", "cust-77", "+94770004567", rawCode
        );
        when(writer.prepare("parcel-err", "courier-1")).thenReturn(prepared);
        doThrow(new AmqpException("Broker unavailable"))
                .when(rabbitTemplate)
                .convertAndSend(eq(RabbitMqConfig.EXCHANGE_NAME), eq(RabbitOtpDeliveryGateway.ROUTING_KEY_PARCEL_OTP_ISSUED), any(Object.class));

        assertThrows(OtpDeliveryUnavailableException.class, () -> service.issue("parcel-err", "courier-1"));

        verify(writer).invalidateAfterDeliveryFailure("parcel-err", challengeId);
        assertArrayEquals(new char[]{'\0', '\0', '\0', '\0', '\0', '\0'}, rawCode);
    }

    @Test
    void otpDeliveryCommandToStringRedactsSensitiveFields() {
        OtpDeliveryCommand command = new OtpDeliveryCommand(
                UUID.randomUUID(),
                "parcel-1",
                "SD-1",
                "cust-1",
                "+94771234567",
                "424242".toCharArray(),
                Instant.now().plusSeconds(300)
        );
        String rendered = command.toString();
        assertFalse(rendered.contains("424242"));
        assertFalse(rendered.contains("+94771234567"));
    }
}
