package com.swiftdrop.merchant.service.webhook;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

/**
 * Reads at most {@code maxBytes} of a response body, for at most {@code timeout}. A merchant's server decides what it
 * answers, so an endless or very slow body must not exhaust memory or hold up the other deliveries.
 */
final class LimitedBodySubscriber implements HttpResponse.BodySubscriber<String> {

    private final int maxBytes;
    private final ByteArrayOutputStream received = new ByteArrayOutputStream();
    private final CompletableFuture<String> body = new CompletableFuture<>();

    LimitedBodySubscriber(int maxBytes, Duration timeout) {
        this.maxBytes = maxBytes;
        body.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public CompletionStage<String> getBody() {
        return body;
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
        // However the body ends (read, cut off or timed out), stop receiving.
        body.whenComplete((text, error) -> subscription.cancel());
        subscription.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(List<ByteBuffer> buffers) {
        for (ByteBuffer buffer : buffers) {
            byte[] chunk = new byte[Math.min(buffer.remaining(), maxBytes - received.size())];
            buffer.get(chunk);
            received.writeBytes(chunk);
        }
        if (received.size() >= maxBytes) {
            finish();
        }
    }

    @Override
    public void onError(Throwable error) {
        body.completeExceptionally(error);
    }

    @Override
    public void onComplete() {
        finish();
    }

    private void finish() {
        body.complete(received.toString(StandardCharsets.UTF_8));
    }
}
