package com.swiftdrop.parcel.otp;

import com.swiftdrop.parcel.entity.Parcel;
import com.swiftdrop.parcel.entity.ParcelAssignment;
import com.swiftdrop.parcel.exception.ParcelStatusConflictException;
import com.swiftdrop.parcel.repository.ParcelAssignmentRepository;
import com.swiftdrop.parcel.repository.ParcelDeliveryOtpChallengeRepository;
import com.swiftdrop.parcel.repository.ParcelRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** D11: the delivery OTP is emailed to the parcel's recipient (or booking customer) and only that code verifies. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:parcel-otp-email-test;DB_CLOSE_DELAY=-1")
@Import(OtpEmailDeliveryTest.Config.class)
class OtpEmailDeliveryTest {
    private static final Instant NOW = Instant.parse("2026-12-05T06:30:00Z");

    @Autowired private OtpChallengeService challengeService;
    @Autowired private CapturingSender sender;
    @Autowired private OtpChallengeTransactionTest.MutableClock clock;
    @Autowired private ParcelRepository parcelRepository;
    @Autowired private ParcelAssignmentRepository assignmentRepository;
    @Autowired private ParcelDeliveryOtpChallengeRepository challengeRepository;

    @BeforeEach
    @AfterEach
    void clean() {
        challengeRepository.deleteAll();
        assignmentRepository.deleteAll();
        parcelRepository.deleteAll();
        sender.sent.clear();
        clock.setInstant(NOW);
    }

    @Test
    void codeGoesToTheRecipientEmailWhenTheBookingGaveOne() {
        assigned("prc_mail_1", "Nimal@Example.test", "customer@example.test");
        OtpChallengeReceipt receipt = challengeService.issue("prc_mail_1", "cou_001");
        assertEquals(1, sender.sent.size());
        Sent sent = sender.sent.get(0);
        assertEquals("Nimal@Example.test", sent.to());
        assertEquals("SWF-TEST-prc_mail_1", sent.trackingNumber());
        assertEquals("N***@Example.test", receipt.destinationMasked());
        assertTrue(sent.code().matches("\\d{6}"), "six-digit code");
    }

    @Test
    void codeFallsBackToTheBookingCustomerEmail() {
        assigned("prc_mail_2", null, "customer@example.test");
        challengeService.issue("prc_mail_2", "cou_001");
        assertEquals("customer@example.test", sender.sent.get(0).to());
    }

    @Test
    void noEmailAnywhereIsAConflictAndStoresNoChallenge() {
        assigned("prc_mail_3", null, null);
        assertThrows(ParcelStatusConflictException.class, () -> challengeService.issue("prc_mail_3", "cou_001"));
        assertEquals(0, sender.sent.size());
        assertEquals(0, challengeRepository.count());
    }

    @Test
    void theEmailedCodeVerifiesAndAWrongCodeDoesNot() {
        assigned("prc_mail_4", "r@example.test", null);
        OtpChallengeReceipt receipt = challengeService.issue("prc_mail_4", "cou_001");
        String code = sender.sent.get(0).code();
        String wrong = code.equals("000000") ? "111111" : "000000";

        assertEquals(OtpVerificationOutcome.INVALID,
                challengeService.verify("prc_mail_4", receipt.challengeId(), "cou_001", wrong.toCharArray()).outcome());
        assertEquals(OtpVerificationOutcome.VERIFIED,
                challengeService.verify("prc_mail_4", receipt.challengeId(), "cou_001", code.toCharArray()).outcome());
    }

    @Test
    void fiveWrongCodesExhaustTheChallengeAndTheRealCodeNoLongerWorks() {
        assigned("prc_mail_5", "r@example.test", null);
        OtpChallengeReceipt receipt = challengeService.issue("prc_mail_5", "cou_001");
        String code = sender.sent.get(0).code();
        String wrong = code.equals("999999") ? "888888" : "999999";
        OtpVerificationOutcome last = null;
        for (int attempt = 1; attempt <= 5; attempt++) {
            last = challengeService.verify("prc_mail_5", receipt.challengeId(), "cou_001", wrong.toCharArray()).outcome();
        }
        assertEquals(OtpVerificationOutcome.EXHAUSTED, last);
        assertNotEquals(OtpVerificationOutcome.VERIFIED,
                challengeService.verify("prc_mail_5", receipt.challengeId(), "cou_001", code.toCharArray()).outcome());
    }

    @Test
    void anExpiredCodeIsRefusedEvenWhenCorrect() {
        assigned("prc_mail_6", "r@example.test", null);
        OtpChallengeReceipt receipt = challengeService.issue("prc_mail_6", "cou_001");
        String code = sender.sent.get(0).code();
        clock.setInstant(receipt.expiresAt());
        assertEquals(OtpVerificationOutcome.EXPIRED,
                challengeService.verify("prc_mail_6", receipt.challengeId(), "cou_001", code.toCharArray()).outcome());
    }

    @Test
    void aFailedSendLeavesNoUsableChallenge() {
        assigned("prc_mail_7", "r@example.test", null);
        sender.failNext = true;
        assertThrows(OtpDeliveryUnavailableException.class, () -> challengeService.issue("prc_mail_7", "cou_001"));
        assertTrue(challengeRepository.findAll().stream().noneMatch(c -> c.isUsable()));
    }

    private void assigned(String parcelId, String recipientEmail, String senderEmail) {
        Parcel parcel = new Parcel(parcelId, "cou_001", "SWF-TEST-" + parcelId,
                "out_for_delivery", null, "Recipient", "+94770000000", "Test address");
        parcel.setRecipientEmail(recipientEmail);
        parcel.setSenderEmail(senderEmail);
        parcelRepository.saveAndFlush(parcel);
        assignmentRepository.saveAndFlush(new ParcelAssignment(parcelId, "cou_001", NOW, null, "Test assignment"));
    }

    record Sent(String to, String trackingNumber, String code) { }

    static class CapturingSender implements OtpSender {
        final List<Sent> sent = new ArrayList<>();
        volatile boolean failNext;

        @Override
        public void sendOtp(OtpDeliveryCommand command) {
            if (failNext) {
                failNext = false;
                throw new IllegalStateException("smtp down");
            }
            sent.add(new Sent(command.destinationEmail(), command.trackingNumber(), new String(command.otpCode())));
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        OtpChallengeTransactionTest.MutableClock otpEmailTestClock() {
            return new OtpChallengeTransactionTest.MutableClock(NOW);
        }

        @Bean
        CapturingSender capturingOtpSender() {
            return new CapturingSender();
        }
    }
}
