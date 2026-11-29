package com.growloop.engagement.domain;

/** Badge unlock conditions (E9): one metric and a threshold; unlocked once and never revoked. */
public final class Badges {

    private Badges() {
    }

    public enum Metric { VISIT_COUNT, PURCHASE_COUNT, LONGEST_STREAK, MISSIONS_COMPLETED, LOYALTY_EARNED }

    /** A customer's lifetime values at one business, from facts (visits, purchases, loyalty) and history (streak, missions). */
    public record Values(long visits, long purchases, long longestStreak, long missionsCompleted, long loyaltyEarned) {
        public long of(Metric metric) {
            return switch (metric) {
                case VISIT_COUNT -> visits;
                case PURCHASE_COUNT -> purchases;
                case LONGEST_STREAK -> longestStreak;
                case MISSIONS_COMPLETED -> missionsCompleted;
                case LOYALTY_EARNED -> loyaltyEarned;
            };
        }
    }

    public static boolean qualifies(Metric metric, int threshold, Values values) {
        return values.of(metric) >= threshold;
    }
}
