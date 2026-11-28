package com.growloop.purchase.service;

import com.growloop.platform.web.ApiException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * Money and purchase rules of ADR-010 §1, free of I/O so they are unit-tested directly. Field-format errors (more than
 * two decimals, non-positive amount, missing description/items) are rejected earlier by Bean Validation with 400;
 * the rules here produce the 422 codes of the contract.
 */
public final class PurchaseRules {

    /** Up to 10 integer digits (NUMERIC(12,2)) and at most two fraction digits. Never rounded. */
    public static final String MONEY_INPUT = "^(0|[1-9][0-9]{0,9})(\\.[0-9]{1,2})?$";
    public static final String CURRENCY = "INR";

    private PurchaseRules() {
    }

    public record Item(String name, int quantity, BigDecimal unitPrice) {
        public BigDecimal lineTotal() {
            return unitPrice.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.UNNECESSARY);
        }
    }

    /** Parses an already format-checked amount and normalizes it to scale 2 without rounding. */
    public static BigDecimal parse(String amount) {
        return new BigDecimal(amount).setScale(2, RoundingMode.UNNECESSARY);
    }

    public static String format(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }

    /** Throws the 422 Problem Details of POST /purchases; returns the normalized amount. */
    public static BigDecimal validate(String currency, String amountText, List<Item> items, BigDecimal maxAmount) {
        if (!CURRENCY.equals(currency)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "UNSUPPORTED_CURRENCY", "Unsupported currency",
                    "Only INR is supported.");
        }
        BigDecimal amount = parse(amountText);
        if (amount.signum() <= 0) {
            // Bean Validation already rejects this; kept so the rule holds for every caller.
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed", "The amount must be greater than zero.");
        }
        if (amount.compareTo(maxAmount) > 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "AMOUNT_TOO_LARGE", "Amount too large",
                    "The amount exceeds the maximum of " + format(maxAmount) + " INR.");
        }
        if (items != null && !items.isEmpty()) {
            BigDecimal total = items.stream().map(Item::lineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (total.compareTo(amount) != 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "ITEM_TOTAL_MISMATCH", "Items do not add up",
                        "The item totals (" + format(total) + ") do not equal the amount (" + format(amount) + ").");
            }
        }
        return amount;
    }
}
