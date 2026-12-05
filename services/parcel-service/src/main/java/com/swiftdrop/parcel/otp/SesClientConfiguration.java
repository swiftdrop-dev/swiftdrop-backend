package com.swiftdrop.parcel.otp;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.sesv2.SesV2Client;

/** SES client for {@link SesOtpSender}; region and credentials from the environment. */
@Configuration
@ConditionalOnProperty(name = "parcel.otp.sender", havingValue = "ses")
class SesClientConfiguration {
    @Bean(destroyMethod = "close")
    SesV2Client sesV2Client() {
        return SesV2Client.create();
    }
}
