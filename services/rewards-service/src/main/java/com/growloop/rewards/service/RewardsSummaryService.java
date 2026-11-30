package com.growloop.rewards.service;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.rewards.api.Dtos.RewardsSummary;
import com.growloop.rewards.api.Dtos.RewardsSummaryWindow;
import com.growloop.rewards.config.RewardsProperties;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Basic dashboard counts (ADR-011 §8, contracts/rewards/openapi.yaml {@code getRewardsSummary}). A redemption counts only
 * when it is REDEEMED, which is only set after Loyalty confirmed the permanent debit (ADR-008), and it belongs to the
 * window of its {@code redeemed_at}. Windows are business calendar days in {@code growloop.rewards.business-time-zone}
 * and always include today. OWNER and MANAGER see the whole business; STAFF see only the redemptions they completed, and
 * only today.
 */
@Service
public class RewardsSummaryService {

    private final NamedParameterJdbcTemplate named;
    private final Access access;
    private final RewardsProperties properties;

    RewardsSummaryService(JdbcTemplate jdbc, Access access, RewardsProperties properties) {
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.access = access;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public RewardsSummary summary(GrowLoopPrincipal principal) {
        UUID businessId = access.businessUser(principal);
        boolean limited = "STAFF".equals(principal.role());
        ZoneId zone = properties.businessTimeZone();
        SummaryWindows w = SummaryWindows.of(LocalDate.now(zone), zone);

        MapSqlParameterSource params = new MapSqlParameterSource("businessId", businessId)
                .addValue("end", Timestamp.from(w.end()))
                .addValue("from0", Timestamp.from(w.todayStart()))
                .addValue("from7", Timestamp.from(w.start7()))
                .addValue("lowest", Timestamp.from(limited ? w.todayStart() : w.start30()))
                .addValue("onlyRedeemedBy", limited)
                .addValue("staffId", principal.subjectId());
        Map<String, Object> r = named.queryForMap("""
                select
                  count(*) filter (where redeemed_at >= :from0) as r0,
                  count(*) filter (where redeemed_at >= :from7) as r7,
                  count(*) as r30
                from redemptions
                where business_id = :businessId and status = 'REDEEMED' and redeemed_at >= :lowest and redeemed_at < :end
                  and (not :onlyRedeemedBy or redeemed_by = :staffId)""", params);
        RewardsSummaryWindow day = new RewardsSummaryWindow(((Number) r.get("r0")).longValue());
        return limited ? new RewardsSummary("LIMITED", zone.getId(), day, null, null)
                : new RewardsSummary("FULL", zone.getId(), day, new RewardsSummaryWindow(((Number) r.get("r7")).longValue()),
                        new RewardsSummaryWindow(((Number) r.get("r30")).longValue()));
    }
}
