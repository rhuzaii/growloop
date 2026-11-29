package com.growloop.engagement.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** DTOs of contracts/engagement/openapi.yaml. Requests never carry a businessId, progress or a status; unknown fields are rejected. */
public final class Dtos {

    public static final String MONEY = "^\\d{1,8}\\.\\d{2}$";
    static final String METRICS = "VISIT_COUNT|PURCHASE_COUNT|CONSECUTIVE_VISIT_DAYS|LOYALTY_EARNED";

    private Dtos() {
    }

    public record Page<T>(List<T> items, int page, int size, long totalElements, int totalPages) {
        public static <T> Page<T> of(List<T> items, int page, int size, long total) {
            return new Page<>(items, page, size, total, size == 0 ? 0 : (int) ((total + size - 1) / size));
        }
    }

    // ------------------------------------------------------------------ settings

    public record StreakSettings(@NotNull Boolean enabled, @NotNull @Min(0) @Max(3) Integer allowedGapDays,
            @NotNull @Size(max = 6) List<@NotNull @Min(2) @Max(365) Integer> milestones,
            @NotNull @Pattern(regexp = MONEY, message = "must be an amount with exactly two decimals") String minimumPurchaseAmount) {

        @JsonIgnore
        @AssertTrue(message = "milestones must be distinct")
        public boolean isMilestonesDistinct() {
            return milestones == null || new HashSet<>(milestones).size() == milestones.size();
        }
    }

    public record SettingsRequest(@NotBlank @Size(min = 3, max = 64) String timeZone, @NotNull @Valid StreakSettings streak) {
    }

    public record Settings(String timeZone, StreakSettings streak, String etag, @Nullable Instant updatedAt) {
    }

    // ------------------------------------------------------------------ missions

    public record Goal(@NotNull @Pattern(regexp = METRICS) String metric, @NotNull @Min(1) @Max(1000) Integer target,
            @Nullable @Min(1) @Max(90) Integer withinDays) {
    }

    public record Outcome(@NotNull @Pattern(regexp = "NONE|LOYALTY_BONUS") String kind, @Nullable @Min(1) @Max(10000) Integer amount) {

        @JsonIgnore
        @AssertTrue(message = "amount is required for LOYALTY_BONUS and not allowed for NONE")
        public boolean isAmountConsistent() {
            return "LOYALTY_BONUS".equals(kind) == (amount != null);
        }
    }

    public record MissionRequest(
            @NotBlank @Size(min = 2, max = 80) String name,
            @Nullable @Size(max = 500) String description,
            @Nullable @Size(max = 40) String category,
            @NotNull @Pattern(regexp = METRICS + "|COMBINATION") String type,
            @NotEmpty @Size(max = 3) List<@NotNull @Valid Goal> goals,
            @NotNull @Pattern(regexp = MONEY, message = "must be an amount with exactly two decimals") String minimumPurchaseAmount,
            @NotNull Instant startsAt,
            @Nullable Instant endsAt,
            @NotNull @Pattern(regexp = "AUTO|JOIN_REQUIRED") String participation,
            @Nullable @Min(1) @Max(1000000) Integer maxParticipants,
            @NotNull @Valid Outcome outcome) {

        @JsonIgnore
        @AssertTrue(message = "goals: exactly one goal matching the type, or 2-3 goals with different metrics for COMBINATION")
        public boolean isGoalsConsistent() {
            if (goals == null || type == null || goals.stream().anyMatch(g -> g == null || g.metric() == null)) {
                return true;
            }
            if ("COMBINATION".equals(type)) {
                return goals.size() >= 2 && goals.stream().map(Goal::metric).distinct().count() == goals.size();
            }
            return goals.size() == 1 && type.equals(goals.getFirst().metric());
        }

        @JsonIgnore
        @AssertTrue(message = "withinDays is only allowed for PURCHASE_COUNT goals")
        public boolean isWithinDaysConsistent() {
            return goals == null || goals.stream().allMatch(g -> g == null || g.withinDays() == null || "PURCHASE_COUNT".equals(g.metric()));
        }

        @JsonIgnore
        @AssertTrue(message = "endsAt must be after startsAt")
        public boolean isWindowValid() {
            return startsAt == null || endsAt == null || endsAt.isAfter(startsAt);
        }
    }

    public record Mission(UUID missionId, UUID businessId, String name, @Nullable String description, @Nullable String category, String type,
            List<Goal> goals, String minimumPurchaseAmount, Instant startsAt, @Nullable Instant endsAt, String participation,
            @Nullable Integer maxParticipants, Outcome outcome, String status, boolean everActivated, long participants, long completions,
            String etag, Instant createdAt, Instant updatedAt) {
    }

    public record GoalProgress(String metric, int target, int current) {
    }

    public record Progress(List<GoalProgress> goals, int percent) {
    }

