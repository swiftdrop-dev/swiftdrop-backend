package com.swiftdrop.gateway.config;

import java.time.Duration;
import java.util.concurrent.Executors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class StreamingAsyncConfig implements WebMvcConfigurer {

    private final Duration maxStreamDuration;

    public StreamingAsyncConfig(@Value("${gateway.sse.max-stream-duration:35m}") Duration maxStreamDuration) {
        this.maxStreamDuration = maxStreamDuration;
    }

    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        configurer.setTaskExecutor(new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor()));
        configurer.setDefaultTimeout(maxStreamDuration.toMillis());
    }
}
