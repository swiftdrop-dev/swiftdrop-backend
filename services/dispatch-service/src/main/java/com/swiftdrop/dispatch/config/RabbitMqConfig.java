package com.swiftdrop.dispatch.config;

import java.util.ArrayList;
import java.util.List;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@ConditionalOnClass(RabbitTemplate.class)
public class RabbitMqConfig {

    public static final String EXCHANGE_NAME = "swiftdrop.exchange";
    public static final String PARCEL_CREATED_QUEUE = "dispatch.parcel-created.queue";
    public static final String ROUTING_KEY_PARCEL_CREATED = "parcel.created";

    public static final String DLX_NAME = "swiftdrop.dlx";
    public static final String PARCEL_CREATED_DLQ = "dispatch.parcel-created.dlq";
    public static final String PARCEL_CREATED_DLQ_ROUTING_KEY = "dispatch.parcel-created.dlq";

    @Bean
    public TopicExchange swiftDropExchange() {
        return new TopicExchange(EXCHANGE_NAME, true, false);
    }

    @Bean
    public DirectExchange deadLetterExchange() {
        return new DirectExchange(DLX_NAME, true, false);
    }

    @Bean
    public Queue parcelCreatedQueue() {
        return QueueBuilder.durable(PARCEL_CREATED_QUEUE)
                .withArgument("x-dead-letter-exchange", DLX_NAME)
                .withArgument("x-dead-letter-routing-key", PARCEL_CREATED_DLQ_ROUTING_KEY)
                .build();
    }

    @Bean
    public Queue parcelCreatedDlq() {
        return QueueBuilder.durable(PARCEL_CREATED_DLQ).build();
    }

    @Bean
    public Binding parcelCreatedBinding(Queue parcelCreatedQueue, TopicExchange swiftDropExchange) {
        return BindingBuilder.bind(parcelCreatedQueue)
                .to(swiftDropExchange)
                .with(ROUTING_KEY_PARCEL_CREATED);
    }

    @Bean
    public Binding parcelCreatedDlqBinding(Queue parcelCreatedDlq, DirectExchange deadLetterExchange) {
        return BindingBuilder.bind(parcelCreatedDlq)
                .to(deadLetterExchange)
                .with(PARCEL_CREATED_DLQ_ROUTING_KEY);
    }

    /** Parcel lifecycle events that move a dispatch job to IN_PROGRESS, COMPLETED or CANCELLED. */
    public static final String PARCEL_STATUS_QUEUE = "dispatch.parcel-status.queue";
    public static final String PARCEL_STATUS_DLQ = "dispatch.parcel-status.dlq";
    static final List<String> PARCEL_STATUS_ROUTING_KEYS = List.of(
            "parcel.picked_up",
            "parcel.in_transit",
            "parcel.out_for_delivery",
            "parcel.delivery_failed",
            "parcel.delivered",
            "parcel.cancelled",
            "parcel.returned");

    @Bean
    public Queue parcelStatusQueue() {
        return QueueBuilder.durable(PARCEL_STATUS_QUEUE)
                .withArgument("x-dead-letter-exchange", DLX_NAME)
                .withArgument("x-dead-letter-routing-key", PARCEL_STATUS_DLQ)
                .build();
    }

    @Bean
    public Queue parcelStatusDlq() {
        return QueueBuilder.durable(PARCEL_STATUS_DLQ).build();
    }

    @Bean
    public Declarables parcelStatusBindings(TopicExchange swiftDropExchange, DirectExchange deadLetterExchange) {
        List<Declarable> bindings = new ArrayList<>();
        for (String routingKey : PARCEL_STATUS_ROUTING_KEYS) {
            bindings.add(BindingBuilder.bind(parcelStatusQueue()).to(swiftDropExchange).with(routingKey));
        }
        bindings.add(BindingBuilder.bind(parcelStatusDlq()).to(deadLetterExchange).with(PARCEL_STATUS_DLQ));
        return new Declarables(bindings);
    }

 
    public static final String COURIER_LOCATION_QUEUE = "dispatch.courier-location.queue";
    public static final String ROUTING_KEY_COURIER_LOCATION = "tracking.courier.location";

    @Bean
    public Queue courierLocationQueue() {
        return QueueBuilder.durable(COURIER_LOCATION_QUEUE)
                .withArgument("x-message-ttl", 60_000)
                .build();
    }

    @Bean
    public Binding courierLocationBinding(Queue courierLocationQueue, TopicExchange swiftDropExchange) {
        return BindingBuilder.bind(courierLocationQueue).to(swiftDropExchange).with(ROUTING_KEY_COURIER_LOCATION);
    }

    @Bean
    public MessageConverter jsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory, MessageConverter jsonMessageConverter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(jsonMessageConverter);
        return template;
    }

    @Bean
    public SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
            ConnectionFactory connectionFactory,
            MessageConverter jsonMessageConverter,
            @Value("${spring.rabbitmq.listener.simple.auto-startup:true}") boolean autoStartup) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setMessageConverter(jsonMessageConverter);
        factory.setAutoStartup(autoStartup);
        factory.setDefaultRequeueRejected(false); // Dead-letter routing on fatal/rejected failures
        factory.setAdviceChain(ListenerRetry.interceptor());
        return factory;
    }
}
