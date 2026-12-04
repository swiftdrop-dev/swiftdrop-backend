package com.swiftdrop.notification.config;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.retry.RejectAndDontRequeueRecoverer;
import org.springframework.amqp.support.converter.MessageConversionException;
import org.springframework.retry.backoff.ExponentialBackOffPolicy;
import org.springframework.retry.interceptor.RetryOperationsInterceptor;
import org.springframework.retry.policy.SimpleRetryPolicy;

import java.util.Map;

/**
 * Retries a failed listener call in place (3 attempts, 1s/2s backoff) so a transient database or
 * network error does not dead-letter the message. Messages the listener rejects on purpose, and
 * messages that cannot be converted, go to the dead-letter queue at once. After the last attempt
 * the message is rejected without requeue, which routes it to the queue's DLQ.
 *
 * <p>The custom listener container factory replaces Spring Boot's, so the
 * spring.rabbitmq.listener.simple.retry.* properties do not apply; this advice does the same job.
 */
final class ListenerRetry {

    static final int MAX_ATTEMPTS = 3;

    private ListenerRetry() {
    }

    static RetryOperationsInterceptor interceptor() {
        SimpleRetryPolicy policy = new SimpleRetryPolicy(MAX_ATTEMPTS, Map.of(
                AmqpRejectAndDontRequeueException.class, false,
                MessageConversionException.class, false), true, true);
        ExponentialBackOffPolicy backOff = new ExponentialBackOffPolicy();
        backOff.setInitialInterval(1000);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(5000);
        return RetryInterceptorBuilder.stateless()
                .retryPolicy(policy)
                .backOffPolicy(backOff)
                .recoverer(new RejectAndDontRequeueRecoverer())
                .build();
    }
}
