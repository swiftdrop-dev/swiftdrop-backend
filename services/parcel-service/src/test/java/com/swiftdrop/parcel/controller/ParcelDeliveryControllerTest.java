package com.swiftdrop.parcel.controller;

import com.swiftdrop.parcel.entity.Parcel;
import com.swiftdrop.parcel.entity.ParcelAssignment;
import com.swiftdrop.parcel.entity.ParcelStatusHistory;
import com.swiftdrop.parcel.exception.ParcelRestExceptionHandler;
import com.swiftdrop.parcel.otp.OtpChallengeReceipt;
import com.swiftdrop.parcel.otp.OtpChallengeService;
import com.swiftdrop.parcel.otp.OtpVerificationOutcome;
import com.swiftdrop.parcel.otp.OtpVerificationResult;
import com.swiftdrop.parcel.photo.DeliveryPhotoProofReceipt;
import com.swiftdrop.parcel.photo.DeliveryPhotoProofService;
import com.swiftdrop.parcel.repository.ParcelAssignmentRepository;
import com.swiftdrop.parcel.repository.ParcelRepository;
import com.swiftdrop.parcel.service.DeliveryCompletionResult;
import com.swiftdrop.parcel.service.DeliveryCompletionService;
import com.swiftdrop.parcel.service.ParcelStatusService;
import com.swiftdrop.parcel.security.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ParcelDeliveryController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(ParcelRestExceptionHandler.class)
class ParcelDeliveryControllerTest {

