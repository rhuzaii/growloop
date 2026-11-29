package com.growloop.engagement.service;

import com.growloop.engagement.api.Dtos.Achievement;
import com.growloop.engagement.api.Dtos.BadgeCondition;
import com.growloop.engagement.api.Dtos.MyBadge;
import com.growloop.engagement.api.Dtos.MyChallenge;
import com.growloop.engagement.api.Dtos.MyEngagement;
import com.growloop.engagement.api.Dtos.MyMission;
import com.growloop.engagement.api.Dtos.MyStreak;
import com.growloop.engagement.api.Dtos.Outcome;
import com.growloop.engagement.api.Dtos.Page;
import com.growloop.engagement.api.Dtos.Progress;
import com.growloop.engagement.domain.Activity.Earning;
import com.growloop.engagement.domain.Activity.Purchase;
import com.growloop.engagement.domain.Badges;
import com.growloop.engagement.domain.Goals;
import com.growloop.engagement.domain.Streaks;
import com.growloop.engagement.service.MissionStore.MissionRow;
import com.growloop.engagement.service.MissionStore.ParticipationRow;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The calling customer's engagement at one café (contracts/engagement/openapi.yaml tag "customer"). Everything shown is
 * derived by the server; the only write a customer can make is joining a JOIN_REQUIRED mission or challenge (E12).
 */
@Service
public class CustomerEngagementService {

    private final JdbcTemplate jdbc;
    private final Access access;
    private final MissionStore store;
    private final MissionService missions;
    private final SettingsService settings;
    private final Evaluator evaluator;
    private final AuditLog audit;

    CustomerEngagementService(JdbcTemplate jdbc, Access access, MissionStore store, MissionService missions, SettingsService settings,
            Evaluator evaluator, AuditLog audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.store = store;
        this.missions = missions;
        this.settings = settings;
        this.evaluator = evaluator;
        this.audit = audit;
    }

    public record Joined<T>(T body, boolean created) {
    }

    // ------------------------------------------------------------------ dashboard

    @Transactional(readOnly = true)
    public MyEngagement dashboard(GrowLoopPrincipal principal, @Nullable UUID selected) {
        UUID businessId = access.customerBusiness(principal, selected);
        UUID customerId = principal.subjectId();
        List<MyMission> active = myMissions(customerId, businessId, "AVAILABLE").stream().filter(m -> m.joined() || m.joinable()).toList();
        List<MyBadge> badges = badges(customerId, businessId);
        List<Achievement> recent = jdbc.query("select * from achievements where customer_id = ? and business_id = ? order by unlocked_at desc, id limit 5",
                BadgeService::achievement, customerId, businessId);
        return new MyEngagement(businessId, active, streak(customerId, businessId), badges.stream().filter(MyBadge::unlocked).count(), badges.size(),
                recent);
    }

    // ------------------------------------------------------------------ missions

    @Transactional(readOnly = true)
    public List<MyMission> missions(GrowLoopPrincipal principal, @Nullable UUID selected, @Nullable String view) {
        UUID businessId = access.customerBusiness(principal, selected);
        return myMissions(principal.subjectId(), businessId, view);
    }

    @Transactional(readOnly = true)
    public MyMission mission(GrowLoopPrincipal principal, UUID missionId) {
        MissionRow m = visibleMission(principal, missionId);
        return myMission(m, principal.subjectId());
    }

