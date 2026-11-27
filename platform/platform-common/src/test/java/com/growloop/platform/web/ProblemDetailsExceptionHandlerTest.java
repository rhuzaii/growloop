package com.growloop.platform.web;

import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

class ProblemDetailsExceptionHandlerTest {

    private static final String UUID_PATTERN = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new ProblemDetailsExceptionHandler())
                .addFilters(new CorrelationIdFilter())
                .build();
    }

    @Test
    void validationErrorsBecomeProblemDetailsWithFieldErrors() throws Exception {
        mockMvc.perform(post("/test/validated")
                        .header(CorrelationId.HEADER, "3f6c2a5e-8f4b-4d0e-9a51-2b7c1e9d4a10")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"amount\":-1}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.type").value("https://growloop.example/problems/validation-error"))
                .andExpect(jsonPath("$.instance").value("/test/validated"))
                .andExpect(jsonPath("$.correlationId").value("3f6c2a5e-8f4b-4d0e-9a51-2b7c1e9d4a10"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.fieldErrors.length()").value(2));
    }

    @Test
    void apiExceptionCarriesCodeAndRetryableFlag() throws Exception {
        mockMvc.perform(get("/test/pending"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("CUSTOMER_LINK_PENDING"))
                .andExpect(jsonPath("$.title").value("Customer is being set up"))
                .andExpect(jsonPath("$.retryable").value(true))
                .andExpect(jsonPath("$.correlationId").value(matchesPattern(UUID_PATTERN)));
    }

    @Test
    void unexpectedExceptionsDoNotLeakInternals() throws Exception {
        mockMvc.perform(get("/test/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred."))
                .andExpect(content().string(not(containsString("SELECT secret"))));
    }

    @Test
    void standardSpringErrorsAreDecorated() throws Exception {
        mockMvc.perform(post("/test/pending"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"))
                .andExpect(jsonPath("$.correlationId").value(matchesPattern(UUID_PATTERN)));
    }

    @Test
    void correlationIdIsEchoedAndInvalidValuesReplaced() throws Exception {
        mockMvc.perform(get("/test/ok").header(CorrelationId.HEADER, "3f6c2a5e-8f4b-4d0e-9a51-2b7c1e9d4a10"))
                .andExpect(status().isOk())
                .andExpect(header().string(CorrelationId.HEADER, "3f6c2a5e-8f4b-4d0e-9a51-2b7c1e9d4a10"));
        mockMvc.perform(get("/test/ok").header(CorrelationId.HEADER, "<script>not-a-uuid"))
                .andExpect(header().string(CorrelationId.HEADER, matchesPattern(UUID_PATTERN)));
        mockMvc.perform(get("/test/ok"))
                .andExpect(header().string(CorrelationId.HEADER, matchesPattern(UUID_PATTERN)));
    }

    record ValidatedRequest(@NotBlank String name, @Positive BigDecimal amount) {
    }

    @RestController
    static class TestController {

        @PostMapping("/test/validated")
        String validated(@Valid @RequestBody ValidatedRequest request) {
            return "ok";
        }

        @GetMapping("/test/pending")
        String pending() {
            throw new ApiException(HttpStatus.CONFLICT, "CUSTOMER_LINK_PENDING", "Customer is being set up",
                    "Retry shortly.", true);
        }

        @GetMapping("/test/boom")
        String boom() {
            throw new IllegalStateException("SELECT secret FROM internal_table");
        }

        @GetMapping("/test/ok")
        String ok() {
            return "ok";
        }
    }
}
