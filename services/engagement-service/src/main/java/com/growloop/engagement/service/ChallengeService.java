package com.growloop.engagement.service;

import com.growloop.engagement.api.Dtos.Challenge;
import com.growloop.engagement.api.Dtos.ChallengeMission;
import com.growloop.engagement.api.Dtos.ChallengeRequest;
import com.growloop.engagement.api.Dtos.Outcome;
import com.growloop.engagement.api.Dtos.Page;
import com.growloop.engagement.api.Dtos.Participant;
import com.growloop.engagement.api.Dtos.Progress;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Challenges (G13): 2–5 missions of the business, complete when all are completed inside the challenge window. */
@Service
public class ChallengeService {

    private final JdbcTemplate jdbc;
    private final Access access;
    private final AuditLog audit;
    private final MissionService missions;

    ChallengeService(JdbcTemplate jdbc, Access access, AuditLog audit, MissionService missions) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
        this.missions = missions;
    }

    public record Row(UUID id, UUID businessId, String name, @Nullable String description, Instant startsAt, @Nullable Instant endsAt,
            String participation, String outcomeKind, @Nullable Integer outcomeAmount, @Nullable String outcomeLoyaltyType, String status,
            boolean everActivated, long etagVersion, Instant createdAt, Instant updatedAt) {
        String etag() {
            return "\"" + etagVersion + "\"";
        }
    }

    @Transactional
    public Challenge create(GrowLoopPrincipal principal, ChallengeRequest r) {
        UUID businessId = access.manager(principal);
        checkMissions(businessId, r.missionIds());
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into challenges (id, business_id, name, description, starts_at, ends_at, participation, outcome_kind, outcome_amount, status,
                    created_by, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', ?, now(), now())""", id, businessId,
                r.name().trim(), MissionService.blank(r.description()), Timestamp.from(r.startsAt()), MissionService.ts(r.endsAt()), r.participation(),
                r.outcome().kind(), r.outcome().amount(), principal.subjectId());
        setMissions(id, r.missionIds());
        audit.staff(principal, businessId, "CHALLENGE_CREATED", "Challenge", id, r.name());
        return view(find(businessId, id));
    }

    @Transactional
    public Challenge update(GrowLoopPrincipal principal, UUID challengeId, ChallengeRequest r, @Nullable String ifMatch) {
        UUID businessId = access.manager(principal);
        MissionService.requireIfMatch(ifMatch);
        Row c = lock(businessId, challengeId);
        if (!c.etag().equals(Objects.requireNonNull(ifMatch).trim())) {
            throw MissionService.preconditionFailed();
        }
        if ("ENDED".equals(c.status()) || "ARCHIVED".equals(c.status())) {
            throw MissionService.invalidState("An ended or archived challenge cannot be edited.");
        }
        if (c.everActivated()) {
            boolean locked = !missionIds(challengeId).equals(r.missionIds()) || !MissionService.sameStoredInstant(c.startsAt(), r.startsAt())
                    || !c.participation().equals(r.participation()) || !c.outcomeKind().equals(r.outcome().kind())
                    || !Objects.equals(c.outcomeAmount(), r.outcome().amount());
            if (locked) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CHALLENGE_LOCKED", "Challenge locked",
                        "After activation only the name, description and end date can change.");
            }
            jdbc.update("update challenges set name = ?, description = ?, ends_at = ?, etag_version = etag_version + 1, updated_at = now() where id = ?",
                    r.name().trim(), MissionService.blank(r.description()), MissionService.ts(r.endsAt()), challengeId);
        } else {
            checkMissions(businessId, r.missionIds());
            jdbc.update("""
                    update challenges set name = ?, description = ?, starts_at = ?, ends_at = ?, participation = ?, outcome_kind = ?, outcome_amount = ?,
                        etag_version = etag_version + 1, updated_at = now() where id = ?""", r.name().trim(), MissionService.blank(r.description()),
                    Timestamp.from(r.startsAt()), MissionService.ts(r.endsAt()), r.participation(), r.outcome().kind(), r.outcome().amount(),
                    challengeId);
            jdbc.update("delete from challenge_missions where challenge_id = ?", challengeId);
            setMissions(challengeId, r.missionIds());
        }
        audit.staff(principal, businessId, "CHALLENGE_CHANGED", "Challenge", challengeId, r.name());
        return view(find(businessId, challengeId));
    }

    @Transactional
    public Challenge changeStatus(GrowLoopPrincipal principal, UUID challengeId, String action) {
        UUID businessId = access.manager(principal);
        Row c = lock(businessId, challengeId);
        String target = switch (action) {
            case "activate" -> "ACTIVE";
            case "end" -> "ENDED";
            case "archive" -> "ARCHIVED";
            default -> throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", "Unknown action.");
        };
        if (target.equals(c.status())) {
            return view(c);
        }
        boolean allowed = switch (target) {
            case "ACTIVE" -> "DRAFT".equals(c.status());
            case "ENDED" -> "ACTIVE".equals(c.status());
            default -> "DRAFT".equals(c.status()) || "ENDED".equals(c.status());
        };
        if (!allowed) {
            throw MissionService.invalidState("A " + c.status() + " challenge cannot be moved to " + target + ".");
        }
        String loyaltyType = c.outcomeLoyaltyType();
        if ("ACTIVE".equals(target)) {
            Long notLive = jdbc.queryForObject("""
                    select count(*) from challenge_missions cm join missions m on m.id = cm.mission_id
                    where cm.challenge_id = ? and m.status not in ('ACTIVE', 'PAUSED')""", Long.class, challengeId);
            if (notLive != null && notLive > 0) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CONFIGURATION_INVALID", "Missions not active",
                        "Activate every mission of the challenge first.");
            }
            if (c.endsAt() != null && !c.endsAt().isAfter(Instant.now())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CONFIGURATION_INVALID", "Challenge cannot be activated",
                        "The end date is in the past.");
            }
            if ("LOYALTY_BONUS".equals(c.outcomeKind())) {
                loyaltyType = missions.programType(businessId);
            }
        }
        jdbc.update("""
                update challenges set status = ?, ever_activated = ever_activated or ? = 'ACTIVE', outcome_loyalty_type = ?, etag_version = etag_version + 1,
                    updated_at = now() where id = ?""", target, target, loyaltyType, challengeId);
        if ("ACTIVE".equals(target)) {
            SettingsService.requestReevaluation(jdbc, businessId, "RESUME"); // completions already inside the window count
        }
        audit.staff(principal, businessId, "CHALLENGE_" + target, "Challenge", challengeId, null);
        return view(find(businessId, challengeId));
    }

    @Transactional(readOnly = true)
    public Page<Challenge> list(GrowLoopPrincipal principal, @Nullable String status, int page, int size) {
        UUID businessId = access.businessUser(principal);
        String filter = status == null ? "" : " and status = ?";
        List<Object> args = new ArrayList<>(List.of(businessId));
        if (status != null) {
            args.add(status);
        }
        Long total = jdbc.queryForObject("select count(*) from challenges where business_id = ?" + filter, Long.class, args.toArray());
        args.add(size);
        args.add((long) page * size);
        List<Challenge> items = jdbc.query("select * from challenges where business_id = ?" + filter + " order by created_at desc, id limit ? offset ?",
                ChallengeService::row, args.toArray()).stream().map(this::view).toList();
        return Page.of(items, page, size, total == null ? 0 : total);
    }

    @Transactional(readOnly = true)
    public Challenge get(GrowLoopPrincipal principal, UUID challengeId) {
        return view(find(access.businessUser(principal), challengeId));
    }

    @Transactional(readOnly = true)
    public Page<Participant> participants(GrowLoopPrincipal principal, UUID challengeId, int page, int size) {
        UUID businessId = access.manager(principal);
        Row c = find(businessId, challengeId);
        long totalMissions = missionIds(challengeId).size();
        Long total = jdbc.queryForObject("select count(*) from challenge_participations where challenge_id = ?", Long.class, challengeId);
        List<Participant> items = jdbc.query("""
                select cp.*, o.status as outcome_status,
                    (select count(*) from challenge_missions cm join mission_participations mp on mp.mission_id = cm.mission_id
                     where cm.challenge_id = cp.challenge_id and mp.customer_id = cp.customer_id and mp.status = 'COMPLETED' and mp.completed_at >= ?
                       and (cast(? as timestamptz) is null or mp.completed_at < ?)) as done
                from challenge_participations cp left join outcomes o on o.completion_id = cp.completion_id
                where cp.challenge_id = ? order by done desc, cp.completed_at nulls last, cp.created_at limit ? offset ?""", (rs, i) -> {
                    int done = rs.getInt("done");
                    Timestamp joined = rs.getTimestamp("joined_at");
                    Timestamp completed = rs.getTimestamp("completed_at");
                    String outcome = rs.getString("outcome_status");
                    return new Participant(rs.getObject("customer_id", UUID.class), rs.getString("status"),
                            new Progress(List.of(), (int) Math.min(100, 100 * done / Math.max(1, totalMissions))), joined == null ? null : joined.toInstant(),
                            completed == null ? null : completed.toInstant(), outcome == null ? "NONE" : outcome, null);
                }, Timestamp.from(c.startsAt()), MissionService.ts(c.endsAt()), MissionService.ts(c.endsAt()), challengeId, size, (long) page * size);
        return Page.of(items, page, size, total == null ? 0 : total);
    }

    // ------------------------------------------------------------------ helpers

    Row find(UUID businessId, UUID challengeId) {
        return jdbc.query("select * from challenges where id = ? and business_id = ?", ChallengeService::row, challengeId, businessId).stream().findFirst()
                .orElseThrow(ChallengeService::notFound);
    }

    private Row lock(UUID businessId, UUID challengeId) {
        if (jdbc.queryForList("select id from challenges where id = ? and business_id = ? for update", UUID.class, challengeId, businessId).isEmpty()) {
            throw notFound();
        }
        return find(businessId, challengeId);
    }

    List<UUID> missionIds(UUID challengeId) {
        return jdbc.queryForList("select mission_id from challenge_missions where challenge_id = ? order by position", UUID.class, challengeId);
    }

    private void checkMissions(UUID businessId, List<UUID> ids) {
        for (UUID id : ids) {
            List<String> status = jdbc.queryForList("select status from missions where id = ? and business_id = ?", String.class, id, businessId);
            if (status.isEmpty() || "ARCHIVED".equals(status.getFirst())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "CONFIGURATION_INVALID", "Invalid missions",
                        "Every mission must belong to your café and not be archived.");
            }
        }
    }

    private void setMissions(UUID challengeId, List<UUID> ids) {
        for (int i = 0; i < ids.size(); i++) {
            jdbc.update("insert into challenge_missions (challenge_id, mission_id, position) values (?, ?, ?)", challengeId, ids.get(i), i);
        }
    }

    public Challenge view(Row c) {
        List<ChallengeMission> ms = jdbc.query("""
                select m.id, m.name, m.status from challenge_missions cm join missions m on m.id = cm.mission_id where cm.challenge_id = ? order by cm.position""",
                (rs, i) -> new ChallengeMission(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)), c.id());
        Map<String, Object> counts = jdbc.queryForMap("""
                select count(*) as participants, count(*) filter (where status = 'COMPLETED') as completions from challenge_participations
                where challenge_id = ?""", c.id());
        return new Challenge(c.id(), c.businessId(), c.name(), c.description(), ms, c.startsAt(), c.endsAt(), c.participation(),
                new Outcome(c.outcomeKind(), c.outcomeAmount()), c.status(), ((Number) counts.get("participants")).longValue(),
                ((Number) counts.get("completions")).longValue(), c.etag(), c.createdAt(), c.updatedAt());
    }

    static Row row(ResultSet rs, int i) throws SQLException {
        Timestamp ends = rs.getTimestamp("ends_at");
        return new Row(rs.getObject("id", UUID.class), rs.getObject("business_id", UUID.class), rs.getString("name"), rs.getString("description"),
                rs.getTimestamp("starts_at").toInstant(), ends == null ? null : ends.toInstant(), rs.getString("participation"),
                rs.getString("outcome_kind"), (Integer) rs.getObject("outcome_amount"), rs.getString("outcome_loyalty_type"), rs.getString("status"),
                rs.getBoolean("ever_activated"), rs.getLong("etag_version"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }

    static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "CHALLENGE_NOT_FOUND", "Challenge not found", "No such challenge.");
    }
}
