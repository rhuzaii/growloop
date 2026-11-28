package com.growloop.purchase.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.growloop.purchase.api.Dtos.CancelPurchaseRequest;
import com.growloop.purchase.api.Dtos.CreatePurchaseRequest;
import com.growloop.purchase.api.Dtos.PurchaseItemRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Bean Validation of the request DTOs: these become 400 VALIDATION_ERROR with fieldErrors. */
class RequestValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
    private final UUID customer = UUID.randomUUID();

    private Set<String> invalidFields(Object request) {
        return validator.validate(request).stream().map(ConstraintViolation::getPropertyPath).map(Object::toString)
                .collect(Collectors.toSet());
    }

    @Test
    void aDescriptionOnlyPurchaseIsValid() {
        assertThat(invalidFields(new CreatePurchaseRequest(customer, "INR", "180.50", "Cold coffee", null))).isEmpty();
    }

    @Test
    void anItemsOnlyPurchaseIsValid() {
        assertThat(invalidFields(new CreatePurchaseRequest(customer, "INR", "150.00", null,
                List.of(new PurchaseItemRequest("Cappuccino", 1, "150.00"))))).isEmpty();
    }

    @Test
    void moreThanTwoDecimalsIsRejectedNotRounded() {
        assertThat(invalidFields(new CreatePurchaseRequest(customer, "INR", "250.005", "x", null))).containsExactly("amount");
    }

    @Test
    void zeroAndNegativeAmountsAreRejected() {
        assertThat(invalidFields(new CreatePurchaseRequest(customer, "INR", "0.00", "x", null))).containsExactly("amount");
        assertThat(invalidFields(new CreatePurchaseRequest(customer, "INR", "-5.00", "x", null))).containsExactly("amount");
    }

    @Test
    void descriptionOrItemsIsRequired() {
        assertThat(invalidFields(new CreatePurchaseRequest(customer, "INR", "10.00", null, null))).containsExactly("description");
        assertThat(invalidFields(new CreatePurchaseRequest(customer, "INR", "10.00", "   ", null))).containsExactly("description");
        assertThat(invalidFields(new CreatePurchaseRequest(customer, "INR", "10.00", null, List.of()))).contains("description");
    }

    @Test
    void requiredFieldsAreReported() {
        assertThat(invalidFields(new CreatePurchaseRequest(null, null, null, "x", null)))
                .containsExactlyInAnyOrder("customerId", "currency", "amount");
    }

    @Test
    void itemsAreValidated() {
        assertThat(invalidFields(new CreatePurchaseRequest(customer, "INR", "10.00", null,
                List.of(new PurchaseItemRequest("", 0, "1.234")))))
                .containsExactlyInAnyOrder("items[0].name", "items[0].quantity", "items[0].unitPrice");
        assertThat(invalidFields(new CreatePurchaseRequest(customer, "INR", "10.00", null,
                List.of(new PurchaseItemRequest("Tea", 1001, "1.00"))))).containsExactly("items[0].quantity");
    }

    @Test
    void cancellationNeedsAKnownReasonAndANoteForOther() {
        assertThat(invalidFields(new CancelPurchaseRequest("ENTERED_IN_ERROR", null))).isEmpty();
        assertThat(invalidFields(new CancelPurchaseRequest("CHANGED_MIND", null))).containsExactly("reasonCode");
        assertThat(invalidFields(new CancelPurchaseRequest(null, null))).containsExactly("reasonCode");
        assertThat(invalidFields(new CancelPurchaseRequest("OTHER", null))).containsExactly("note");
        assertThat(invalidFields(new CancelPurchaseRequest("OTHER", "abc"))).containsExactly("note");
        assertThat(invalidFields(new CancelPurchaseRequest("OTHER", "Charged twice at the counter"))).isEmpty();
    }
}
