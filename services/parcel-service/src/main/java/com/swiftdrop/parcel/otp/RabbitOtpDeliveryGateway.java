package com.swiftdrop.parcel.otp;

import com.swiftdrop.parcel.config.RabbitMqConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Publishes transient delivery OTP events to RabbitMQ so notification-service
 * can deliver the code to the authenticated recipient without persisting the
 * plaintext OTP in parcel-service's outbox table or application logs.
 */
@Component
@ConditionalOnBean(RabbitTemplate.class)
@ConditionalOnExpression("${parcel.otp.rabbit-delivery.enabled:true} and !${parcel.otp.local-delivery.enabled:false}")
public class RabbitOtpDeliveryGateway implements OtpDeliveryGateway {

    public static final String ROUTING_KEY_PARCEL_OTP_ISSUED = "parcel.otp.issued";
    public static final String EVENT_TYPE_PARCEL_OTP_ISSUED = "PARCEL_OTP_ISSUED";

    private static final Logger log = LoggerFactory.getLogger(RabbitOtpDeliveryGateway.class);

    private final RabbitTemplate rabbitTemplate;

    public RabbitOtpDeliveryGateway(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    @Override
    public void sendOtp(OtpDeliveryCommand command) {
        if (command == null || command.challengeId() == null || command.parcelId() == null
                || command.otpCode() == null || command.otpCode().length == 0) {
            throw new IllegalArgumentException("OTP delivery command is incomplete");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", command.challengeId().toString());
        payload.put("eventType", EVENT_TYPE_PARCEL_OTP_ISSUED);
        payload.put("eventVersion", "1.0");
        payload.put("occurredAt", Instant.now().toString());
        payload.put("challengeId", command.challengeId().toString());
        payload.put("parcelId", command.parcelId());
        if (command.trackingNumber() != null && !command.trackingNumber().isBlank()) {
            payload.put("trackingNumber", command.trackingNumber());
        }
        if (command.senderId() != null && !command.senderId().isBlank()) {
            payload.put("senderId", command.senderId());
            payload.put("customerId", command.senderId());
        }
        if (command.recipientPhone() != null && !command.recipientPhone().isBlank()) {
            payload.put("recipientPhone", command.recipientPhone());
        }
        payload.put("otpCode", new String(command.otpCode()));
        if (command.expiresAt() != null) {
            payload.put("expiresAt", command.expiresAt().toString());
        }

        rabbitTemplate.convertAndSend(RabbitMqConfig.EXCHANGE_NAME, ROUTING_KEY_PARCEL_OTP_ISSUED, payload);
        log.info("Published delivery OTP event for parcel {}, challenge {}", command.parcelId(), command.challengeId());
    }
}
