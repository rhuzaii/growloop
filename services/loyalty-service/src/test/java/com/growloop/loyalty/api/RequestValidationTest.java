package com.growloop.loyalty.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.growloop.loyalty.api.Dtos.AdjustmentRequest;
import com.growloop.loyalty.api.Dtos.EarningRuleDto;
import com.growloop.loyalty.api.Dtos.PreviewRequest;
import com.growloop.loyalty.api.Dtos.ProgramRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Bean Validation of loyalty requests (400 VALIDATION_ERROR with fieldErrors). */
class RequestValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
    private static final EarningRuleDto STAMPS = new EarningRuleDto("ONE_STAMP_PER_ELIGIBLE_PURCHASE", "100.00", null, null, "INR");
    private static final EarningRuleDto POINTS = new EarningRuleDto("POINTS_PER_AMOUNT_SPENT", "0.00", "100.00", 10, "INR");

    private Set<String> invalid(Object o) {
        return validator.validate(o).stream().map(ConstraintViolation::getPropertyPath).map(Object::toString).collect(Collectors.toSet());
    }

    @Test
    void validProgramsPass() {
        assertThat(invalid(new ProgramRequest("Coffee Club", null, "STAMPS", STAMPS, 5, null, null, null))).isEmpty();
        assertThat(invalid(new ProgramRequest("Bean Points", "d", "POINTS", POINTS, 100, "t", null, null))).isEmpty();
    }

    @Test
    void ruleFieldsMustMatchTheRuleKind() {
        assertThat(invalid(new EarningRuleDto("POINTS_PER_AMOUNT_SPENT", "0.00", null, null, "INR"))).contains("pointsFields");
        assertThat(invalid(new EarningRuleDto("ONE_STAMP_PER_ELIGIBLE_PURCHASE", "0.00", "100.00", 10, "INR"))).contains("pointsFields");
        assertThat(invalid(new EarningRuleDto("POINTS_PER_AMOUNT_SPENT", "0.00", "0.00", 10, "INR"))).contains("amountStep");
        assertThat(invalid(new EarningRuleDto("POINTS_PER_AMOUNT_SPENT", "0.00", "100.00", 0, "INR"))).contains("pointsPerStep");
        assertThat(invalid(new EarningRuleDto("POINTS_PER_AMOUNT_SPENT", "0.00", "100.00", 10001, "INR"))).contains("pointsPerStep");
        assertThat(invalid(new EarningRuleDto("FREE_COFFEE", "0.00", null, null, "INR"))).contains("kind");
    }

    @Test
    void moneyNeedsExactlyTwoDecimals() {
        assertThat(invalid(new EarningRuleDto("ONE_STAMP_PER_ELIGIBLE_PURCHASE", "100", null, null, "INR"))).contains("minimumPurchaseAmount");
        assertThat(invalid(new EarningRuleDto("ONE_STAMP_PER_ELIGIBLE_PURCHASE", "100.005", null, null, "INR"))).contains("minimumPurchaseAmount");
    }

    @Test
    void programFieldsAreChecked() {
        assertThat(invalid(new ProgramRequest("", null, "STAMPS", STAMPS, 5, null, null, null))).contains("name");
        assertThat(invalid(new ProgramRequest("x".repeat(81), null, "STAMPS", STAMPS, 5, null, null, null))).contains("name");
        assertThat(invalid(new ProgramRequest("C", null, "CASHBACK", STAMPS, 5, null, null, null))).contains("type");
        assertThat(invalid(new ProgramRequest("C", null, "STAMPS", STAMPS, 0, null, null, null))).contains("rewardThreshold");
        assertThat(invalid(new ProgramRequest("C", null, "STAMPS", null, 5, null, null, null))).contains("earningRule");
    }

    @Test
    void previewNeedsOneToTenPositiveAmounts() {
        assertThat(invalid(new PreviewRequest("POINTS", POINTS, List.of("250.00")))).isEmpty();
        assertThat(invalid(new PreviewRequest("POINTS", POINTS, List.of()))).contains("amounts");
        assertThat(invalid(new PreviewRequest("POINTS", POINTS, List.of("0.00")))).contains("amounts");
    }

    @Test
    void adjustmentsAreBoundedAndNeedAReason() {
        UUID c = UUID.randomUUID();
        assertThat(invalid(new AdjustmentRequest(c, -1, "Stamp added in error"))).isEmpty();
        assertThat(invalid(new AdjustmentRequest(c, 0, "Stamp added in error"))).contains("delta");
        assertThat(invalid(new AdjustmentRequest(c, 10001, "Stamp added in error"))).contains("delta");
        assertThat(invalid(new AdjustmentRequest(c, 1, "abc"))).contains("reason");
        assertThat(invalid(new AdjustmentRequest(null, 1, "Good reason"))).contains("customerId");
    }
}
