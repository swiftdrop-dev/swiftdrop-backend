package com.swiftdrop.tracking.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class PublicLocationRedactorTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "No 18, Temple Road, Colombo 03 | Colombo 03",
            "45 Galle Road, Colombo 03      | Colombo 03",
            "Kandy                          | Kandy",
            "Colombo Hub                    | Colombo Hub",
            "'  Kandy, '                    | ",
            "18 Temple Road                 | ",
            "No. 18/2A Temple Road          | ",
    })
    void keepsOnlyTheArea(String location, String expected) {
        assertThat(PublicLocationRedactor.toArea(location)).isEqualTo(expected);
    }

    @Test
    void blankBecomesNull() {
        assertThat(PublicLocationRedactor.toArea(null)).isNull();
        assertThat(PublicLocationRedactor.toArea("   ")).isNull();
    }
}
