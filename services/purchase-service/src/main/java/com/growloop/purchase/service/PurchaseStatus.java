package com.growloop.purchase.service;

/** ADR-010 §5: COMPLETED → CANCELLED, one way. There is no other transition. */
public enum PurchaseStatus {
    COMPLETED,
    CANCELLED;

    public boolean canCancel() {
        return this == COMPLETED;
    }
}
