package com.swiftdrop.parcel.otp;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Clock;

/** Emails the delivery OTP over SMTP (spring.mail.*). Local and E2E stacks point it at Mailpit. */
@Component
@ConditionalOnProperty(name = "parcel.otp.sender", havingValue = "smtp")
public class SmtpOtpSender implements OtpSender {
    private static final Logger log = LoggerFactory.getLogger(SmtpOtpSender.class);

    private final JavaMailSender mailSender;
    private final String from;
    private final Clock clock;

    public SmtpOtpSender(JavaMailSender mailSender,
                         @Value("${parcel.otp.mail.from}") String from,
                         Clock clock) {
        this.mailSender = mailSender;
        this.from = from;
        this.clock = clock;
    }

    @Override
    public void sendOtp(OtpDeliveryCommand command) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(from);
            helper.setTo(command.destinationEmail());
            helper.setSubject(OtpEmail.subject(command));
            helper.setText(OtpEmail.body(command, clock.instant()), false);
            mailSender.send(message);
            log.info("Sent delivery OTP email for parcel {}, challenge {}", command.parcelId(), command.challengeId());
        } catch (MessagingException | MailException failure) {
            log.warn("Delivery OTP email failed for parcel {}, challenge {}: {}",
                    command.parcelId(), command.challengeId(), failure.getClass().getSimpleName());
            throw new IllegalStateException("OTP email could not be sent", failure);
        }
    }
}
