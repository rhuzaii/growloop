package com.growloop.engagement.service;

import com.growloop.engagement.api.Dtos.Achievement;
import com.growloop.engagement.api.Dtos.Badge;
import com.growloop.engagement.api.Dtos.BadgeCondition;
import com.growloop.engagement.api.Dtos.BadgeRequest;
import com.growloop.engagement.api.Dtos.Page;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Badges (E9): one condition each, locked after activation; unlocks are never revoked, also when a badge is deactivated. */
@Service
public class BadgeService {

    private final JdbcTemplate jdbc;
    private final Access access;
    private final AuditLog audit;

    BadgeService(JdbcTemplate jdbc, Access access, AuditLog audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
    }

    @Transactional
    public Badge create(GrowLoopPrincipal principal, BadgeRequest r) {
        UUID businessId = access.manager(principal);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into badges (id, business_id, name, description, category, icon, metric, threshold, status, created_by, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', ?, now(), now())""", id, businessId, r.name().trim(), MissionService.blank(r.description()),
                MissionService.blank(r.category()), r.icon(), r.condition().metric(), r.condition().threshold(), principal.subjectId());
        audit.staff(principal, businessId, "BADGE_CREATED", "Badge", id, r.name());
        return find(businessId, id);
    }

    @Transactional
    public Badge update(GrowLoopPrincipal principal, UUID badgeId, BadgeRequest r, @Nullable String ifMatch) {
        UUID businessId = access.manager(principal);
        MissionService.requireIfMatch(ifMatch);
        jdbc.queryForList("select id from badges where id = ? and business_id = ? for update", UUID.class, badgeId, businessId);
        Badge b = find(businessId, badgeId);
        if (!b.etag().equals(Objects.requireNonNull(ifMatch).trim())) {
            throw MissionService.preconditionFailed();
        }
        if (b.everActivated() && (!b.condition().metric().equals(r.condition().metric()) || !b.condition().threshold().equals(r.condition().threshold()))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "BADGE_CONDITION_LOCKED", "Condition locked",
                    "The unlock condition cannot change after the badge has been activated.");
        }
        jdbc.update("""
                update badges set name = ?, description = ?, category = ?, icon = ?, metric = ?, threshold = ?, etag_version = etag_version + 1,
                    updated_at = now() where id = ?""", r.name().trim(), MissionService.blank(r.description()), MissionService.blank(r.category()),
                r.icon(), r.condition().metric(), r.condition().threshold(), badgeId);
        audit.staff(principal, businessId, "BADGE_CHANGED", "Badge", badgeId, r.name());
        return find(businessId, badgeId);
    }

    @Transactional
    public Badge changeStatus(GrowLoopPrincipal principal, UUID badgeId, String action) {
        UUID businessId = access.manager(principal);
        jdbc.queryForList("select id from badges where id = ? and business_id = ? for update", UUID.class, badgeId, businessId);
        Badge b = find(businessId, badgeId);
        String target = "activate".equals(action) ? "ACTIVE" : "deactivate".equals(action) ? "INACTIVE" : null;
        if (target == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", "Unknown action.");
        }
        if (target.equals(b.status())) {
            return b;
        }
        if ("INACTIVE".equals(target) && !"ACTIVE".equals(b.status())) {
            throw MissionService.invalidState("Only an ACTIVE badge can be deactivated.");
        }
        jdbc.update("""
                update badges set status = ?, ever_activated = ever_activated or ? = 'ACTIVE', etag_version = etag_version + 1, updated_at = now()
                where id = ?""", target, target, badgeId);
        audit.staff(principal, businessId, "BADGE_" + target, "Badge", badgeId, null);
        return find(businessId, badgeId);
    }

    @Transactional(readOnly = true)
    public List<Badge> list(GrowLoopPrincipal principal, @Nullable String status) {
        UUID businessId = access.businessUser(principal);
        return status == null
                ? jdbc.query(SELECT + " where b.business_id = ? order by b.created_at", BadgeService::badge, businessId)
                : jdbc.query(SELECT + " where b.business_id = ? and b.status = ? order by b.created_at", BadgeService::badge, businessId, status);
    }

    @Transactional(readOnly = true)
    public Badge get(GrowLoopPrincipal principal, UUID badgeId) {
        return find(access.businessUser(principal), badgeId);
    }

    @Transactional(readOnly = true)
    public Page<Achievement> unlocks(GrowLoopPrincipal principal, UUID badgeId, int page, int size) {
        UUID businessId = access.manager(principal);
        find(businessId, badgeId);
        Long total = jdbc.queryForObject("select count(*) from achievements where badge_id = ? and kind = 'BADGE_UNLOCKED'", Long.class, badgeId);
        List<Achievement> items = jdbc.query("select * from achievements where badge_id = ? and kind = 'BADGE_UNLOCKED' order by unlocked_at desc, id limit ? offset ?",
                BadgeService::achievement, badgeId, size, (long) page * size);
        return Page.of(items, page, size, total == null ? 0 : total);
    }

    static final String SELECT = """
            select b.*, (select count(*) from achievements a where a.badge_id = b.id and a.kind = 'BADGE_UNLOCKED') as unlocks from badges b""";

    Badge find(UUID businessId, UUID badgeId) {
        return jdbc.query(SELECT + " where b.id = ? and b.business_id = ?", BadgeService::badge, badgeId, businessId).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BADGE_NOT_FOUND", "Badge not found", "No such badge."));
    }

    static Badge badge(ResultSet rs, int i) throws SQLException {
        return new Badge(rs.getObject("id", UUID.class), rs.getObject("business_id", UUID.class), rs.getString("name"), rs.getString("description"),
                rs.getString("category"), rs.getString("icon"), new BadgeCondition(rs.getString("metric"), rs.getInt("threshold")), rs.getString("status"),
                rs.getBoolean("ever_activated"), rs.getLong("unlocks"), "\"" + rs.getLong("etag_version") + "\"", rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }

    static Achievement achievement(ResultSet rs, int i) throws SQLException {
        Timestamp at = rs.getTimestamp("unlocked_at");
        return new Achievement(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getObject("customer_id", UUID.class),
                rs.getObject("business_id", UUID.class), rs.getString("title"), rs.getObject("badge_id", UUID.class), rs.getObject("mission_id", UUID.class),
                rs.getObject("challenge_id", UUID.class), (Integer) rs.getObject("milestone"), at.toInstant());
    }

    static List<Object> args(Object... values) {
        return new ArrayList<>(List.of(values));
    }
}
