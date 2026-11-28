package com.growloop.customer.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** ADR-011 §3: STAFF see the mobile number masked to its last four digits. */
class MaskTest {

    @Test
    void keepsOnlyTheLastFourDigits() {
        assertThat(CustomerDirectoryService.mask("+919876543210")).isEqualTo("*********3210").hasSize(13);
        assertThat(CustomerDirectoryService.mask("1234")).isEqualTo("1234");
    }
}
