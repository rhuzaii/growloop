package com.growloop.rewards.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/** Micrometer meters of contracts/rewards/README.md §5 (service port only). */
@Component
public class RewardsMetrics {

    static final List<String> OPEN_STATES = List.of("RESERVING", "ISSUED", "REDEEMING", "RELEASING", "NEEDS_REVIEW");

    private final MeterRegistry registry;
    private final Map<String, AtomicLong> open = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> oldest = new ConcurrentHashMap<>();

    RewardsMetrics(MeterRegistry registry) {
        this.registry = registry;
        for (String s : OPEN_STATES) {
            open.put(s, registry.gauge("growloop.rewards.redemptions.open", List.of(io.micrometer.core.instrument.Tag.of("status", s)),
                    new AtomicLong()));
            oldest.put(s, registry.gauge("growloop.rewards.redemptions.oldest_age_seconds",
                    List.of(io.micrometer.core.instrument.Tag.of("status", s)), new AtomicLong()));
        }
    }

    public void event(String type, String outcome) {
        Counter.builder("growloop.rewards.events").description("Loyalty events processed by Rewards")
                .tag("type", type).tag("outcome", outcome).register(registry).increment();
    }

    public void deadLetter(String topic) {
        Counter.builder("growloop.rewards.dead_letters").description("Events sent to a dead-letter topic")
                .tag("topic", topic).register(registry).increment();
    }

    public void unlock() {
        Counter.builder("growloop.rewards.unlocks").description("Rewards unlocked").register(registry).increment();
    }

    public void redemption(String transition) {
        Counter.builder("growloop.rewards.redemptions").description("Redemption state changes")
                .tag("to", transition).register(registry).increment();
    }

    public void recovery(String action, String result) {
        Counter.builder("growloop.rewards.recovery.attempts").description("Recovery worker attempts")
                .tag("action", action).tag("result", result).register(registry).increment();
    }

    public void verifyFailure(String reason) {
        Counter.builder("growloop.rewards.verify.failures").description("Failed code verifications")
                .tag("reason", reason).register(registry).increment();
    }

    public void alert(String kind) {
        Counter.builder("growloop.rewards.alerts").description("Redemption alerts (NEEDS_REVIEW, stuck states)")
                .tag("kind", kind).register(registry).increment();
    }

    void setOpen(String status, long count, long oldestAgeSeconds) {
        open.get(status).set(count);
        oldest.get(status).set(oldestAgeSeconds);
    }

}
