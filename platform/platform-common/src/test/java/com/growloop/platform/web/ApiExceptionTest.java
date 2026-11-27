package com.growloop.platform.web;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ApiExceptionTest {

    @Test
    void rejectsCodesThatAreNotUpperSnakeCase() {
        assertThatThrownBy(() -> new ApiException(HttpStatus.BAD_REQUEST, "bad-code", "t", "d"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
