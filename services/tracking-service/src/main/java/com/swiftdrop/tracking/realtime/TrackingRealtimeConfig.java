package com.swiftdrop.tracking.realtime;

import java.util.Map;

import org.springframework.amqp.core.AnonymousQueue;
import org.springframework.amqp.core.Base64UrlNamingStrategy;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Fan-out topology for live tracking: one exclusive auto-delete queue per instance, so whichever
 * instance holds a viewer's stream receives the update. Messages expire after 10s: a late position
 * or status is worth less than none, and the next snapshot corrects any gap.
 */
@Configuration
public class TrackingRealtimeConfig {

    public static final String REALTIME_EXCHANGE = "swiftdrop.realtime";
    public static final String LOCATION_ROUTING_KEY = "tracking.location";
    public static final String STATUS_ROUTING_KEY = "tracking.status";
    public static final String LISTENER_CONTAINER_FACTORY = "realtimeListenerContainerFactory";
    static final int MESSAGE_TTL_MS = 10_000;

    @Bean
    public TopicExchange realtimeExchange() {
        return new TopicExchange(REALTIME_EXCHANGE, true, false);
    }

    @Bean
    public AnonymousQueue trackingRealtimeQueue() {
        return new AnonymousQueue(new Base64UrlNamingStrategy("tracking.realtime."),
                Map.of("x-message-ttl", MESSAGE_TTL_MS));
    }

    @Bean
    public Binding trackingRealtimeBinding(AnonymousQueue trackingRealtimeQueue, TopicExchange realtimeExchange) {
        return BindingBuilder.bind(trackingRealtimeQueue).to(realtimeExchange).with("tracking.*");
    }

    @Bean(LISTENER_CONTAINER_FACTORY)
    public SimpleRabbitListenerContainerFactory realtimeListenerContainerFactory(
            ConnectionFactory connectionFactory,
            @Value("${spring.rabbitmq.listener.simple.auto-startup:true}") boolean autoStartup) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setMessageConverter(new Jackson2JsonMessageConverter(TrackingRealtimeConfig.class.getPackageName()));
        // Live updates are disposable: never requeue or retry a message that cannot be delivered.
        factory.setDefaultRequeueRejected(false);
        factory.setAutoStartup(autoStartup);
        return factory;
    }
}
