package com.growloop.engagement.domain;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedSet;
import org.jspecify.annotations.Nullable;

/**
 * Visit streaks (E8). Visit days form runs: two visit days belong to one run when they are at most
 * {@code allowedGapDays + 1} calendar days apart. A run's length is its number of visit days. The current streak is the
 * last run while it is alive ({@code today − lastVisit ≤ allowedGapDays + 1}); otherwise it is 0 and BROKEN.
 */
public final class Streaks {

    private Streaks() {
    }

    public enum Status { ACTIVE, BROKEN, NONE }

    public record Run(LocalDate start, LocalDate end, int length) {
    }

    public record State(int current, int longestRun, @Nullable LocalDate lastVisit, @Nullable LocalDate startedOn, Status status,
            @Nullable Run currentRun) {
    }

    public static List<Run> runs(SortedSet<LocalDate> days, int allowedGapDays) {
        List<Run> runs = new ArrayList<>();
        LocalDate start = null;
        LocalDate previous = null;
        int length = 0;
        for (LocalDate day : days) {
            if (previous != null && ChronoUnit.DAYS.between(previous, day) <= allowedGapDays + 1) {
                length++;
            } else {
                if (previous != null) {
                    runs.add(new Run(start, previous, length));
                }
                start = day;
                length = 1;
            }
            previous = day;
        }
        if (previous != null) {
            runs.add(new Run(start, previous, length));
        }
        return runs;
    }

    public static int longestRun(SortedSet<LocalDate> days, int allowedGapDays) {
        return runs(days, allowedGapDays).stream().mapToInt(Run::length).max().orElse(0);
    }

    public static State evaluate(SortedSet<LocalDate> days, int allowedGapDays, LocalDate today) {
        List<Run> runs = runs(days, allowedGapDays);
        if (runs.isEmpty()) {
            return new State(0, 0, null, null, Status.NONE, null);
        }
        Run last = runs.getLast();
        int longest = runs.stream().mapToInt(Run::length).max().orElse(0);
        boolean alive = ChronoUnit.DAYS.between(last.end(), today) <= allowedGapDays + 1;
        return alive ? new State(last.length(), longest, last.end(), last.start(), Status.ACTIVE, last)
                : new State(0, longest, last.end(), null, Status.BROKEN, null);
    }

    /** The next configured milestone above {@code current}, if any. */
    public static @Nullable Integer nextMilestone(List<Integer> milestones, int current) {
        return milestones.stream().filter(m -> m > current).sorted().findFirst().orElse(null);
    }
}
