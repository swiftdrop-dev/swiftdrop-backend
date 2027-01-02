package com.swiftdrop.parcel.dto;

import com.swiftdrop.parcel.dto.request.CreateParcelBookingRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** D13: map pins are optional, but a pin is a full pair inside Sri Lanka. */
class CreateParcelBookingRequestValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private static CreateParcelBookingRequest booking(String pLat, String pLng, String dLat, String dLng) {
        return new CreateParcelBookingRequest("Nimal", "0771234567", "12 Temple Rd, Kandy", "45 Galle Rd, Colombo 03", "Tea",
                BigDecimal.ONE, "STANDARD", false, "COD", null, null, null, "ZONE_WP_COLOMBO", "ZONE_CP_KANDY", "STANDARD",
                "nimal@example.test", dec(pLat), dec(pLng), dec(dLat), dec(dLng), null);
    }

    private static BigDecimal dec(String v) {
        return v == null ? null : new BigDecimal(v);
    }

    private Set<String> problems(CreateParcelBookingRequest request) {
        return validator.validate(request).stream().map(ConstraintViolation::getPropertyPath).map(Object::toString)
                .collect(Collectors.toSet());
    }

    @Test
    void noPinsOrPinsInSriLankaAreAccepted() {
        assertThat(problems(booking(null, null, null, null))).isEmpty();
        assertThat(problems(booking("6.9022", "79.8612", "7.2906", "80.6337"))).isEmpty();
        assertThat(problems(booking("5.8", "79.4", "10.0", "82.0"))).as("box edges").isEmpty();
    }

    @Test
    void halfAPinIsRefused() {
        assertThat(problems(booking("6.9022", null, null, null))).containsExactly("pickupLocationValid");
        assertThat(problems(booking(null, null, null, "80.6337"))).containsExactly("deliveryLocationValid");
    }

    @Test
    void aPinOutsideSriLankaIsRefused() {
        assertThat(problems(booking("51.5072", "-0.1276", null, null))).containsExactly("pickupLocationValid");
        assertThat(problems(booking("6.9", "79.86", "13.0827", "80.2707"))).as("Chennai").containsExactly("deliveryLocationValid");
        assertThat(problems(booking("95", "79.86", null, null))).as("out of range").containsExactly("pickupLocationValid");
    }
}
