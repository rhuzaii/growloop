package com.growloop.engagement.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** Micrometer meters of contracts/engagement/README.md §6 (service port only). */
@Component
public class EngagementMetrics {

    private final MeterRegistry registry;

    EngagementMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void event(String type, String outcome) {
        Counter.builder("growloop.engagement.events").description("Events processed by Engagement").tag("type", type).tag("outcome", outcome)
                .register(registry).increment();
    }

    public void deadLetter(String topic) {
        Counter.builder("growloop.engagement.dead_letters").description("Events sent to a dead-letter topic").tag("topic", topic)
                .register(registry).increment();
    }

    public void missionCompleted() {
        Counter.builder("growloop.engagement.missions.completed").description("Mission completions").register(registry).increment();
    }

    public void challengeCompleted() {
        Counter.builder("growloop.engagement.challenges.completed").description("Challenge completions").register(registry).increment();
    }

    public void streakUpdate() {
        Counter.builder("growloop.engagement.streak.updates").description("Streak changes").register(registry).increment();
    }

    public void badgeUnlocked() {
        Counter.builder("growloop.engagement.badges.unlocked").description("Badge unlocks").register(registry).increment();
    }

    public void outcome(String result) {
        Counter.builder("growloop.engagement.outcomes").description("Bonus grant attempts").tag("result", result).register(registry).increment();
    }

    public void reconciliationCorrections(int count) {
        Counter.builder("growloop.engagement.reconciliation.corrections").description("Derived values corrected by reconciliation")
                .register(registry).increment(count);
    }
}