    @Transactional
    public Joined<MyMission> join(GrowLoopPrincipal principal, UUID missionId) {
        MissionRow m = visibleMission(principal, missionId);
        UUID customerId = principal.subjectId();
        requireActiveMembership(customerId, m.businessId());
        ParticipationRow existing = store.participation(m.id(), customerId, false);
        if (existing != null) {
            return new Joined<>(myMission(m, customerId), false);
        }
        if (!"JOIN_REQUIRED".equals(m.participation()) || !"ACTIVE".equals(m.status()) || !inWindow(m.startsAt(), m.endsAt())) {
            throw new ApiException(HttpStatus.CONFLICT, "MISSION_NOT_JOINABLE", "Mission not joinable",
                    "AUTO" .equals(m.participation()) ? "This mission needs no joining: your visits count automatically."
                            : "This mission is not open for joining right now.");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        ParticipationRow p = store.start(m, customerId, now, now);
        if (p == null) {
            throw new ApiException(HttpStatus.CONFLICT, "MISSION_FULL", "Mission full", "This mission has reached its participant limit.");
        }
        Map<String, Object> started = new java.util.LinkedHashMap<>();
        started.put("participationId", p.id().toString());
        started.put("missionId", m.id().toString());
        started.put("customerId", customerId.toString());
        started.put("businessId", m.businessId().toString());
        started.put("participation", "JOIN_REQUIRED");
        started.put("startedAt", now.toString());
        evaluator.outbox().append(com.growloop.engagement.config.MessagingConfig.TOPIC, customerId.toString(), "MissionStarted", 1,
                "MissionParticipation", p.id(), m.businessId(), null, started);
        audit.write("CUSTOMER", customerId, m.businessId(), "MISSION_JOINED", "Mission", m.id().toString(), null);
        return new Joined<>(myMission(m, customerId), true);
    }

    // ------------------------------------------------------------------ challenges

    @Transactional(readOnly = true)
    public List<MyChallenge> challenges(GrowLoopPrincipal principal, @Nullable UUID selected) {
        UUID businessId = access.customerBusiness(principal, selected);
        UUID customerId = principal.subjectId();
        List<ChallengeService.Row> rows = jdbc.query("""
                select c.* from challenges c where c.business_id = ? and (c.status = 'ACTIVE'
                  or exists (select 1 from challenge_participations cp where cp.challenge_id = c.id and cp.customer_id = ? and cp.status = 'COMPLETED'))
                order by c.created_at desc""", ChallengeService::row, businessId, customerId);
        return rows.stream().map(c -> myChallenge(c, customerId)).toList();
    }

    @Transactional
    public Joined<MyChallenge> joinChallenge(GrowLoopPrincipal principal, UUID challengeId) {
        if (!principal.isCustomer()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied", "A customer token is required.");
        }
        ChallengeService.Row c = jdbc.query("select * from challenges where id = ? and status in ('ACTIVE', 'ENDED')", ChallengeService::row, challengeId)
                .stream().findFirst().orElseThrow(ChallengeService::notFound);
        access.customerBusiness(principal, c.businessId());
        UUID customerId = principal.subjectId();
        requireActiveMembership(customerId, c.businessId());
        List<UUID> existing = jdbc.queryForList("select id from challenge_participations where challenge_id = ? and customer_id = ?", UUID.class,
                challengeId, customerId);
        if (!existing.isEmpty()) {
            return new Joined<>(myChallenge(c, customerId), false);
        }
        if (!"JOIN_REQUIRED".equals(c.participation()) || !"ACTIVE".equals(c.status()) || !inWindow(c.startsAt(), c.endsAt())) {
            throw new ApiException(HttpStatus.CONFLICT, "CHALLENGE_NOT_JOINABLE", "Challenge not joinable", "This challenge is not open for joining.");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        jdbc.update("""
                insert into challenge_participations (id, challenge_id, customer_id, business_id, joined_at, status, created_at)
                values (?, ?, ?, ?, ?, 'IN_PROGRESS', ?) on conflict (challenge_id, customer_id) do nothing""", UUID.randomUUID(), challengeId, customerId,
                c.businessId(), Timestamp.from(now), Timestamp.from(now));
        // Joining a challenge also joins its JOIN_REQUIRED missions not joined yet (the contract).
        for (UUID missionId : jdbc.queryForList("select mission_id from challenge_missions where challenge_id = ? order by position", UUID.class,
                challengeId)) {
            MissionRow m = store.find(c.businessId(), missionId);
            if (m != null && "JOIN_REQUIRED".equals(m.participation()) && "ACTIVE".equals(m.status()) && store.participation(m.id(), customerId, false) == null
                    && store.start(m, customerId, now, now) == null) {
                throw new ApiException(HttpStatus.CONFLICT, "MISSION_FULL", "Mission full", "A mission of this challenge has reached its participant limit.");
            }
        }
        audit.write("CUSTOMER", customerId, c.businessId(), "CHALLENGE_JOINED", "Challenge", challengeId.toString(), null);
        return new Joined<>(myChallenge(c, customerId), true);
    }

    // ------------------------------------------------------------------ streak, badges, achievements

    @Transactional(readOnly = true)
    public MyStreak streak(GrowLoopPrincipal principal, @Nullable UUID selected) {
        return streak(principal.subjectId(), access.customerBusiness(principal, selected));
    }

    @Transactional(readOnly = true)
    public List<MyBadge> badges(GrowLoopPrincipal principal, @Nullable UUID selected) {
        return badges(principal.subjectId(), access.customerBusiness(principal, selected));
    }

    @Transactional(readOnly = true)
    public Page<Achievement> achievements(GrowLoopPrincipal principal, @Nullable UUID selected, int page, int size) {
        UUID businessId = access.customerBusiness(principal, selected);
        UUID customerId = principal.subjectId();
        Long total = jdbc.queryForObject("select count(*) from achievements where customer_id = ? and business_id = ?", Long.class, customerId, businessId);
        List<Achievement> items = jdbc.query("select * from achievements where customer_id = ? and business_id = ? order by unlocked_at desc, id limit ? offset ?",
                BadgeService::achievement, customerId, businessId, size, (long) page * size);
        return Page.of(items, page, size, total == null ? 0 : total);
    }

    // ------------------------------------------------------------------ helpers

    MyStreak streak(UUID customerId, UUID businessId) {
        SettingsService.Row config = settings.row(businessId);
        LocalDate today = Instant.now().atZone(config.zone()).toLocalDate();
        TreeSet<LocalDate> days = Goals.days(purchases(customerId, businessId).stream()
                .filter(p -> p.amount().compareTo(config.streakMinimum()) >= 0).toList(), config.zone());
        // Evaluated against today, so a streak shows BROKEN as soon as the allowed gap has passed, even without a new event.
        Streaks.State state = Streaks.evaluate(days, config.allowedGapDays(), today);
        List<Map<String, Object>> stored = jdbc.queryForList("select streak_longest from customer_engagement where customer_id = ? and business_id = ?",
                customerId, businessId);
        int longest = Math.max(state.longestRun(), stored.isEmpty() ? 0 : ((Number) stored.getFirst().get("streak_longest")).intValue());
        List<Integer> reached = state.currentRun() == null ? List.of() : jdbc.queryForList("""
                select milestone from streak_milestones where customer_id = ? and business_id = ? and reached_on >= ? order by milestone""", Integer.class,
                customerId, businessId, Date.valueOf(state.currentRun().start()));
        List<LocalDate> recent = days.tailSet(today.minusDays(30)).stream().toList();
        return new MyStreak(config.streakEnabled(), state.current(), longest, state.lastVisit(), state.startedOn(), state.status().name(), today,
                Streaks.nextMilestone(config.milestones(), state.current()), reached, recent, config.allowedGapDays());
    }

    List<MyBadge> badges(UUID customerId, UUID businessId) {
        Badges.Values values = evaluator.valuesIfKnown(customerId, businessId, purchases(customerId, businessId), earnings(customerId, businessId));
        return jdbc.query("""
                select b.*, a.unlocked_at from badges b
                left join achievements a on a.badge_id = b.id and a.customer_id = ? and a.kind = 'BADGE_UNLOCKED'
                where b.business_id = ? and (b.status = 'ACTIVE' or a.id is not null) order by (a.id is null), b.created_at""", (rs, i) -> {
                    Timestamp at = rs.getTimestamp("unlocked_at");
                    String metric = rs.getString("metric");
                    int threshold = rs.getInt("threshold");
                    return new MyBadge(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("description"), rs.getString("category"),
                            rs.getString("icon"), new BadgeCondition(metric, threshold), at != null, at == null ? null : at.toInstant(),
                            Math.min(threshold, values.of(Badges.Metric.valueOf(metric))));
                }, customerId, businessId);
    }

    private List<MyMission> myMissions(UUID customerId, UUID businessId, @Nullable String view) {
        List<MissionRow> rows = jdbc.query("""
                select m.* from missions m where m.business_id = ? and (m.status in ('ACTIVE', 'PAUSED')
                  or exists (select 1 from mission_participations mp where mp.mission_id = m.id and mp.customer_id = ? and mp.status = 'COMPLETED'))
                order by m.created_at desc""", store::mission, businessId, customerId);
        List<MyMission> out = new ArrayList<>();
        for (MissionRow m : rows) {
            MyMission mm = myMission(m, customerId);
            boolean completed = "COMPLETED".equals(mm.status());
            boolean available = !completed && ("ACTIVE".equals(m.status()) || "PAUSED".equals(m.status())) && (m.endsAt() == null
                    || m.endsAt().isAfter(Instant.now()));
            if (view == null ? completed || available : "COMPLETED".equals(view) ? completed : available) {
                out.add(mm);
            }
        }
        return out;
    }

    MyMission myMission(MissionRow m, UUID customerId) {
        ParticipationRow p = store.participation(m.id(), customerId, false);
        boolean auto = "AUTO".equals(m.participation());
        Progress progress;
        if (p != null) {
            progress = missions.progress(p.progressJson(), p.percent());
        } else {
            List<com.growloop.engagement.api.Dtos.GoalProgress> zero = m.goals().stream()
                    .map(g -> new com.growloop.engagement.api.Dtos.GoalProgress(g.metric().name(), g.target(), 0)).toList();
            progress = new Progress(zero, 0);
        }
        String status = p == null ? (auto ? "IN_PROGRESS" : "NOT_JOINED") : p.status();
        boolean joinable = p == null && !auto && "ACTIVE".equals(m.status()) && inWindow(m.startsAt(), m.endsAt()) && !full(m);
        String outcome = p == null || p.completionId() == null ? "NONE" : jdbc.queryForList("select status from outcomes where completion_id = ?",
                String.class, p.completionId()).stream().findFirst().orElse("NONE");
        return new MyMission(m.id(), m.businessId(), m.name(), m.description(), m.category(), m.type(), MissionService.goals(m.goals()),
                m.minimumAmount().setScale(2).toPlainString(), m.startsAt(), m.endsAt(), m.participation(), new Outcome(m.outcomeKind(), m.outcomeAmount()),
                m.status(), auto || p != null, joinable, status, progress, p == null ? null : p.joinedAt(), p == null ? null : p.completedAt(), outcome);
    }

    private MyChallenge myChallenge(ChallengeService.Row c, UUID customerId) {
        List<MyMission> ms = new ArrayList<>();
        for (UUID missionId : jdbc.queryForList("select mission_id from challenge_missions where challenge_id = ? order by position", UUID.class, c.id())) {
            MissionRow m = store.find(c.businessId(), missionId);
            if (m != null) {
                ms.add(myMission(m, customerId));
            }
        }
        int done = (int) ms.stream().filter(m -> m.completedAt() != null && !m.completedAt().isBefore(c.startsAt())
                && (c.endsAt() == null || m.completedAt().isBefore(c.endsAt()))).count();
        List<Map<String, Object>> rows = jdbc.queryForList("select status, completed_at, completion_id from challenge_participations where challenge_id = ? and customer_id = ?",
                c.id(), customerId);
        boolean auto = "AUTO".equals(c.participation());
        boolean joined = auto || !rows.isEmpty();
        String status = !rows.isEmpty() && "COMPLETED".equals(rows.getFirst().get("status")) ? "COMPLETED" : joined ? "IN_PROGRESS" : "NOT_JOINED";
        Timestamp completedAt = rows.isEmpty() ? null : (Timestamp) rows.getFirst().get("completed_at");
        UUID completionId = rows.isEmpty() ? null : (UUID) rows.getFirst().get("completion_id");
        String outcome = completionId == null ? "NONE" : jdbc.queryForList("select status from outcomes where completion_id = ?", String.class, completionId)
                .stream().findFirst().orElse("NONE");
        return new MyChallenge(c.id(), c.businessId(), c.name(), c.description(), c.startsAt(), c.endsAt(), c.participation(),
                new Outcome(c.outcomeKind(), c.outcomeAmount()), joined, !joined && "ACTIVE".equals(c.status()) && inWindow(c.startsAt(), c.endsAt()), status,
                ms, done, ms.size(), completedAt == null ? null : completedAt.toInstant(), outcome);
    }

    private MissionRow visibleMission(GrowLoopPrincipal principal, UUID missionId) {
        if (!principal.isCustomer()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied", "A customer token is required.");
        }
        MissionRow m = store.findAny(missionId);
        if (m == null || !("ACTIVE".equals(m.status()) || "PAUSED".equals(m.status()) || completedBy(m.id(), principal.subjectId()))) {
            throw MissionService.notFound();
        }
        access.customerBusiness(principal, m.businessId());
        return m;
    }

    private boolean completedBy(UUID missionId, UUID customerId) {
        ParticipationRow p = store.participation(missionId, customerId, false);
        return p != null && "COMPLETED".equals(p.status());
    }

    private boolean full(MissionRow m) {
        if (m.maxParticipants() == null) {
            return false;
        }
        Long n = jdbc.queryForObject("select count(*) from mission_participations where mission_id = ?", Long.class, m.id());
        return n != null && n >= m.maxParticipants();
    }

    private void requireActiveMembership(UUID customerId, UUID businessId) {
        List<String> status = jdbc.queryForList("select status from customer_business_links where customer_id = ? and business_id = ?", String.class,
                customerId, businessId);
        if (status.isEmpty()) {
            throw Access.linkPending();
        }
        if (!"ACTIVE".equals(status.getFirst())) {
            throw new ApiException(HttpStatus.CONFLICT, "CUSTOMER_MEMBERSHIP_NOT_ACTIVE", "Membership not active", "Your membership at this café is not active.");
        }
    }

    private static boolean inWindow(Instant from, @Nullable Instant until) {
        Instant now = Instant.now();
        return !now.isBefore(from) && (until == null || now.isBefore(until));
    }

    private List<Purchase> purchases(UUID customerId, UUID businessId) {
        return jdbc.query("select purchase_id, purchased_at, amount from visit_purchases where customer_id = ? and business_id = ? and known and not cancelled",
                (rs, i) -> new Purchase(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getBigDecimal(3)), customerId, businessId);
    }

    private List<Earning> earnings(UUID customerId, UUID businessId) {
        return jdbc.query("select ledger_entry_id, purchase_id, delta from loyalty_earnings where customer_id = ? and business_id = ?",
                (rs, i) -> new Earning(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3)), customerId, businessId);
    }
}
