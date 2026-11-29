package com.growloop.engagement.domain;

import com.growloop.engagement.domain.Activity.Earning;
import com.growloop.engagement.domain.Activity.Purchase;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Mission goal evaluation (E3, E4): progress is always recomputed from the facts, never incremented, so duplicate,
 * re-published, late or out-of-order events cannot change the result twice.
 */
public final class Goals {

    private Goals() {
    }

    public enum Metric { VISIT_COUNT, PURCHASE_COUNT, CONSECUTIVE_VISIT_DAYS, LOYALTY_EARNED }

    public record Goal(Metric metric, int target, @Nullable Integer withinDays) {
    }

    public record GoalProgress(Metric metric, int target, int current) {
        public boolean met() {
            return current >= target;
        }
    }

    /** What counts for one participation: purchases in [from, until), at or above the minimum amount. */
    public record Scope(Instant from, @Nullable Instant until, BigDecimal minimumAmount, ZoneId zone) {
        boolean includes(Purchase p) {
            return !p.purchasedAt().isBefore(from) && (until == null || p.purchasedAt().isBefore(until)) && p.amount().compareTo(minimumAmount) >= 0;
        }
    }

    public static List<GoalProgress> evaluate(List<Goal> goals, Scope scope, List<Purchase> purchases, List<Earning> earnings) {
        List<Purchase> counted = purchases.stream().filter(scope::includes).toList();
        List<GoalProgress> out = new ArrayList<>();
        for (Goal g : goals) {
            long value = switch (g.metric()) {
                case VISIT_COUNT -> days(counted, scope.zone()).size();
                case PURCHASE_COUNT -> g.withinDays() == null ? counted.size() : maxInWindow(counted, scope.zone(), g.withinDays());
                case CONSECUTIVE_VISIT_DAYS -> Streaks.longestRun(days(counted, scope.zone()), 0);
                case LOYALTY_EARNED -> earned(counted, earnings);
            };
            out.add(new GoalProgress(g.metric(), g.target(), (int) Math.max(0, Math.min(value, g.target()))));
        }
        return out;
    }

    public static boolean complete(List<GoalProgress> progress) {
        return !progress.isEmpty() && progress.stream().allMatch(GoalProgress::met);
    }

    /** Average of min(100, floor(100 × current ÷ target)). */
    public static int percent(List<GoalProgress> progress) {
        if (progress.isEmpty()) {
            return 0;
        }
        int sum = 0;
        for (GoalProgress p : progress) {
            sum += Math.min(100, (int) Math.floor(100.0 * p.current() / p.target()));
        }
        return sum / progress.size();
    }

    public static TreeSet<LocalDate> days(List<Purchase> purchases, ZoneId zone) {
        return purchases.stream().map(p -> p.day(zone)).collect(Collectors.toCollection(TreeSet::new));
    }

    /** Most purchases inside any {@code windowDays} consecutive business-local days. */
    static long maxInWindow(List<Purchase> purchases, ZoneId zone, int windowDays) {
        List<LocalDate> sorted = purchases.stream().map(p -> p.day(zone)).sorted().toList();
        long best = 0;
        int start = 0;
        for (int end = 0; end < sorted.size(); end++) {
            while (ChronoUnit.DAYS.between(sorted.get(start), sorted.get(end)) >= windowDays) {
                start++;
            }
            best = Math.max(best, end - start + 1);
        }
        return best;
    }

    /** EARN minus REVERSAL of the purchases that count; a bonus or adjustment never counts (E3). */
    static long earned(List<Purchase> counted, List<Earning> earnings) {
        Set<UUID> ids = counted.stream().map(Purchase::purchaseId).collect(Collectors.toSet());
        return Math.max(0, earnings.stream().filter(e -> ids.contains(e.purchaseId())).mapToLong(Earning::delta).sum());
    }
}
