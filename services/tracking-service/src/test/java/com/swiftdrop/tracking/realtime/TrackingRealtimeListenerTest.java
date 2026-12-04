package com.swiftdrop.tracking.realtime;

import com.swiftdrop.tracking.dto.response.TrackingTimelineItemDto;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;

import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class TrackingRealtimeListenerTest {

    private static final Instant AT = Instant.parse("2026-12-04T09:30:00Z");

    private final SseHub hub = mock(SseHub.class);
    private final TrackingRealtimeListener listener = new TrackingRealtimeListener(hub);
    // Same converters as the publishing RabbitTemplate and the realtime listener container.
    private final Jackson2JsonMessageConverter sender = new Jackson2JsonMessageConverter();
    private final Jackson2JsonMessageConverter receiver =
            new Jackson2JsonMessageConverter(TrackingRealtimeConfig.class.getPackageName());

    @Test
    @SuppressWarnings("unchecked")
    void locationReachesOnlyOwnerStreamsOfEveryCarriedParcel() {
        CourierLocationView view = new CourierLocationView(6.927079, 79.861244, 12.0, null, null, AT);

        listener.onLocation((CourierLocationMessage) roundTrip(new CourierLocationMessage(List.of("TRK-1", "TRK-2"), view)));

        ArgumentCaptor<Predicate<SseHub.Audience>> audience = ArgumentCaptor.forClass(Predicate.class);
        verify(hub).publish(eq("TRK-1"), audience.capture(), eq("location"), eq(view));
        verify(hub).publish(eq("TRK-2"), any(), eq("location"), eq(view));
        assertThat(audience.getValue().test(SseHub.Audience.OWNER)).isTrue();
        assertThat(audience.getValue().test(SseHub.Audience.PUBLIC)).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void statusReachesEveryStreamButPublicStreamsOnlySeeTheArea() {
        TrackingStatusMessage status = new TrackingStatusMessage("TRK-1", "out_for_delivery", AT,
                new TrackingTimelineItemDto("out_for_delivery", "Out for delivery", "On the way", AT,
                        "No 18, Temple Road, Colombo 03"));
        TrackingStatusMessage publicStatus = new TrackingStatusMessage("TRK-1", "out_for_delivery", AT,
                new TrackingTimelineItemDto("out_for_delivery", "Out for delivery", "On the way", AT, "Colombo 03"));

        listener.onStatus((TrackingStatusMessage) roundTrip(status));

        ArgumentCaptor<Predicate<SseHub.Audience>> ownerAudience = ArgumentCaptor.forClass(Predicate.class);
        ArgumentCaptor<Predicate<SseHub.Audience>> publicAudience = ArgumentCaptor.forClass(Predicate.class);
        verify(hub).publish(eq("TRK-1"), ownerAudience.capture(), eq("status"), eq(status));
        verify(hub).publish(eq("TRK-1"), publicAudience.capture(), eq("status"), eq(publicStatus));
        assertThat(ownerAudience.getValue().test(SseHub.Audience.OWNER)).isTrue();
        assertThat(ownerAudience.getValue().test(SseHub.Audience.PUBLIC)).isFalse();
        assertThat(publicAudience.getValue().test(SseHub.Audience.PUBLIC)).isTrue();
        assertThat(publicAudience.getValue().test(SseHub.Audience.OWNER)).isFalse();
    }

    private Object roundTrip(Object payload) {
        Message message = sender.toMessage(payload, new MessageProperties());
        return receiver.fromMessage(message);
    }
}
