package com.growloop.rewards.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.growloop.rewards.api.Dtos.RewardRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Instant;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class RewardRequestValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private static RewardRequest req(String type, Integer percent, String amount, Integer required, Integer perCustomer, Integer total, Instant from,
            Instant to) {
        return new RewardRequest("Free Cappuccino", null, null, type, percent, amount, "STAMPS", required, perCustomer, total, from, to, null);
    }

    private Set<String> errors(RewardRequest r) {
        return validator.validate(r).stream().map(ConstraintViolation::getPropertyPath).map(Object::toString).collect(Collectors.toSet());
    }

    @Test
    void aFreeItemNeedsNoDiscountFields() {
        assertThat(errors(req("FREE_ITEM", null, null, 5, null, null, null, null))).isEmpty();
        assertThat(errors(req("FREE_ITEM", 10, null, 5, null, null, null, null))).contains("discountPercentConsistent");
        assertThat(errors(req("FREE_ADD_ON", null, "10.00", 5, null, null, null, null))).contains("discountAmountConsistent");
    }

    @Test
    void discountsNeedTheirOwnFieldOnly() {
        assertThat(errors(req("PERCENT_DISCOUNT", 10, null, 100, null, null, null, null))).isEmpty();
        assertThat(errors(req("PERCENT_DISCOUNT", null, null, 100, null, null, null, null))).contains("discountPercentConsistent");
        assertThat(errors(req("PERCENT_DISCOUNT", 101, null, 100, null, null, null, null))).contains("discountPercent");
        assertThat(errors(req("FIXED_DISCOUNT", null, "50.00", 100, null, null, null, null))).isEmpty();
        assertThat(errors(req("FIXED_DISCOUNT", null, "0.00", 100, null, null, null, null))).contains("discountAmountConsistent");
        assertThat(errors(req("FIXED_DISCOUNT", null, "50.5", 100, null, null, null, null))).contains("discountAmount");
        assertThat(errors(req("FIXED_DISCOUNT", 5, "50.00", 100, null, null, null, null))).contains("discountPercentConsistent");
    }

    @Test
    void requirementTypeAndLimitsAreBounded() {
        assertThat(errors(req("FREE_ITEM", null, null, 0, null, null, null, null))).contains("requiredBalance"); // R5: no free rewards
        assertThat(errors(req("FREE_ITEM", null, null, null, null, null, null, null))).contains("requiredBalance");
        assertThat(errors(req("CASHBACK", null, null, 5, null, null, null, null))).contains("rewardType");
        assertThat(errors(req("FREE_ITEM", null, null, 5, 0, null, null, null))).contains("perCustomerLimit");
        assertThat(errors(req("FREE_ITEM", null, null, 5, 3, 2, null, null))).contains("limitsConsistent");
        assertThat(errors(req("FREE_ITEM", null, null, 5, 2, 3, null, null))).isEmpty();
    }

    @Test
    void theValidityWindowMustBeOrdered() {
        Instant t = Instant.parse("2026-12-01T00:00:00Z");
        assertThat(errors(req("FREE_ITEM", null, null, 5, null, null, t, t))).contains("windowValid");
        assertThat(errors(req("FREE_ITEM", null, null, 5, null, null, t, t.plusSeconds(60)))).isEmpty();
    }

    @Test
    void nameIsRequired() {
        RewardRequest r = new RewardRequest(" ", null, null, "FREE_ITEM", null, null, "STAMPS", 5, null, null, null, null, null);
        assertThat(errors(r)).contains("name");
    }
}