    private static final UUID COURIER_ID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final String COURIER = COURIER_ID.toString();

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void authenticateCourier() {
        UserPrincipal principal = new UserPrincipal(COURIER_ID, "courier@swiftdrop.test", "courier");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @MockBean
    private ParcelRepository parcelRepository;

    @MockBean
    private ParcelAssignmentRepository assignmentRepository;

    @MockBean
    private OtpChallengeService otpChallengeService;

    @MockBean
    private DeliveryPhotoProofService photoProofService;

    @MockBean
    private DeliveryCompletionService completionService;

    @MockBean
    private ParcelStatusService statusService;

    @MockBean
    private com.swiftdrop.parcel.repository.ParcelStatusHistoryRepository historyRepository;

    @Test
    void getsAssignedDeliveriesForCourier() throws Exception {
        ParcelAssignment assignment = new ParcelAssignment("prc_001", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb",
                Instant.parse("2026-11-22T08:00:00Z"), "dispatcher", "Auto");
        Parcel parcel = new Parcel("prc_001", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", "SWF-2026-00112233", "in_transit",
                "2026-11-22", "Nimal", "+94771112233", "123 Main St");

        when(assignmentRepository.findByCourierIdAndUnassignedAtIsNullOrderByAssignedAtDesc(eq("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(assignment)));
        when(parcelRepository.findByIdInAndCourierId(List.of("prc_001"), "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"))
                .thenReturn(List.of(parcel));

        mockMvc.perform(get("/api/v1/parcels/me/assigned-deliveries")
                        .header("X-User-Id", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].parcelId").value("prc_001"))
                .andExpect(jsonPath("$.content[0].trackingNumber").value("SWF-2026-00112233"))
                .andExpect(jsonPath("$.content[0].status").value("in_transit"))
                .andExpect(jsonPath("$.content[0].recipientName").value("Nimal"))
                .andExpect(jsonPath("$.content[0].deliveryAddress").value("123 Main St"));
    }

    @Test
    void requestsDeliveryOtpSuccessfully() throws Exception {
        UUID challengeId = UUID.randomUUID();
        when(otpChallengeService.issue("prc_001", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"))
                .thenReturn(new OtpChallengeReceipt(challengeId, Instant.parse("2026-11-22T10:05:00Z"),
                        Instant.parse("2026-11-22T10:01:00Z"), "+94******567"));

        mockMvc.perform(post("/api/v1/parcels/prc_001/delivery-otp")
                        .header("X-User-Id", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.challengeId").value(challengeId.toString()))
                .andExpect(jsonPath("$.destinationMasked").value("+94******567"));
    }

    @Test
    void verifiesDeliveryOtp() throws Exception {
        UUID challengeId = UUID.randomUUID();
        when(otpChallengeService.verify(eq("prc_001"), eq(challengeId), eq("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"), any(char[].class)))
                .thenReturn(new OtpVerificationResult(challengeId, OtpVerificationOutcome.VERIFIED,
                        Instant.parse("2026-11-22T10:02:00Z")));

        mockMvc.perform(post("/api/v1/parcels/prc_001/delivery-otp/verify")
                        .header("X-User-Id", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challengeId\":\"" + challengeId + "\",\"code\":\"123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.challengeId").value(challengeId.toString()))
                .andExpect(jsonPath("$.outcome").value("VERIFIED"))
                .andExpect(jsonPath("$.verifiedAt").exists());
    }

    @Test
    void uploadsDeliveryPhotoProof() throws Exception {
        UUID proofId = UUID.randomUUID();
        MockMultipartFile file = new MockMultipartFile(
                "photo", "photo.jpg", MediaType.IMAGE_JPEG_VALUE, "dummy-image-bytes".getBytes());

        when(photoProofService.upload(eq("prc_001"), eq(10L), eq("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"), eq("image/jpeg"), any(byte[].class)))
                .thenReturn(new DeliveryPhotoProofReceipt(proofId, "jpeg", 17L, Instant.parse("2026-11-22T10:03:00Z")));

        mockMvc.perform(multipart("/api/v1/parcels/prc_001/delivery-photo")
                        .file(file)
                        .param("assignmentId", "10")
                        .header("X-User-Id", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.proofId").value(proofId.toString()))
                .andExpect(jsonPath("$.format").value("jpeg"))
                .andExpect(jsonPath("$.byteSize").value(17));
    }

    @Test
    void completesDelivery() throws Exception {
        UUID challengeId = UUID.randomUUID();
        UUID photoProofId = UUID.randomUUID();

        when(completionService.complete("prc_001", challengeId, photoProofId, "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"))
                .thenReturn(new DeliveryCompletionResult("prc_001", "delivered",
                        Instant.parse("2026-11-22T10:04:00Z")));

        mockMvc.perform(post("/api/v1/parcels/prc_001/complete")
                        .header("X-User-Id", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challengeId\":\"" + challengeId + "\",\"photoProofId\":\"" + photoProofId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parcelId").value("prc_001"))
                .andExpect(jsonPath("$.status").value("delivered"))
                .andExpect(jsonPath("$.completedAt").exists());
    }

    @Test
    void updatesParcelStatus() throws Exception {
        when(statusService.updateStatus("prc_001", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", "in_transit", null))
                .thenReturn(new ParcelStatusHistory("prc_001", "picked_up", "in_transit",
                        Instant.parse("2026-11-22T09:00:00Z"), "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", null));

        mockMvc.perform(patch("/api/v1/parcels/prc_001/status")
                        .header("X-User-Id", "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"in_transit\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parcelId").value("prc_001"))
                .andExpect(jsonPath("$.previousStatus").value("picked_up"))
                .andExpect(jsonPath("$.status").value("in_transit"));
    }

    @Test
    void getDeliveryPhotoAllowsAssignedCourierAndRejectsUnauthorizedUser() throws Exception {
        UUID proofId = UUID.randomUUID();
        Parcel parcel = new Parcel("prc_001", COURIER, "SWF-2026-00112233", "delivered",
                "2026-11-22", "Nimal", "+94771112233", "123 Main St");
        parcel.setSenderId("cccccccc-cccc-cccc-cccc-cccccccccccc");
        byte[] imageBytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47};

        when(parcelRepository.findById("prc_001")).thenReturn(java.util.Optional.of(parcel));
        when(photoProofService.retrieve("prc_001", proofId))
                .thenReturn(new DeliveryPhotoProofService.RetrievedDeliveryPhoto(imageBytes, "image/png", "png"));

        mockMvc.perform(get("/api/v1/parcels/prc_001/delivery-photo/" + proofId))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().contentType("image/png"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(imageBytes));

        // Switch to an unrelated customer and confirm access is denied (404)
        UserPrincipal otherUser = new UserPrincipal(
                UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd"), "other@swiftdrop.test", "customer");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(otherUser, null, otherUser.getAuthorities()));

        mockMvc.perform(get("/api/v1/parcels/prc_001/delivery-photo/" + proofId))
                .andExpect(status().isNotFound());
    }
}
