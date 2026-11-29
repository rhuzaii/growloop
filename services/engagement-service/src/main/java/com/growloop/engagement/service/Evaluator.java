package com.growloop.engagement.service;

import com.growloop.engagement.config.MessagingConfig;
import com.growloop.engagement.domain.Activity.Earning;
import com.growloop.engagement.domain.Activity.Purchase;
import com.growloop.engagement.domain.Badges;
import com.growloop.engagement.domain.Goals;
import com.growloop.engagement.domain.Goals.GoalProgress;
import com.growloop.engagement.domain.Streaks;
import com.growloop.platform.messaging.OutboxWriter;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Re-evaluates one customer at one business from the stored facts (contracts/engagement/README.md §2; E4–E10). It runs in
 * the caller's transaction with the customer's engagement row locked, so concurrent events for one customer serialize.
 * Progress is recomputed, never incremented; completions, milestones and badge unlocks are written once (unique keys) and
 * never revoked.
 */
@Component
public class Evaluator {

    private static final Logger log = LoggerFactory.getLogger(Evaluator.class);

    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;
    private final SettingsService settings;
    private final MissionStore missions;
    private final EngagementMetrics metrics;
    private final JsonMapper json;

    Evaluator(JdbcTemplate jdbc, OutboxWriter outbox, SettingsService settings, MissionStore missions, EngagementMetrics metrics, JsonMapper json) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.settings = settings;
        this.missions = missions;
        this.metrics = metrics;
        this.json = json;
    }

    /** What changed, for logs and metrics. */
    public record Result(int progressChanged, int missionsCompleted, int challengesCompleted, boolean streakChanged, int milestones, int badges) {
        public String outcome() {
            List<String> parts = new ArrayList<>();
            if (missionsCompleted > 0) {
                parts.add("COMPLETED_" + missionsCompleted);
            }
            if (challengesCompleted > 0) {
                parts.add("CHALLENGES_" + challengesCompleted);
            }
            if (badges > 0) {
                parts.add("BADGES_" + badges);
            }
            if (milestones > 0) {
                parts.add("MILESTONES_" + milestones);
            }
            if (parts.isEmpty()) {
                return progressChanged > 0 || streakChanged ? "PROGRESS" : "NO_CHANGE";
            }
            return String.join("+", parts);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Result evaluate(UUID customerId, UUID businessId, String sourceType, @Nullable UUID sourceId) {
        jdbc.update("""
                insert into customer_engagement (customer_id, business_id, updated_at) values (?, ?, now())
                on conflict (customer_id, business_id) do nothing""", customerId, businessId);
        jdbc.queryForList("select customer_id from customer_engagement where customer_id = ? and business_id = ? for update", UUID.class,
                customerId, businessId);
        SettingsService.Row config = settings.row(businessId);
        List<Purchase> purchases = jdbc.query("""
                select purchase_id, purchased_at, amount from visit_purchases
                where customer_id = ? and business_id = ? and known and not cancelled order by purchased_at""",
                (rs, i) -> new Purchase(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getBigDecimal(3)), customerId, businessId);
        List<Earning> earnings = jdbc.query("select ledger_entry_id, purchase_id, delta from loyalty_earnings where customer_id = ? and business_id = ?",
                (rs, i) -> new Earning(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3)), customerId, businessId);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        int changed = 0;
        int completed = 0;
        for (MissionStore.MissionRow m : missions.open(businessId)) {
            int[] r = evaluateMission(m, customerId, config, purchases, earnings, sourceType, sourceId, now);
            changed += r[0];
            completed += r[1];
        }
        int challenges = evaluateChallenges(customerId, businessId, now);
        int[] streak = evaluateStreak(customerId, businessId, config, purchases, sourceType, sourceId, now);
        int badges = evaluateBadges(customerId, businessId, purchases, earnings, sourceType, sourceId, now);
        Result result = new Result(changed, completed, challenges, streak[0] == 1, streak[1], badges);
        if (!"NO_CHANGE".equals(result.outcome())) {
            log.info("Engagement evaluated customerId={} businessId={} source={} outcome={}", customerId, businessId, sourceType, result.outcome());
        }
        return result;
    }

    // ------------------------------------------------------------------ missions (E3, E5)

    private int[] evaluateMission(MissionStore.MissionRow m, UUID customerId, SettingsService.Row config, List<Purchase> purchases,
            List<Earning> earnings, String sourceType, @Nullable UUID sourceId, Instant now) {
        MissionStore.ParticipationRow p = missions.participation(m.id(), customerId, true);
        if (p != null && "COMPLETED".equals(p.status())) {
            return new int[] {0, 0};
        }
        if (p == null && "JOIN_REQUIRED".equals(m.participation())) {
            return new int[] {0, 0};
        }
        Instant from = p != null && p.joinedAt() != null && p.joinedAt().isAfter(m.startsAt()) ? p.joinedAt() : m.startsAt();
        List<GoalProgress> progress = Goals.evaluate(m.goals(), new Goals.Scope(from, m.endsAt(), m.minimumAmount(), config.zone()), purchases,
                earnings);
        int percent = Goals.percent(progress);
        if (p == null) {
            if (progress.stream().noneMatch(g -> g.current() > 0)) {
                return new int[] {0, 0};
            }
            p = missions.startAuto(m, customerId, now);
            if (p == null) {
                return new int[] {0, 0}; // the mission is full (E5)
            }
            Map<String, Object> started = base(p.id(), m.id(), customerId, m.businessId());
            started.put("participation", "AUTO");
            started.put("startedAt", now.toString());
            outbox.append(MessagingConfig.TOPIC, customerId.toString(), "MissionStarted", 1, "MissionParticipation", p.id(), m.businessId(), null, started);
        }
        int changed = 0;
        String progressJson = json.writeValueAsString(progress);
        if (!Objects.equals(json.readTree(progressJson), json.readTree(p.progressJson()))) {
            jdbc.update("""
                    update mission_participations set progress = cast(? as jsonb), percent = ?, last_progress_at = ?, last_source_type = ?,
                        last_source_id = ? where id = ? and status = 'IN_PROGRESS'""", progressJson, percent, Timestamp.from(now), sourceType, sourceId,
                    p.id());
            Map<String, Object> payload = base(p.id(), m.id(), customerId, m.businessId());
            payload.put("goals", progress);
            payload.put("percent", percent);
            payload.put("sourceType", sourceType);
            payload.put("sourceId", sourceId == null ? null : sourceId.toString());
            payload.put("updatedAt", now.toString());
            outbox.append(MessagingConfig.TOPIC, customerId.toString(), "MissionProgressUpdated", 1, "MissionParticipation", p.id(), m.businessId(),
                    null, payload);
            changed = 1;
        }
        if (Goals.complete(progress) && "ACTIVE".equals(m.status()) && (m.endsAt() == null || !now.isAfter(m.endsAt().plus(java.time.Duration.ofHours(24))))) {
            complete(m, p, customerId, progress, sourceType, sourceId, now);
            return new int[] {changed, 1};
        }
        return new int[] {changed, 0};
    }

    private void complete(MissionStore.MissionRow m, MissionStore.ParticipationRow p, UUID customerId, List<GoalProgress> progress, String sourceType,
            @Nullable UUID sourceId, Instant now) {
        UUID completionId = UUID.randomUUID();
        int updated = jdbc.update("""
                update mission_participations set status = 'COMPLETED', completion_id = ?, completed_at = ? where id = ? and status = 'IN_PROGRESS'""",
                completionId, Timestamp.from(now), p.id());
        if (updated != 1) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("completionId", completionId.toString());
        payload.put("participationId", p.id().toString());
        payload.put("missionId", m.id().toString());
        payload.put("customerId", customerId.toString());
        payload.put("businessId", m.businessId().toString());
        payload.put("goals", progress);
        payload.put("outcomeKind", m.outcomeKind());
        payload.put("outcomeAmount", m.outcomeAmount());
        payload.put("loyaltyType", m.outcomeLoyaltyType());
        payload.put("sourceType", sourceType);
        payload.put("sourceId", sourceId == null ? null : sourceId.toString());
        payload.put("completedAt", now.toString());
        outbox.append(MessagingConfig.TOPIC, customerId.toString(), "MissionCompleted", 1, "MissionParticipation", p.id(), m.businessId(), null, payload);
        achievement(customerId, m.businessId(), "MISSION_COMPLETED", m.name(), null, m.id(), null, null, sourceType, sourceId,
                "mission:" + m.id() + ":" + customerId, now);
        outcome(completionId, "MISSION", m.id(), customerId, m.businessId(), m.outcomeKind(), m.outcomeAmount(), m.outcomeLoyaltyType(),
                "Mission completed: " + m.name(), now);
        metrics.missionCompleted();
        log.info("Mission completed missionId={} customerId={} completionId={}", m.id(), customerId, completionId);
    }

    // ------------------------------------------------------------------ challenges (G13)

    private int evaluateChallenges(UUID customerId, UUID businessId, Instant now) {
        int completed = 0;
        List<Map<String, Object>> active = jdbc.queryForList("""
                select id, name, starts_at, ends_at, participation, outcome_kind, outcome_amount, outcome_loyalty_type from challenges
                where business_id = ? and status = 'ACTIVE'""", businessId);
        for (Map<String, Object> c : active) {
            UUID challengeId = (UUID) c.get("id");
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "select id, status, joined_at from challenge_participations where challenge_id = ? and customer_id = ? for update", challengeId,
                    customerId);
            if (!rows.isEmpty() && "COMPLETED".equals(rows.getFirst().get("status"))) {
                continue;
            }
            if (rows.isEmpty() && "JOIN_REQUIRED".equals(c.get("participation"))) {
                continue;
            }
            Instant start = ((Timestamp) c.get("starts_at")).toInstant();
            Timestamp endTs = (Timestamp) c.get("ends_at");
            Long total = jdbc.queryForObject("select count(*) from challenge_missions where challenge_id = ?", Long.class, challengeId);
            Long done = jdbc.queryForObject("""
                    select count(*) from challenge_missions cm join mission_participations mp on mp.mission_id = cm.mission_id
                    where cm.challenge_id = ? and mp.customer_id = ? and mp.status = 'COMPLETED' and mp.completed_at >= ?
                      and (cast(? as timestamptz) is null or mp.completed_at < ?)""", Long.class, challengeId, customerId, Timestamp.from(start), endTs,
                    endTs);
            long doneCount = done == null ? 0 : done;
            if (doneCount == 0) {
                continue;
            }
            UUID participationId;
            if (rows.isEmpty()) {
                participationId = UUID.randomUUID();
                jdbc.update("""
                        insert into challenge_participations (id, challenge_id, customer_id, business_id, status, created_at)
                        values (?, ?, ?, ?, 'IN_PROGRESS', now()) on conflict (challenge_id, customer_id) do nothing""", participationId, challengeId,
                        customerId, businessId);
            } else {
                participationId = (UUID) rows.getFirst().get("id");
            }
            if (total != null && doneCount >= total) {
                UUID completionId = UUID.randomUUID();
                int updated = jdbc.update("""
                        update challenge_participations set status = 'COMPLETED', completion_id = ?, completed_at = ?
                        where challenge_id = ? and customer_id = ? and status = 'IN_PROGRESS'""", completionId, Timestamp.from(now), challengeId, customerId);
                if (updated != 1) {
                    continue;
                }
                List<String> missionIds = jdbc.queryForList("select mission_id::text from challenge_missions where challenge_id = ? order by position",
                        String.class, challengeId);
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("completionId", completionId.toString());
                payload.put("challengeId", challengeId.toString());
                payload.put("customerId", customerId.toString());
                payload.put("businessId", businessId.toString());
                payload.put("missionIds", missionIds);
                payload.put("outcomeKind", c.get("outcome_kind"));
                payload.put("outcomeAmount", c.get("outcome_amount"));
                payload.put("loyaltyType", c.get("outcome_loyalty_type"));
                payload.put("completedAt", now.toString());
                outbox.append(MessagingConfig.TOPIC, customerId.toString(), "ChallengeCompleted", 1, "ChallengeParticipation", participationId, businessId,
                        null, payload);
                achievement(customerId, businessId, "CHALLENGE_COMPLETED", (String) c.get("name"), null, null, challengeId, null, "PURCHASE", null,
                        "challenge:" + challengeId + ":" + customerId, now);
                outcome(completionId, "CHALLENGE", challengeId, customerId, businessId, (String) c.get("outcome_kind"), (Integer) c.get("outcome_amount"),
                        (String) c.get("outcome_loyalty_type"), "Challenge completed: " + c.get("name"), now);
                metrics.challengeCompleted();
                completed++;
            }
        }
        return completed;
    }

    // ------------------------------------------------------------------ streak (E8)

    private int[] evaluateStreak(UUID customerId, UUID businessId, SettingsService.Row config, List<Purchase> purchases, String sourceType,
            @Nullable UUID sourceId, Instant now) {
        if (!config.streakEnabled()) {
            return new int[] {0, 0};
        }
        TreeSet<LocalDate> days = Goals.days(purchases.stream().filter(p -> p.amount().compareTo(config.streakMinimum()) >= 0).toList(), config.zone());
        LocalDate today = now.atZone(config.zone()).toLocalDate();
        Streaks.State state = Streaks.evaluate(days, config.allowedGapDays(), today);
        Map<String, Object> stored = jdbc.queryForMap(
                "select streak_current, streak_longest, last_visit_date, streak_started, streak_status from customer_engagement where customer_id = ? and business_id = ?",
                customerId, businessId);
        int longest = Math.max(((Number) stored.get("streak_longest")).intValue(), state.longestRun()); // never reduced (E8)
        LocalDate storedLast = stored.get("last_visit_date") == null ? null : ((Date) stored.get("last_visit_date")).toLocalDate();
        LocalDate storedStart = stored.get("streak_started") == null ? null : ((Date) stored.get("streak_started")).toLocalDate();
        boolean changed = ((Number) stored.get("streak_current")).intValue() != state.current() || ((Number) stored.get("streak_longest")).intValue() != longest
                || !Objects.equals(storedLast, state.lastVisit()) || !Objects.equals(storedStart, state.startedOn())
                || !state.status().name().equals(stored.get("streak_status"));
        if (changed) {
            jdbc.update("""
                    update customer_engagement set streak_current = ?, streak_longest = ?, last_visit_date = ?, streak_started = ?, streak_status = ?,
                        updated_at = now() where customer_id = ? and business_id = ?""", state.current(), longest,
                    state.lastVisit() == null ? null : Date.valueOf(state.lastVisit()), state.startedOn() == null ? null : Date.valueOf(state.startedOn()),
                    state.status().name(), customerId, businessId);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("customerId", customerId.toString());
            payload.put("businessId", businessId.toString());
            payload.put("current", state.current());
            payload.put("longest", longest);
            payload.put("lastVisitDate", state.lastVisit() == null ? null : state.lastVisit().toString());
            payload.put("startedOn", state.startedOn() == null ? null : state.startedOn().toString());
            payload.put("status", state.status().name());
            payload.put("timeZone", config.zone().getId());
            payload.put("sourceType", sourceType);
            payload.put("sourceId", sourceId == null ? null : sourceId.toString());
            payload.put("updatedAt", now.toString());
            outbox.append(MessagingConfig.TOPIC, customerId.toString(), "StreakUpdated", 1, "Streak",
                    UUID.nameUUIDFromBytes((customerId + ":" + businessId).getBytes()), businessId, null, payload);
            metrics.streakUpdate();
        }
        int reached = 0;
        Streaks.Run run = state.currentRun();
        if (run != null) {
            List<LocalDate> runDays = days.subSet(run.start(), true, run.end(), true).stream().toList();
            for (int milestone : config.milestones()) {
                if (milestone > run.length()) {
                    continue;
                }
                // Once per streak: skip if this milestone was already reached during this run (also after a cancellation split it).
                Boolean already = jdbc.queryForObject("""
                        select exists (select 1 from streak_milestones where customer_id = ? and business_id = ? and milestone = ? and reached_on >= ?)""",
                        Boolean.class, customerId, businessId, milestone, Date.valueOf(run.start()));
                if (Boolean.TRUE.equals(already)) {
                    continue;
                }
                LocalDate reachedOn = runDays.get(milestone - 1);
                UUID milestoneId = UUID.randomUUID();
                int inserted = jdbc.update("""
                        insert into streak_milestones (id, customer_id, business_id, milestone, run_started_on, reached_on, reached_at)
                        values (?, ?, ?, ?, ?, ?, ?) on conflict do nothing""", milestoneId, customerId, businessId, milestone, Date.valueOf(run.start()),
                        Date.valueOf(reachedOn), Timestamp.from(now));
                if (inserted == 0) {
                    continue;
                }
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("milestoneId", milestoneId.toString());
                payload.put("customerId", customerId.toString());
                payload.put("businessId", businessId.toString());
                payload.put("milestone", milestone);
                payload.put("streakStartedOn", run.start().toString());
                payload.put("reachedOn", reachedOn.toString());
                payload.put("reachedAt", now.toString());
                outbox.append(MessagingConfig.TOPIC, customerId.toString(), "StreakMilestoneReached", 1, "Streak",
                        UUID.nameUUIDFromBytes((customerId + ":" + businessId).getBytes()), businessId, null, payload);
                achievement(customerId, businessId, "STREAK_MILESTONE", milestone + "-day streak", null, null, null, milestone, sourceType, sourceId,
                        "milestone:" + milestoneId, now);
                reached++;
            }
        }
        return new int[] {changed ? 1 : 0, reached};
    }

    // ------------------------------------------------------------------ badges (E9)

    private int evaluateBadges(UUID customerId, UUID businessId, List<Purchase> purchases, List<Earning> earnings, String sourceType,
            @Nullable UUID sourceId, Instant now) {
        List<Map<String, Object>> candidates = jdbc.queryForList("""
                select b.id, b.name, b.metric, b.threshold from badges b
                where b.business_id = ? and b.status = 'ACTIVE'
                  and not exists (select 1 from achievements a where a.badge_id = b.id and a.customer_id = ? and a.kind = 'BADGE_UNLOCKED')""",
                businessId, customerId);
        if (candidates.isEmpty()) {
            return 0;
        }
        Badges.Values values = values(customerId, businessId, purchases, earnings);
        int unlocked = 0;
        for (Map<String, Object> b : candidates) {
            Badges.Metric metric = Badges.Metric.valueOf((String) b.get("metric"));
            int threshold = ((Number) b.get("threshold")).intValue();
            if (!Badges.qualifies(metric, threshold, values)) {
                continue;
            }
            UUID badgeId = (UUID) b.get("id");
            UUID achievementId = achievement(customerId, businessId, "BADGE_UNLOCKED", (String) b.get("name"), badgeId, null, null, null, sourceType,
                    sourceId, "badge:" + badgeId + ":" + customerId, now);
            if (achievementId == null) {
                continue;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("achievementId", achievementId.toString());
            payload.put("badgeId", badgeId.toString());
            payload.put("customerId", customerId.toString());
            payload.put("businessId", businessId.toString());
            payload.put("metric", metric.name());
            payload.put("threshold", threshold);
            payload.put("value", values.of(metric));
            payload.put("missionId", null);
            payload.put("challengeId", null);
            payload.put("sourceType", sourceType);
            payload.put("sourceId", sourceId == null ? null : sourceId.toString());
            payload.put("unlockedAt", now.toString());
            outbox.append(MessagingConfig.TOPIC, customerId.toString(), "BadgeUnlocked", 1, "Badge", badgeId, businessId, null, payload);
            metrics.badgeUnlocked();
            unlocked++;
        }
        return unlocked;
    }

    public OutboxWriter outbox() {
        return outbox;
    }

    /** Like {@link #values} for read views: a customer without an engagement row yet has a longest streak of 0. */
    public Badges.Values valuesIfKnown(UUID customerId, UUID businessId, List<Purchase> purchases, List<Earning> earnings) {
        return values(customerId, businessId, purchases, earnings);
    }

    /** Lifetime values at one business (E9): any non-cancelled purchase counts as activity for badges. */
    public Badges.Values values(UUID customerId, UUID businessId, List<Purchase> purchases, List<Earning> earnings) {
        List<Long> longestRows = jdbc.queryForList("select streak_longest::bigint from customer_engagement where customer_id = ? and business_id = ?",
                Long.class, customerId, businessId);
        Long missionsDone = jdbc.queryForObject("""
                select count(*) from mission_participations where customer_id = ? and business_id = ? and status = 'COMPLETED'""", Long.class,
                customerId, businessId);
        SettingsService.Row config = settings.row(businessId);
        long visits = Goals.days(purchases, config.zone()).size();
        long earned = Math.max(0, earnings.stream().filter(e -> purchases.stream().anyMatch(p -> p.purchaseId().equals(e.purchaseId())))
                .mapToLong(Earning::delta).sum());
        return new Badges.Values(visits, purchases.size(), longestRows.isEmpty() ? 0 : longestRows.getFirst(), missionsDone == null ? 0 : missionsDone,
                earned);
    }

    // ------------------------------------------------------------------ helpers

    /** Appends an achievement once (unique source key); returns its ID, or null if it already existed. */
    private @Nullable UUID achievement(UUID customerId, UUID businessId, String kind, String title, @Nullable UUID badgeId, @Nullable UUID missionId,
            @Nullable UUID challengeId, @Nullable Integer milestone, String sourceType, @Nullable UUID sourceId, String sourceKey, Instant now) {
        UUID id = UUID.randomUUID();
        int inserted = jdbc.update("""
                insert into achievements (id, customer_id, business_id, kind, title, badge_id, mission_id, challenge_id, milestone, source_type,
                    source_id, source_key, unlocked_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) on conflict do nothing""", id, customerId, businessId, kind,
                title.length() > 80 ? title.substring(0, 80) : title, badgeId, missionId, challengeId, milestone, sourceType, sourceId, sourceKey,
                Timestamp.from(now));
        return inserted == 1 ? id : null;
    }

    private void outcome(UUID completionId, String kind, UUID refId, UUID customerId, UUID businessId, String outcomeKind, @Nullable Integer amount,
            @Nullable String loyaltyType, String reason, Instant now) {
        if (!"LOYALTY_BONUS".equals(outcomeKind) || amount == null || loyaltyType == null) {
            return;
        }
        jdbc.update("""
                insert into outcomes (completion_id, kind, ref_id, customer_id, business_id, loyalty_type, amount, reason, status, next_attempt_at, created_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?)""", completionId, kind, refId, customerId, businessId, loyaltyType, amount,
                reason.length() > 200 ? reason.substring(0, 200) : reason, Timestamp.from(now), Timestamp.from(now));
    }

    private static Map<String, Object> base(UUID participationId, UUID missionId, UUID customerId, UUID businessId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("participationId", participationId.toString());
        m.put("missionId", missionId.toString());
        m.put("customerId", customerId.toString());
        m.put("businessId", businessId.toString());
        return m;
    }
}
