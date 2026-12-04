package com.swiftdrop.gateway.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void clientDisconnectIsHandledByTheDedicatedHandlerNotTheCatchAll() {
        ExceptionHandlerMethodResolver resolver = new ExceptionHandlerMethodResolver(GlobalExceptionHandler.class);
        Method method = resolver.resolveMethod(new AsyncRequestNotUsableException("client gone"));
        assertThat(method).isNotNull();
        assertThat(method.getName()).isEqualTo("handleClientDisconnected");
        // void: nothing is written to a response that may already be text/event-stream
        assertThat(method.getReturnType()).isEqualTo(void.class);
        assertThat(method.getAnnotation(ExceptionHandler.class)).isNotNull();
    }

    @Test
    void clientDisconnectHandlerDoesNotThrow() {
        assertThatCode(() -> handler.handleClientDisconnected(new AsyncRequestNotUsableException("client gone")))
                .doesNotThrowAnyException();
    }

    @Test
    void unexpectedErrorsStillReturnAGeneric500() {
        var response = handler.handleGeneralException(new IllegalStateException("internal detail"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getMessage()).isEqualTo("An unexpected error occurred");
    }
}
