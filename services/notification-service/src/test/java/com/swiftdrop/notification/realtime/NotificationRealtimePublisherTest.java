package com.swiftdrop.notification.realtime;

import com.swiftdrop.notification.dto.response.NotificationResponse;
import com.swiftdrop.notification.entity.Notification;
import com.swiftdrop.notification.entity.enums.DeliveryStatus;
import com.swiftdrop.notification.entity.enums.NotificationChannel;
import com.swiftdrop.notification.entity.enums.NotificationType;
import com.swiftdrop.notification.service.NotificationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationRealtimePublisherTest {

    @Mock
    private RabbitTemplate rabbitTemplate;
    @Mock
    private NotificationService notificationService;
    @InjectMocks
    private NotificationRealtimePublisher publisher;

    private static Notification notificationFor(String recipientId) {
        return new Notification("evt-1", "parcel-1", "TRK-1", recipientId, null, null,
                NotificationChannel.EMAIL, NotificationType.OUT_FOR_DELIVERY, "Out for delivery", "On its way",
                DeliveryStatus.SENT);
    }

    @Test
    @DisplayName("Publishes the notification with the recipient's fresh unread count")
    void publishesWithUnreadCount() {
        Notification notification = notificationFor("user-1");
        NotificationResponse dto = mock(NotificationResponse.class);
        when(notificationService.getUnreadCount("user-1")).thenReturn(3L);
        when(notificationService.toResponseDto(notification)).thenReturn(dto);

        publisher.publishAfterCommit(notification); // no transaction active: runs immediately

        ArgumentCaptor<NotificationCreatedMessage> message = ArgumentCaptor.forClass(NotificationCreatedMessage.class);
        verify(rabbitTemplate).convertAndSend(eq(NotificationRealtimeConfig.REALTIME_EXCHANGE),
                eq(NotificationRealtimeConfig.NOTIFICATION_CREATED_ROUTING_KEY), message.capture());
        assertThat(message.getValue().recipientId()).isEqualTo("user-1");
        assertThat(message.getValue().unreadCount()).isEqualTo(3L);
        assertThat(message.getValue().notification()).isSameAs(dto);
    }

    @Test
    @DisplayName("Notifications without a real recipient are never broadcast")
    void skipsAnonymousRecipients() {
        publisher.publishAfterCommit(notificationFor("cust_anonymous"));
        publisher.publishAfterCommit(notificationFor(null));

        verifyNoInteractions(rabbitTemplate, notificationService);
    }

    @Test
    @DisplayName("A broker failure is swallowed so notification processing is unaffected")
    void brokerFailureIsSwallowed() {
        when(notificationService.getUnreadCount(anyString())).thenReturn(1L);
        doThrow(new AmqpException("broker down")).when(rabbitTemplate)
                .convertAndSend(anyString(), anyString(), any(Object.class));

        assertThatCode(() -> publisher.publishAfterCommit(notificationFor("user-1"))).doesNotThrowAnyException();
    }
}
