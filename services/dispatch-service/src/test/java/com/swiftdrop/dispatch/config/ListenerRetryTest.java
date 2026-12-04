package com.swiftdrop.dispatch.config;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.support.ListenerExecutionFailedException;
import org.springframework.aop.framework.ProxyFactory;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ListenerRetryTest {

    interface Listener {
        void onMessage(Object channel, Message message);
    }

    private final Message message = new Message("{}".getBytes(), new MessageProperties());

    @Test
    void transientFailureIsRetriedAndThenSucceeds() {
        AtomicInteger calls = new AtomicInteger();
        Listener listener = proxy((channel, msg) -> {
            if (calls.incrementAndGet() < 2) {
                throw new IllegalStateException("database blip");
            }
        });

        listener.onMessage(null, message);

        assertThat(calls).hasValue(2);
    }

    /** The container sees the AmqpRejectAndDontRequeueException cause and dead-letters the message. */
    @Test
    void persistentFailureIsDeadLetteredAfterThreeAttempts() {
        AtomicInteger calls = new AtomicInteger();
        Listener listener = proxy((channel, msg) -> {
            calls.incrementAndGet();
            throw new IllegalStateException("still down");
        });

        assertThatThrownBy(() -> listener.onMessage(null, message))
                .isInstanceOf(ListenerExecutionFailedException.class)
                .hasCauseInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThat(calls).hasValue(ListenerRetry.MAX_ATTEMPTS);
    }

    @Test
    void deliberateRejectionIsNotRetried() {
        AtomicInteger calls = new AtomicInteger();
        Listener listener = proxy((channel, msg) -> {
            calls.incrementAndGet();
            throw new AmqpRejectAndDontRequeueException("malformed");
        });

        assertThatThrownBy(() -> listener.onMessage(null, message))
                .hasCauseInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThat(calls).hasValue(1);
    }

    private static Listener proxy(Listener target) {
        ProxyFactory factory = new ProxyFactory(target);
        factory.addInterface(Listener.class);
        factory.addAdvice(ListenerRetry.interceptor());
        return (Listener) factory.getProxy();
    }
}
