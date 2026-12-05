package com.swiftdrop.parcel.otp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.Body;
import software.amazon.awssdk.services.sesv2.model.Content;
import software.amazon.awssdk.services.sesv2.model.Destination;
import software.amazon.awssdk.services.sesv2.model.EmailContent;
import software.amazon.awssdk.services.sesv2.model.Message;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;

import java.time.Clock;

/**
 * Emails the delivery OTP through Amazon SES (API v2). Credentials and region come from the environment
 * (EKS Pod Identity), as for the S3 photo store; the sending identity is the domain Terraform verifies.
 */
@Component
@ConditionalOnProperty(name = "parcel.otp.sender", havingValue = "ses")
public class SesOtpSender implements OtpSender {
    private static final Logger log = LoggerFactory.getLogger(SesOtpSender.class);

    private final SesV2Client ses;
    private final String from;
    private final Clock clock;

    public SesOtpSender(SesV2Client ses, @Value("${parcel.otp.mail.from}") String from, Clock clock) {
        this.ses = ses;
        this.from = from;
        this.clock = clock;
    }

    @Override
    public void sendOtp(OtpDeliveryCommand command) {
        SendEmailRequest request = SendEmailRequest.builder()
                .fromEmailAddress(from)
                .destination(Destination.builder().toAddresses(command.destinationEmail()).build())
                .content(EmailContent.builder().simple(Message.builder()
                        .subject(text(OtpEmail.subject(command)))
                        .body(Body.builder().text(text(OtpEmail.body(command, clock.instant()))).build())
                        .build()).build())
                .build();
        try {
            String messageId = ses.sendEmail(request).messageId();
            log.info("Sent delivery OTP email for parcel {}, challenge {} (SES message {})",
                    command.parcelId(), command.challengeId(), messageId);
        } catch (SdkException failure) {
            log.warn("Delivery OTP email failed for parcel {}, challenge {}: {}",
                    command.parcelId(), command.challengeId(), failure.getClass().getSimpleName());
            throw new IllegalStateException("OTP email could not be sent", failure);
        }
    }

    private static Content text(String value) {
        return Content.builder().data(value).charset("UTF-8").build();
    }
}
