package com.growloop.engagement.service;

import com.growloop.engagement.api.Dtos.Goal;
import com.growloop.engagement.api.Dtos.GoalProgress;
import com.growloop.engagement.api.Dtos.Mission;
import com.growloop.engagement.api.Dtos.MissionRequest;
import com.growloop.engagement.api.Dtos.Outcome;
import com.growloop.engagement.api.Dtos.Page;
import com.growloop.engagement.api.Dtos.Participant;
import com.growloop.engagement.api.Dtos.Progress;
import com.growloop.engagement.domain.Goals;
import com.growloop.engagement.service.MissionStore.MissionRow;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Mission management (contracts/engagement/openapi.yaml tag "missions"; E3, E5, E6). Goals and counting rules are locked
 * once a mission has been activated (also by a database trigger). Missions are never deleted; history is kept.
 */
@Service
public class MissionService {

    private final JdbcTemplate jdbc;
    private final MissionStore store;
    private final Access access;
    private final AuditLog audit;
    private final LoyaltyClient loyalty;
    private final JsonMapper json;

    MissionService(JdbcTemplate jdbc, MissionStore store, Access access, AuditLog audit, LoyaltyClient loyalty, JsonMapper json) {
        this.jdbc = jdbc;
        this.store = store;
        this.access = access;
        this.audit = audit;
        this.loyalty = loyalty;
        this.json = json;
    }

