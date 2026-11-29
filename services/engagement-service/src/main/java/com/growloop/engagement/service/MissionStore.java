package com.growloop.engagement.service;

import com.growloop.engagement.domain.Goals;
import com.growloop.engagement.domain.Goals.Goal;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Mission and participation rows (shared by management, the evaluator and customer views). */
@Component
public class MissionStore {

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    MissionStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record MissionRow(UUID id, UUID businessId, String name, @Nullable String description, @Nullable String category, String type,
            List<Goal> goals, BigDecimal minimumAmount, Instant startsAt, @Nullable Instant endsAt, String participation,
            @Nullable Integer maxParticipants, String outcomeKind, @Nullable Integer outcomeAmount, @Nullable String outcomeLoyaltyType,
            String status, boolean everActivated, long etagVersion, Instant createdAt, Instant updatedAt) {
        public String etag() {
            return "\"" + etagVersion + "\"";
        }
    }

    public record ParticipationRow(UUID id, UUID missionId, UUID customerId, @Nullable Instant joinedAt, String status, String progressJson,
            int percent, @Nullable Instant lastProgressAt, @Nullable UUID completionId, @Nullable Instant completedAt) {
    }

    public List<MissionRow> open(UUID businessId) {
        return jdbc.query("select * from missions where business_id = ? and status in ('ACTIVE', 'PAUSED') order by created_at", this::mission,
                businessId);
    }

    public @Nullable MissionRow find(UUID businessId, UUID missionId) {
        return jdbc.query("select * from missions where id = ? and business_id = ?", this::mission, missionId, businessId).stream().findFirst()
                .orElse(null);
    }

    public @Nullable MissionRow findAny(UUID missionId) {
        return jdbc.query("select * from missions where id = ?", this::mission, missionId).stream().findFirst().orElse(null);
    }

    public @Nullable ParticipationRow participation(UUID missionId, UUID customerId, boolean lock) {
        return jdbc.query("select * from mission_participations where mission_id = ? and customer_id = ?" + (lock ? " for update" : ""),
                MissionStore::participationRow, missionId, customerId).stream().findFirst().orElse(null);
    }

    /** AUTO participation at the first counted activity, unless the mission is full (checked under the mission row lock, E5). */
    @Transactional(propagation = Propagation.MANDATORY)
    public @Nullable ParticipationRow startAuto(MissionRow m, UUID customerId, Instant now) {
        return start(m, customerId, null, now);
    }

    /** A join (JOIN_REQUIRED) or AUTO start; returns null when the mission is full. */
    @Transactional(propagation = Propagation.MANDATORY)
    public @Nullable ParticipationRow start(MissionRow m, UUID customerId, @Nullable Instant joinedAt, Instant now) {
        jdbc.queryForList("select id from missions where id = ? for update", UUID.class, m.id());
        ParticipationRow existing = participation(m.id(), customerId, true);
        if (existing != null) {
            return existing;
        }
        if (m.maxParticipants() != null) {
            Long count = jdbc.queryForObject("select count(*) from mission_participations where mission_id = ?", Long.class, m.id());
            if (count != null && count >= m.maxParticipants()) {
                return null;
            }
        }
        List<Goals.GoalProgress> empty = new ArrayList<>();
        for (Goal g : m.goals()) {
            empty.add(new Goals.GoalProgress(g.metric(), g.target(), 0));
        }
        jdbc.update("""
                insert into mission_participations (id, mission_id, customer_id, business_id, joined_at, status, progress, percent, created_at)
                values (?, ?, ?, ?, ?, 'IN_PROGRESS', cast(? as jsonb), 0, ?) on conflict (mission_id, customer_id) do nothing""",
                UUID.randomUUID(), m.id(), customerId, m.businessId(), joinedAt == null ? null : Timestamp.from(joinedAt), json.writeValueAsString(empty),
                Timestamp.from(now));
        return participation(m.id(), customerId, true);
    }

    public List<Goal> goals(String goalsJson) {
        List<Goal> goals = new ArrayList<>();
        for (JsonNode g : json.readTree(goalsJson)) {
            goals.add(new Goal(Goals.Metric.valueOf(g.get("metric").asString()), g.get("target").asInt(),
                    g.hasNonNull("withinDays") ? g.get("withinDays").asInt() : null));
        }
        return goals;
    }

    public String goalsJson(List<Goal> goals) {
        return json.writeValueAsString(goals);
    }

    MissionRow mission(ResultSet rs, int i) throws SQLException {
        Timestamp ends = rs.getTimestamp("ends_at");
        return new MissionRow(rs.getObject("id", UUID.class), rs.getObject("business_id", UUID.class), rs.getString("name"), rs.getString("description"),
                rs.getString("category"), rs.getString("type"), goals(rs.getString("goals")), rs.getBigDecimal("minimum_amount"),
                rs.getTimestamp("starts_at").toInstant(), ends == null ? null : ends.toInstant(), rs.getString("participation"),
                (Integer) rs.getObject("max_participants"), rs.getString("outcome_kind"), (Integer) rs.getObject("outcome_amount"),
                rs.getString("outcome_loyalty_type"), rs.getString("status"), rs.getBoolean("ever_activated"), rs.getLong("etag_version"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }

    static ParticipationRow participationRow(ResultSet rs, int i) throws SQLException {
        Timestamp joined = rs.getTimestamp("joined_at");
        Timestamp last = rs.getTimestamp("last_progress_at");
        Timestamp done = rs.getTimestamp("completed_at");
        return new ParticipationRow(rs.getObject("id", UUID.class), rs.getObject("mission_id", UUID.class), rs.getObject("customer_id", UUID.class),
                joined == null ? null : joined.toInstant(), rs.getString("status"), rs.getString("progress"), rs.getInt("percent"),
                last == null ? null : last.toInstant(), rs.getObject("completion_id", UUID.class), done == null ? null : done.toInstant());
    }
}
