package com.growloop.purchase.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.growloop.platform.web.ApiException;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** ADR-010 §1 money rules and §5 status transitions. */
class PurchaseRulesTest {

    private static final BigDecimal MAX = new BigDecimal("1000000.00");

    @Test
    void normalizesToTwoDecimalsWithoutRounding() {
        assertThat(PurchaseRules.validate("INR", "250", List.of(), MAX)).isEqualByComparingTo("250.00");
        assertThat(PurchaseRules.format(PurchaseRules.parse("180.5"))).isEqualTo("180.50");
        assertThat(PurchaseRules.format(PurchaseRules.parse("0.01"))).isEqualTo("0.01");
    }

    @ParameterizedTest
    @ValueSource(strings = {"250.00", "0.01", "1000000.00", "1000000", "99.9"})
    void acceptedAmountsMatchTheInputFormat(String amount) {
        assertThat(amount).matches(PurchaseRules.MONEY_INPUT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"250.005", "-1.00", "1e3", "01.00", "250.", ".50", "12345678901.00", "", " 250.00", "250,00"})
    void malformedAmountsAreRejectedByTheInputFormat(String amount) {
        assertThat(amount).doesNotMatch(PurchaseRules.MONEY_INPUT);
    }

    @Test
    void onlyInrIsAccepted() {
        assertThatThrownBy(() -> PurchaseRules.validate("USD", "10.00", List.of(), MAX))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("UNSUPPORTED_CURRENCY");
                    assertThat(e.getStatus().value()).isEqualTo(422);
                });
        assertThatThrownBy(() -> PurchaseRules.validate("inr", "10.00", List.of(), MAX))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("UNSUPPORTED_CURRENCY"));
    }

    @Test
    void zeroIsNotAPurchase() {
        assertThatThrownBy(() -> PurchaseRules.validate("INR", "0.00", List.of(), MAX))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus().value()).isEqualTo(400));
    }

    @Test
    void theMaximumIsInclusive() {
        assertThat(PurchaseRules.validate("INR", "1000000.00", List.of(), MAX)).isEqualByComparingTo(MAX);
        assertThatThrownBy(() -> PurchaseRules.validate("INR", "1000000.01", List.of(), MAX))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("AMOUNT_TOO_LARGE");
                    assertThat(e.getStatus().value()).isEqualTo(422);
                });
    }

    @Test
    void itemsMustAddUpExactly() {
        List<PurchaseRules.Item> items = List.of(new PurchaseRules.Item("Cappuccino", 1, new BigDecimal("150.00")),
                new PurchaseRules.Item("Brownie", 2, new BigDecimal("50.00")));
        assertThat(PurchaseRules.validate("INR", "250.00", items, MAX)).isEqualByComparingTo("250.00");
        assertThatThrownBy(() -> PurchaseRules.validate("INR", "250.01", items, MAX))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("ITEM_TOTAL_MISMATCH");
                    assertThat(e.getMessage()).contains("250.00", "250.01");
                });
    }

    @Test
    void lineTotalIsQuantityTimesUnitPriceAndFreeItemsAreAllowed() {
        assertThat(new PurchaseRules.Item("Cookie", 3, new BigDecimal("33.33")).lineTotal()).isEqualByComparingTo("99.99");
        assertThat(PurchaseRules.validate("INR", "99.99", List.of(new PurchaseRules.Item("Cookie", 3, new BigDecimal("33.33")),
                new PurchaseRules.Item("Water", 1, new BigDecimal("0.00"))), MAX)).isEqualByComparingTo("99.99");
    }

    @Test
    void onlyCompletedPurchasesCanBeCancelled() {
        assertThat(PurchaseStatus.COMPLETED.canCancel()).isTrue();
        assertThat(PurchaseStatus.CANCELLED.canCancel()).isFalse();
    }

    @Test
    void advisoryLockIdIsStablePerScopeAndKey() {
        assertThat(IdempotencyService.lockId("b|POST /api/v1/purchases", "k1")).isEqualTo(IdempotencyService.lockId("b|POST /api/v1/purchases", "k1"));
        assertThat(IdempotencyService.lockId("b|POST /api/v1/purchases", "k1")).isNotEqualTo(IdempotencyService.lockId("c|POST /api/v1/purchases", "k1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "has space in it 1234", "a/b/c/d/e/f/g/h/i/j"})
    void malformedIdempotencyKeysAreRejected(String key) {
        assertThatThrownBy(() -> IdempotencyService.requireKey(key))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("VALIDATION_ERROR"));
    }

    @Test
    void aMissingIdempotencyKeyHasItsOwnCode() {
        assertThatThrownBy(() -> IdempotencyService.requireKey(null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED"));
        IdempotencyService.requireKey("3f6c2a5e-8f4b-4d0e-9a51-2b7c1e9d4a10");
    }
}