    public record Participant(UUID customerId, String status, Progress progress, @Nullable Instant joinedAt, @Nullable Instant completedAt,
            String outcomeStatus, @Nullable Instant lastProgressAt) {
    }

    public record MyMission(UUID missionId, UUID businessId, String name, @Nullable String description, @Nullable String category, String type,
            List<Goal> goals, String minimumPurchaseAmount, Instant startsAt, @Nullable Instant endsAt, String participation, Outcome outcome,
            String missionStatus, boolean joined, boolean joinable, String status, Progress progress, @Nullable Instant joinedAt,
            @Nullable Instant completedAt, String outcomeStatus) {
    }

    // ------------------------------------------------------------------ challenges

    public record ChallengeRequest(
            @NotBlank @Size(min = 2, max = 80) String name,
            @Nullable @Size(max = 500) String description,
            @NotNull @Size(min = 2, max = 5) List<@NotNull UUID> missionIds,
            @NotNull Instant startsAt,
            @Nullable Instant endsAt,
            @NotNull @Pattern(regexp = "AUTO|JOIN_REQUIRED") String participation,
            @NotNull @Valid Outcome outcome) {

        @JsonIgnore
        @AssertTrue(message = "missionIds must be distinct")
        public boolean isMissionsDistinct() {
            return missionIds == null || new HashSet<>(missionIds).size() == missionIds.size();
        }

        @JsonIgnore
        @AssertTrue(message = "endsAt must be after startsAt")
        public boolean isWindowValid() {
            return startsAt == null || endsAt == null || endsAt.isAfter(startsAt);
        }
    }

    public record ChallengeMission(UUID missionId, String name, String status) {
    }

    public record Challenge(UUID challengeId, UUID businessId, String name, @Nullable String description, List<ChallengeMission> missions,
            Instant startsAt, @Nullable Instant endsAt, String participation, Outcome outcome, String status, long participants, long completions,
            String etag, Instant createdAt, Instant updatedAt) {
    }

    public record MyChallenge(UUID challengeId, UUID businessId, String name, @Nullable String description, Instant startsAt,
            @Nullable Instant endsAt, String participation, Outcome outcome, boolean joined, boolean joinable, String status,
            List<MyMission> missions, int missionsCompleted, int missionsTotal, @Nullable Instant completedAt, String outcomeStatus) {
    }

    // ------------------------------------------------------------------ badges and achievements

    public record BadgeCondition(
            @NotNull @Pattern(regexp = "VISIT_COUNT|PURCHASE_COUNT|LONGEST_STREAK|MISSIONS_COMPLETED|LOYALTY_EARNED") String metric,
            @NotNull @Min(1) @Max(10000) Integer threshold) {
    }

    public record BadgeRequest(@NotBlank @Size(min = 2, max = 60) String name, @Nullable @Size(max = 300) String description,
            @Nullable @Size(max = 40) String category,
            @NotNull @Pattern(regexp = "CUP|STAR|FLAME|COMPASS|CROWN|HEART|MEDAL|LEAF") String icon,
            @NotNull @Valid BadgeCondition condition) {
    }

    public record Badge(UUID badgeId, UUID businessId, String name, @Nullable String description, @Nullable String category, String icon,
            BadgeCondition condition, String status, boolean everActivated, long unlocks, String etag, Instant createdAt, Instant updatedAt) {
    }

    public record MyBadge(UUID badgeId, String name, @Nullable String description, @Nullable String category, String icon,
            BadgeCondition condition, boolean unlocked, @Nullable Instant unlockedAt, long current) {
    }

    public record Achievement(UUID achievementId, String kind, UUID customerId, UUID businessId, String title, @Nullable UUID badgeId,
            @Nullable UUID missionId, @Nullable UUID challengeId, @Nullable Integer milestone, Instant unlockedAt) {
    }

    // ------------------------------------------------------------------ streaks and dashboards

    public record Streak(UUID customerId, int current, int longest, @Nullable LocalDate lastVisitDate, @Nullable LocalDate startedOn,
            String status) {
    }

    public record StreakPage(List<Streak> items, int page, int size, long totalElements, int totalPages, long activeStreaks) {
    }

    public record MyStreak(boolean enabled, int current, int longest, @Nullable LocalDate lastVisitDate, @Nullable LocalDate startedOn,
            String status, LocalDate today, @Nullable Integer nextMilestone, List<Integer> milestonesReached, List<LocalDate> recentVisitDays,
            int allowedGapDays) {
    }

    public record MyEngagement(UUID businessId, List<MyMission> activeMissions, MyStreak streak, long badgesUnlocked, long badgesTotal,
            List<Achievement> recentAchievements) {
    }

    public record Summary(long activeMissions, long missionsCompleted, long participatingCustomers, long completionsLast30Days,
            long activeStreaks, long badgesUnlocked, long badgesUnlockedLast30Days, long challengesCompleted, long cancelledAfterCompletion,
            List<Achievement> recentActivity) {
    }
}