    @Transactional
    public Mission create(GrowLoopPrincipal principal, MissionRequest r) {
        UUID businessId = access.manager(principal);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into missions (id, business_id, name, description, category, type, goals, minimum_amount, starts_at, ends_at, participation,
                    max_participants, outcome_kind, outcome_amount, status, created_by, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?, ?, ?, ?, ?, 'DRAFT', ?, now(), now())""", id, businessId, r.name().trim(),
                blank(r.description()), blank(r.category()), r.type(), goalsJson(r.goals()), new BigDecimal(r.minimumPurchaseAmount()),
                Timestamp.from(r.startsAt()), ts(r.endsAt()), r.participation(), r.maxParticipants(), r.outcome().kind(), r.outcome().amount(),
                principal.subjectId());
        audit.staff(principal, businessId, "MISSION_CREATED", "Mission", id, r.name());
        return view(Objects.requireNonNull(store.find(businessId, id)));
    }

    @Transactional
    public Mission update(GrowLoopPrincipal principal, UUID missionId, MissionRequest r, @Nullable String ifMatch) {
        UUID businessId = access.manager(principal);
        requireIfMatch(ifMatch);
        MissionRow m = lock(businessId, missionId);
        if (!m.etag().equals(ifMatch.trim())) {
            throw preconditionFailed();
        }
        if ("ENDED".equals(m.status()) || "ARCHIVED".equals(m.status())) {
            throw invalidState("An ended or archived mission cannot be edited.");
        }
        if (m.everActivated()) {
            boolean goalsChanged = !m.type().equals(r.type()) || !json.readTree(store.goalsJson(m.goals())).equals(json.readTree(goalsJson(r.goals())))
                    || m.minimumAmount().compareTo(new BigDecimal(r.minimumPurchaseAmount())) != 0 || !sameStoredInstant(m.startsAt(), r.startsAt())
                    || !m.participation().equals(r.participation()) || !m.outcomeKind().equals(r.outcome().kind())
                    || !Objects.equals(m.outcomeAmount(), r.outcome().amount());
            if (goalsChanged) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "MISSION_GOAL_LOCKED", "Goals locked",
                        "After activation only the name, description, category, end date and participant limit can change.");
            }
            if (r.endsAt() != null && r.endsAt().isBefore(Instant.now())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CONFIGURATION_INVALID", "Invalid end date",
                        "The end date cannot be in the past.");
            }
            Long participants = jdbc.queryForObject("select count(*) from mission_participations where mission_id = ?", Long.class, missionId);
            if (r.maxParticipants() != null && participants != null && r.maxParticipants() < participants) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CONFIGURATION_INVALID", "Limit too low",
                        "The participant limit cannot be below the current " + participants + " participants.");
            }
            jdbc.update("""
                    update missions set name = ?, description = ?, category = ?, ends_at = ?, max_participants = ?, etag_version = etag_version + 1,
                        updated_at = now() where id = ?""", r.name().trim(), blank(r.description()), blank(r.category()), ts(r.endsAt()),
                    r.maxParticipants(), missionId);
        } else {
            jdbc.update("""
                    update missions set name = ?, description = ?, category = ?, type = ?, goals = cast(? as jsonb), minimum_amount = ?, starts_at = ?,
                        ends_at = ?, participation = ?, max_participants = ?, outcome_kind = ?, outcome_amount = ?, etag_version = etag_version + 1,
                        updated_at = now() where id = ?""", r.name().trim(), blank(r.description()), blank(r.category()), r.type(),
                    goalsJson(r.goals()), new BigDecimal(r.minimumPurchaseAmount()), Timestamp.from(r.startsAt()), ts(r.endsAt()), r.participation(),
                    r.maxParticipants(), r.outcome().kind(), r.outcome().amount(), missionId);
        }
        audit.staff(principal, businessId, "MISSION_CHANGED", "Mission", missionId, r.name());
        return view(Objects.requireNonNull(store.find(businessId, missionId)));
    }

    /** activate | pause | end | archive; a repeated request for the current state answers unchanged. */
    @Transactional
    public Mission changeStatus(GrowLoopPrincipal principal, UUID missionId, String action) {
        UUID businessId = access.manager(principal);
        MissionRow m = lock(businessId, missionId);
        String target = switch (action) {
            case "activate" -> "ACTIVE";
            case "pause" -> "PAUSED";
            case "end" -> "ENDED";
            case "archive" -> "ARCHIVED";
            default -> throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", "Unknown action.");
        };
        if (target.equals(m.status())) {
            return view(m);
        }
        boolean allowed = switch (target) {
            case "ACTIVE" -> "DRAFT".equals(m.status()) || "PAUSED".equals(m.status());
            case "PAUSED" -> "ACTIVE".equals(m.status());
            case "ENDED" -> "ACTIVE".equals(m.status()) || "PAUSED".equals(m.status());
            default -> "DRAFT".equals(m.status()) || "ENDED".equals(m.status());
        };
        if (!allowed) {
            throw invalidState("A " + m.status() + " mission cannot be moved to " + target + ".");
        }
        String loyaltyType = m.outcomeLoyaltyType();
        if ("ACTIVE".equals(target) && "DRAFT".equals(m.status())) {
            if (m.endsAt() != null && !m.endsAt().isAfter(Instant.now())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CONFIGURATION_INVALID", "Mission cannot be activated",
                        "The end date is in the past; set a later end date first.");
            }
            if ("LOYALTY_BONUS".equals(m.outcomeKind())) {
                loyaltyType = programType(businessId);
            }
        }
        jdbc.update("""
                update missions set status = ?, ever_activated = ever_activated or ? = 'ACTIVE', outcome_loyalty_type = ?, etag_version = etag_version + 1,
                    updated_at = now() where id = ?""", target, target, loyaltyType, missionId);
        if ("ACTIVE".equals(target) && "PAUSED".equals(m.status())) {
            SettingsService.requestReevaluation(jdbc, businessId, "RESUME"); // participants who meet the goal complete now (E5)
        }
        audit.staff(principal, businessId, "MISSION_" + target, "Mission", missionId, null);
        return view(Objects.requireNonNull(store.find(businessId, missionId)));
    }

    @Transactional(readOnly = true)
    public Page<Mission> list(GrowLoopPrincipal principal, @Nullable String status, int page, int size) {
        UUID businessId = access.businessUser(principal);
        String filter = status == null ? "" : " and status = ?";
        List<Object> args = new ArrayList<>(List.of(businessId));
        if (status != null) {
            args.add(status);
        }
        Long total = jdbc.queryForObject("select count(*) from missions where business_id = ?" + filter, Long.class, args.toArray());
        args.add(size);
        args.add((long) page * size);
        List<Mission> items = jdbc.query("select * from missions where business_id = ?" + filter + " order by created_at desc, id limit ? offset ?",
                store::mission, args.toArray()).stream().map(this::view).toList();
        return Page.of(items, page, size, total == null ? 0 : total);
    }

    @Transactional(readOnly = true)
    public Mission get(GrowLoopPrincipal principal, UUID missionId) {
        return view(find(access.businessUser(principal), missionId));
    }

    @Transactional(readOnly = true)
    public Page<Participant> participants(GrowLoopPrincipal principal, UUID missionId, @Nullable String status, int page, int size) {
        UUID businessId = access.manager(principal);
        find(businessId, missionId);
        String filter = status == null ? "" : " and mp.status = ?";
        List<Object> args = new ArrayList<>(List.of(missionId));
        if (status != null) {
            args.add(status);
        }
        Long total = jdbc.queryForObject("select count(*) from mission_participations mp where mp.mission_id = ?" + filter, Long.class, args.toArray());
        args.add(size);
        args.add((long) page * size);
        List<Participant> items = jdbc.query("""
                select mp.*, o.status as outcome_status from mission_participations mp left join outcomes o on o.completion_id = mp.completion_id
                where mp.mission_id = ?""" + filter + " order by mp.percent desc, mp.completed_at nulls last, mp.created_at limit ? offset ?",
                (rs, i) -> {
                    MissionStore.ParticipationRow p = MissionStore.participationRow(rs, i);
                    String outcome = rs.getString("outcome_status");
                    return new Participant(p.customerId(), p.status(), progress(p.progressJson(), p.percent()), p.joinedAt(), p.completedAt(),
                            outcome == null ? "NONE" : outcome, p.lastProgressAt());
                }, args.toArray());
        return Page.of(items, page, size, total == null ? 0 : total);
    }

    // ------------------------------------------------------------------ helpers

    MissionRow find(UUID businessId, UUID missionId) {
        MissionRow m = store.find(businessId, missionId);
        if (m == null) {
            throw notFound();
        }
        return m;
    }

    private MissionRow lock(UUID businessId, UUID missionId) {
        List<UUID> locked = jdbc.queryForList("select id from missions where id = ? and business_id = ? for update", UUID.class, missionId, businessId);
        if (locked.isEmpty()) {
            throw notFound();
        }
        return find(businessId, missionId);
    }

    /** The café's program type, needed for a bonus outcome (E11). */
    String programType(UUID businessId) {
        Optional<String> type;
        try {
            type = loyalty.activatedProgramType(businessId);
        } catch (LoyaltyClient.LoyaltyUnavailableException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE", "Loyalty unavailable",
                    "The loyalty program could not be checked. Try again shortly.", true);
        }
        return type.orElseThrow(() -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "NO_LOYALTY_PROGRAM", "No loyalty program",
                "A bonus needs an activated loyalty program. Activate one, or choose no outcome."));
    }

    public Mission view(MissionRow m) {
        Long participants = jdbc.queryForObject("select count(*) from mission_participations where mission_id = ?", Long.class, m.id());
        Long completions = jdbc.queryForObject("select count(*) from mission_participations where mission_id = ? and status = 'COMPLETED'", Long.class,
                m.id());
        return new Mission(m.id(), m.businessId(), m.name(), m.description(), m.category(), m.type(), goals(m.goals()),
                m.minimumAmount().setScale(2).toPlainString(), m.startsAt(), m.endsAt(), m.participation(), m.maxParticipants(),
                new Outcome(m.outcomeKind(), m.outcomeAmount()), m.status(), m.everActivated(), participants == null ? 0 : participants,
                completions == null ? 0 : completions, m.etag(), m.createdAt(), m.updatedAt());
    }

    /** PostgreSQL keeps microseconds (rounded), so a client's nanosecond value equals its stored form within 1 µs. */
    static boolean sameStoredInstant(Instant stored, Instant requested) {
        return Math.abs(java.time.Duration.between(stored, requested).toNanos()) < 1_000;
    }

    static List<Goal> goals(List<Goals.Goal> goals) {
        return goals.stream().map(g -> new Goal(g.metric().name(), g.target(), g.withinDays())).toList();
    }

    Progress progress(String progressJson, int percent) {
        List<GoalProgress> goals = new ArrayList<>();
        for (JsonNode g : json.readTree(progressJson)) {
            goals.add(new GoalProgress(g.get("metric").asString(), g.get("target").asInt(), g.get("current").asInt()));
        }
        return new Progress(goals, percent);
    }

    private String goalsJson(List<Goal> goals) {
        return store.goalsJson(goals.stream().map(g -> new Goals.Goal(Goals.Metric.valueOf(g.metric()), g.target(), g.withinDays())).toList());
    }

    static void requireIfMatch(@Nullable String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new ApiException(HttpStatus.PRECONDITION_REQUIRED, "PRECONDITION_REQUIRED", "If-Match required", "Send the ETag in If-Match.");
        }
    }

    static ApiException preconditionFailed() {
        return new ApiException(HttpStatus.PRECONDITION_FAILED, "PRECONDITION_FAILED", "Changed by someone else",
                "This item was changed by someone else. Reload it and try again.");
    }

    static ApiException invalidState(String detail) {
        return new ApiException(HttpStatus.CONFLICT, "ENGAGEMENT_INVALID_STATE", "Invalid state", detail);
    }

    static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "MISSION_NOT_FOUND", "Mission not found", "No such mission.");
    }

    static @Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    static @Nullable String blank(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
