package com.growloop.engagement.service;

import com.growloop.engagement.api.Dtos.Achievement;
import com.growloop.engagement.api.Dtos.Streak;
import com.growloop.engagement.api.Dtos.StreakPage;
import com.growloop.engagement.api.Dtos.Summary;
import com.growloop.platform.security.GrowLoopPrincipal;
import java.sql.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Engagement dashboard and streak participation for owners and managers: only figures backed by stored engagement data. */
@Service
public class InsightsService {

    private final JdbcTemplate jdbc;
    private final Access access;

    InsightsService(JdbcTemplate jdbc, Access access) {
        this.jdbc = jdbc;
        this.access = access;
    }

    @Transactional(readOnly = true)
    public Summary summary(GrowLoopPrincipal principal) {
        UUID b = access.manager(principal);
        Map<String, Object> m = jdbc.queryForMap("""
                select (select count(*) from missions where business_id = ? and status = 'ACTIVE') as active_missions,
                       (select count(*) from mission_participations where business_id = ? and status = 'COMPLETED') as completed,
                       (select count(distinct customer_id) from mission_participations where business_id = ?) as participants,
                       (select count(*) from mission_participations where business_id = ? and completed_at > now() - interval '30 days') as recent,
                       (select count(*) from customer_engagement where business_id = ? and streak_status = 'ACTIVE' and streak_current > 0) as streaks,
                       (select count(*) from achievements where business_id = ? and kind = 'BADGE_UNLOCKED') as badges,
                       (select count(*) from achievements where business_id = ? and kind = 'BADGE_UNLOCKED' and unlocked_at > now() - interval '30 days') as badges30,
                       (select count(*) from challenge_participations where business_id = ? and status = 'COMPLETED') as challenges,
                       (select count(distinct target_id) from audit_log where business_id = ? and action = 'ENGAGEMENT_SOURCE_CANCELLED_AFTER_COMPLETION') as cancelled""",
                b, b, b, b, b, b, b, b, b);
        List<Achievement> recent = jdbc.query("select * from achievements where business_id = ? order by unlocked_at desc, id limit 20",
                BadgeService::achievement, b);
        return new Summary(n(m, "active_missions"), n(m, "completed"), n(m, "participants"), n(m, "recent"), n(m, "streaks"), n(m, "badges"),
                n(m, "badges30"), n(m, "challenges"), n(m, "cancelled"), recent);
    }

    @Transactional(readOnly = true)
    public StreakPage streaks(GrowLoopPrincipal principal, @Nullable String status, int page, int size) {
        UUID b = access.manager(principal);
        String filter = status == null ? " and streak_status <> 'NONE'" : " and streak_status = ?";
        Object[] countArgs = status == null ? new Object[] {b} : new Object[] {b, status};
        Long total = jdbc.queryForObject("select count(*) from customer_engagement where business_id = ?" + filter, Long.class, countArgs);
        Long active = jdbc.queryForObject("select count(*) from customer_engagement where business_id = ? and streak_status = 'ACTIVE' and streak_current > 0",
                Long.class, b);
        Object[] args = status == null ? new Object[] {b, size, (long) page * size} : new Object[] {b, status, size, (long) page * size};
        List<Streak> items = jdbc.query("select * from customer_engagement where business_id = ?" + filter
                + " order by streak_current desc, streak_longest desc, customer_id limit ? offset ?", (rs, i) -> {
                    Date last = rs.getDate("last_visit_date");
                    Date started = rs.getDate("streak_started");
                    return new Streak(rs.getObject("customer_id", UUID.class), rs.getInt("streak_current"), rs.getInt("streak_longest"),
                            last == null ? null : last.toLocalDate(), started == null ? null : started.toLocalDate(), rs.getString("streak_status"));
                }, args);
        long t = total == null ? 0 : total;
        return new StreakPage(items, page, size, t, (int) ((t + size - 1) / size), active == null ? 0 : active);
    }

    private static long n(Map<String, Object> m, String key) {
        return ((Number) m.get(key)).longValue();
    }
}
