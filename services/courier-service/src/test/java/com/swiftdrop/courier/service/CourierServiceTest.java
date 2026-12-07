package com.swiftdrop.courier.service;

import com.swiftdrop.courier.dto.response.CourierResponse;
import com.swiftdrop.courier.entity.Courier;
import com.swiftdrop.courier.exception.CourierNotFoundException;
import com.swiftdrop.courier.repository.CourierRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CourierServiceTest {
    @Mock
    private CourierRepository courierRepository;

    @InjectMocks
    private CourierService courierService;

    @Test
    void returnsCourierDetailsWhenFound() {
        Courier courier = new Courier("cou_001", "Nimal Senanayake", "nimal@example.com",
                "076-9876543", "motorcycle", "ABC-1234", new BigDecimal("4.80"), true, 3, 120);
        when(courierRepository.findById("cou_001")).thenReturn(Optional.of(courier));

        CourierResponse response = courierService.getCourierById("cou_001");

        assertEquals("cou_001", response.id());
        assertEquals("Nimal Senanayake", response.name());
        assertEquals(true, response.available());
        assertEquals(120, response.totalDeliveries());
        verify(courierRepository).findById("cou_001");
    }

    @Test
    void resolvesACourierByAuthUserIdAndExposesTheUserIdAndPhone() {
        Courier courier = new Courier("cou_001", "Nimal Senanayake", "nimal@example.com",
                "076-9876543", "MOTORCYCLE", "ABC-1234", new BigDecimal("4.80"), true, 3, 120);
        courier.setUserId("42c7e74e-3bf3-45fb-8423-6818000b32bf");
        when(courierRepository.findById("42c7e74e-3bf3-45fb-8423-6818000b32bf")).thenReturn(Optional.empty());
        when(courierRepository.findByUserId("42c7e74e-3bf3-45fb-8423-6818000b32bf")).thenReturn(Optional.of(courier));

        CourierResponse response = courierService.getCourierById("42c7e74e-3bf3-45fb-8423-6818000b32bf");

        assertEquals("cou_001", response.id());
        assertEquals("42c7e74e-3bf3-45fb-8423-6818000b32bf", response.userId());
        assertEquals("076-9876543", response.phone());
    }

    @Test
    void directoryListCarriesNoPhoneNumbers_D42() {
        Courier courier = new Courier("cou_001", "Nimal Senanayake", "nimal@example.com",
                "076-9876543", "MOTORCYCLE", "ABC-1234", new BigDecimal("4.80"), true, 3, 120);
        courier.setUserId("42c7e74e-3bf3-45fb-8423-6818000b32bf");
        when(courierRepository.findAll()).thenReturn(java.util.List.of(courier));

        var list = courierService.getAllCouriers();

        assertEquals(1, list.size());
        assertEquals("cou_001", list.get(0).id());
        assertEquals("42c7e74e-3bf3-45fb-8423-6818000b32bf", list.get(0).userId());
        org.junit.jupiter.api.Assertions.assertNull(list.get(0).phone());
    }

    @Test
    void throwsNotFoundWhenCourierDoesNotExist() {
        when(courierRepository.findById("missing")).thenReturn(Optional.empty());
        when(courierRepository.findByUserId("missing")).thenReturn(Optional.empty());

        CourierNotFoundException exception = assertThrows(CourierNotFoundException.class,
                () -> courierService.getCourierById("missing"));

        assertEquals("Courier not found: missing", exception.getMessage());
    }

    @Test
    void convertsStoredNumericRatingToTheApiNumberWithoutChangingScale() {
        Courier courier = new Courier("cou_002", "Test Courier", "test@example.com",
                "0700000000", "motorcycle", "ABC-0002", new BigDecimal("4.67"), true, 1, 10);
        when(courierRepository.findById("cou_002")).thenReturn(Optional.of(courier));

        CourierResponse response = courierService.getCourierById("cou_002");

        assertEquals(new BigDecimal("4.67").doubleValue(), response.rating());
        assertEquals(0, courier.getRating().compareTo(new BigDecimal("4.67")));
    }

    @Test
    void keepsANullRatingNullOnTheApi() {
        Courier courier = new Courier("cou_003", "Unrated", null, null, null, null, null, false, 0, 0);
        when(courierRepository.findById("cou_003")).thenReturn(Optional.of(courier));

        assertNull(courierService.getCourierById("cou_003").rating());
    }

    @org.junit.jupiter.api.Test
    void firstVisitProvisionsAnOfflineDirectoryEntryForTheCourier() {
        String userId = "42c7e74e-3bf3-45fb-8423-6818000b32bf";
        String id = CourierService.directoryIdFor(userId);
        Courier created = new Courier(id, "new.rider", "new.rider@example.com", null, null, null,
                new BigDecimal("5.00"), false, 0, 0);
        org.springframework.test.util.ReflectionTestUtils.setField(created, "userId", userId);
        org.mockito.Mockito.when(courierRepository.findByUserId(userId)).thenReturn(java.util.Optional.empty());
        org.mockito.Mockito.when(courierRepository.findById(id)).thenReturn(java.util.Optional.of(created));

        var response = courierService.getOrProvisionCourier(userId, "new.rider@example.com");

        org.mockito.Mockito.verify(courierRepository).insertIfAbsent(id, userId, "new.rider", "new.rider@example.com");
        org.assertj.core.api.Assertions.assertThat(response.userId()).isEqualTo(userId);
        org.assertj.core.api.Assertions.assertThat(response.available()).isFalse();
        org.assertj.core.api.Assertions.assertThat(id).startsWith("cou_").hasSize(20)
                .isEqualTo(CourierService.directoryIdFor(userId));
    }

    @org.junit.jupiter.api.Test
    void existingCourierIsReturnedWithoutInserting() {
        String userId = "42c7e74e-3bf3-45fb-8423-6818000b32bf";
        Courier existing = new Courier("cou_001", "Nimal", "nimal@example.com", null, "MOTORCYCLE", null,
                new BigDecimal("4.80"), true, 0, 0);
        org.springframework.test.util.ReflectionTestUtils.setField(existing, "userId", userId);
        org.mockito.Mockito.when(courierRepository.findByUserId(userId)).thenReturn(java.util.Optional.of(existing));

        org.assertj.core.api.Assertions.assertThat(courierService.getOrProvisionCourier(userId, "x@example.com").id())
                .isEqualTo("cou_001");
        org.mockito.Mockito.verify(courierRepository, org.mockito.Mockito.never())
                .insertIfAbsent(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }
}
