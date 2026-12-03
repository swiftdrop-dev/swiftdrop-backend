package com.swiftdrop.notification.realtime;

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

import java.util.Map;

/**
 * Fan-out topology for live notifications: one exclusive auto-delete queue per instance, so the
 * instance holding a user's stream always receives the update. Messages expire after 10s.
 */
@Configuration
public class NotificationRealtimeConfig {

    public static final String REALTIME_EXCHANGE = "swiftdrop.realtime";
    public static final String NOTIFICATION_CREATED_ROUTING_KEY = "notification.created";
    public static final String LISTENER_CONTAINER_FACTORY = "realtimeListenerContainerFactory";
    static final int MESSAGE_TTL_MS = 10_000;

    @Bean
    public TopicExchange realtimeExchange() {
        return new TopicExchange(REALTIME_EXCHANGE, true, false);
    }

    @Bean
    public AnonymousQueue notificationRealtimeQueue() {
        return new AnonymousQueue(new Base64UrlNamingStrategy("notification.realtime."),
                Map.of("x-message-ttl", MESSAGE_TTL_MS));
    }

    @Bean
    public Binding notificationRealtimeBinding(AnonymousQueue notificationRealtimeQueue, TopicExchange realtimeExchange) {
        return BindingBuilder.bind(notificationRealtimeQueue).to(realtimeExchange).with("notification.*");
    }

    @Bean(LISTENER_CONTAINER_FACTORY)
    public SimpleRabbitListenerContainerFactory realtimeListenerContainerFactory(
            ConnectionFactory connectionFactory,
            @Value("${spring.rabbitmq.listener.simple.auto-startup:true}") boolean autoStartup) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setMessageConverter(new Jackson2JsonMessageConverter(NotificationRealtimeConfig.class.getPackageName()));
        factory.setDefaultRequeueRejected(false);
        factory.setAutoStartup(autoStartup);
        return factory;
    }
}
