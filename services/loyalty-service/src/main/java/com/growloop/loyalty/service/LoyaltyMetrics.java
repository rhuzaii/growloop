package com.growloop.loyalty.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** Event-processing metrics (L11), visible at /actuator/metrics on the service port. */
@Component
public class LoyaltyMetrics {

    private final MeterRegistry registry;

    LoyaltyMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void event(String type, String outcome) {
        Counter.builder("growloop.loyalty.events").description("Purchase events processed by Loyalty")
                .tag("type", type).tag("outcome", outcome).register(registry).increment();
    }

    public void deadLetter(String topic) {
        Counter.builder("growloop.loyalty.dead_letters").description("Events sent to a dead-letter topic")
                .tag("topic", topic).register(registry).increment();
    }

    public void hold(String action, String outcome) {
        Counter.builder("growloop.loyalty.holds").description("Redemption hold calls by action and outcome")
                .tag("action", action).tag("outcome", outcome).register(registry).increment();
    }

    public void bonus(String outcome) {
        Counter.builder("growloop.loyalty.bonuses").description("Engagement bonus calls by outcome").tag("outcome", outcome).register(registry).increment();
    }

    public void staleHolds(int count) {
        Counter.builder("growloop.loyalty.holds.stale").description("Holds HELD for more than 24 hours (alert only)")
                .register(registry).increment(count);
    }

    public void reconciliationMismatches(int count) {
        Counter.builder("growloop.loyalty.reconciliation.mismatches").description("Accounts whose balance differs from the ledger")
                .register(registry).increment(count);
    }
}
