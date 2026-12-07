package com.swiftdrop.notification.event.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftdrop.notification.entity.Notification;
import com.swiftdrop.notification.entity.enums.NotificationChannel;
import com.swiftdrop.notification.entity.enums.NotificationType;
import com.swiftdrop.notification.provider.NotificationDispatcher;
import com.swiftdrop.notification.realtime.NotificationRealtimePublisher;
import com.swiftdrop.notification.repository.NotificationRepository;
import com.swiftdrop.notification.service.template.NotificationTemplateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeliveryOtpNotificationTest {

    @Mock
    private NotificationRepository repository;

    @Mock
    private NotificationDispatcher dispatcher;

    @Mock
    private NotificationRealtimePublisher realtimePublisher;

    private NotificationLifecycleEventConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new NotificationLifecycleEventConsumer(
                repository,
                new NotificationTemplateService(),
                dispatcher,
                new ObjectMapper(),
                realtimePublisher
        );
    }

    @Test
    void handleParcelOtpIssuedCreatesSmsNotificationAndPublishesRealtime() {
        String eventId = UUID.randomUUID().toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId);
        payload.put("eventType", "PARCEL_OTP_ISSUED");
        payload.put("parcelId", "parcel-100");
        payload.put("trackingNumber", "SD-TRK-100");
        payload.put("senderId", "cust-100");
        payload.put("recipientPhone", "+94771234567");
        payload.put("otpCode", "839201");

        when(repository.existsByEventId(eventId)).thenReturn(false);
        when(repository.saveAndFlush(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));
        when(repository.save(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));

        consumer.handleLifecycleEvent(payload);

        ArgumentCaptor<Notification> savedCaptor = ArgumentCaptor.forClass(Notification.class);
        verify(repository).saveAndFlush(savedCaptor.capture());
        Notification saved = savedCaptor.getValue();

        assertEquals(eventId, saved.getEventId());
        assertEquals(NotificationType.DELIVERY_OTP, saved.getNotificationType());
        assertEquals(NotificationChannel.SMS, saved.getChannel());
        assertEquals("cust-100", saved.getRecipientId());
        assertEquals("+94771234567", saved.getRecipientPhone());
        assertTrue(saved.getSubject().contains("SD-TRK-100"));
        assertTrue(saved.getMessage().contains("839201"));

        verify(dispatcher).dispatch(saved);
        verify(realtimePublisher).publishAfterCommit(saved);
    }

    @Test
    void handleDuplicateParcelOtpIssuedIsSkippedIdempotently() {
        String eventId = UUID.randomUUID().toString();
        Map<String, Object> payload = Map.of(
                "eventId", eventId,
                "eventType", "PARCEL_OTP_ISSUED",
                "parcelId", "parcel-100",
                "trackingNumber", "SD-TRK-100",
                "senderId", "cust-100",
                "otpCode", "839201"
        );

        when(repository.existsByEventId(eventId)).thenReturn(true);

        consumer.handleLifecycleEvent(payload);

        verify(repository, never()).saveAndFlush(any());
        verify(dispatcher, never()).dispatch(any());
        verify(realtimePublisher, never()).publishAfterCommit(any());
    }

    @Test
    void handleParcelOtpIssuedWithoutRecipientIsRejectedSafely() {
        String eventId = UUID.randomUUID().toString();
        Map<String, Object> payload = Map.of(
                "eventId", eventId,
                "eventType", "PARCEL_OTP_ISSUED",
                "parcelId", "parcel-100",
                "trackingNumber", "SD-TRK-100",
                "otpCode", "839201"
        );

        when(repository.existsByEventId(eventId)).thenReturn(false);

        consumer.handleLifecycleEvent(payload);

        verify(repository, never()).saveAndFlush(any());
        verify(dispatcher, never()).dispatch(any());
        verify(realtimePublisher, never()).publishAfterCommit(any());
    }

    @Test
    void handleParcelOtpIssuedWithoutOtpCodeIsRejectedSafely() {
        String eventId = UUID.randomUUID().toString();
        Map<String, Object> payload = Map.of(
                "eventId", eventId,
                "eventType", "PARCEL_OTP_ISSUED",
                "parcelId", "parcel-100",
                "trackingNumber", "SD-TRK-100",
                "senderId", "cust-100",
                "otpCode", "   "
        );

        when(repository.existsByEventId(eventId)).thenReturn(false);

        consumer.handleLifecycleEvent(payload);

        verify(repository, never()).saveAndFlush(any());
        verify(dispatcher, never()).dispatch(any());
        verify(realtimePublisher, never()).publishAfterCommit(any());
    }
}
