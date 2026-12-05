package com.swiftdrop.parcel.otp;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;
import software.amazon.awssdk.services.sesv2.model.SendEmailResponse;
import software.amazon.awssdk.services.sesv2.model.SesV2Exception;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** D11: the SMTP (Mailpit) and SES senders address the destination and carry the code only in the body. */
class OtpSendersTest {
    private static final Instant NOW = Instant.parse("2026-12-05T06:30:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static OtpDeliveryCommand command() {
        return new OtpDeliveryCommand(UUID.randomUUID(), "prc_001", "+94770000000", "SWF-2026-0000ABCD",
                "nimal@example.test", "482913".toCharArray(), NOW.plusSeconds(300));
    }

    @Test
    void smtpSenderEmailsTheCodeToTheDestination() throws Exception {
        JavaMailSender mail = mock(JavaMailSender.class);
        when(mail.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        new SmtpOtpSender(mail, "SwiftDrop <no-reply@swiftdrop.test>", CLOCK).sendOtp(command());

        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(sent.capture());
        MimeMessage message = sent.getValue();
        assertEquals("nimal@example.test", message.getAllRecipients()[0].toString());
        assertTrue(message.getFrom()[0].toString().contains("no-reply@swiftdrop.test"));
        assertTrue(message.getSubject().contains("SWF-2026-0000ABCD"));
        assertTrue(!message.getSubject().contains("482913"), "code is not in the subject");
        String body = message.getContent().toString();
        assertTrue(body.contains("Delivery code: 482913"));
        assertTrue(body.contains("expires in 5 minutes"));
    }

    @Test
    void smtpFailureIsReportedSoTheChallengeIsInvalidated() {
        JavaMailSender mail = mock(JavaMailSender.class);
        when(mail.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        org.mockito.Mockito.doThrow(new MailSendException("connection refused")).when(mail).send(any(MimeMessage.class));
        assertThrows(IllegalStateException.class,
                () -> new SmtpOtpSender(mail, "no-reply@swiftdrop.test", CLOCK).sendOtp(command()));
    }

    @Test
    void sesSenderEmailsTheCodeToTheDestination() {
        SesV2Client ses = mock(SesV2Client.class);
        when(ses.sendEmail(any(SendEmailRequest.class))).thenReturn(SendEmailResponse.builder().messageId("m-1").build());
        new SesOtpSender(ses, "no-reply@swiftdrop.example", CLOCK).sendOtp(command());

        ArgumentCaptor<SendEmailRequest> sent = ArgumentCaptor.forClass(SendEmailRequest.class);
        verify(ses).sendEmail(sent.capture());
        SendEmailRequest request = sent.getValue();
        assertEquals("no-reply@swiftdrop.example", request.fromEmailAddress());
        assertEquals("nimal@example.test", request.destination().toAddresses().get(0));
        assertTrue(request.content().simple().body().text().data().contains("Delivery code: 482913"));
        assertTrue(!request.content().simple().subject().data().contains("482913"));
    }

    @Test
    void sesFailureIsReported() {
        SesV2Client ses = mock(SesV2Client.class);
        when(ses.sendEmail(any(SendEmailRequest.class))).thenThrow(SesV2Exception.builder().message("throttled").build());
        assertThrows(IllegalStateException.class,
                () -> new SesOtpSender(ses, "no-reply@swiftdrop.example", CLOCK).sendOtp(command()));
    }
}
