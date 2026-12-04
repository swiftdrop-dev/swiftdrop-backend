package com.swiftdrop.notification.exception;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;

class GlobalExceptionHandlerDisconnectTest {

    @Test
    void streamClientDisconnectIsHandledQuietlyNotAsAnUnhandledError() {
        Method method = new ExceptionHandlerMethodResolver(GlobalExceptionHandler.class)
                .resolveMethod(new AsyncRequestNotUsableException("Servlet container error notification for disconnected client"));
        assertThat(method).isNotNull();
        assertThat(method.getName()).isEqualTo("handleClientDisconnected");
        assertThat(method.getReturnType()).isEqualTo(void.class);
    }
}
