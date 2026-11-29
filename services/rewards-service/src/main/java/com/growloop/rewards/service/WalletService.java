package com.growloop.rewards.service;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.rewards.api.Dtos.Page;
import com.growloop.rewards.api.Dtos.Unlock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The customer wallet (R4): unlocked reward instances with server-derived statuses. Customers only see their own entries. */
@Service
public class WalletService {

    private final JdbcTemplate jdbc;
    private final Access access;
    private final RewardService rewards;

    WalletService(JdbcTemplate jdbc, Access access, RewardService rewards) {
        this.jdbc = jdbc;
        this.access = access;
        this.rewards = rewards;
    }

    @Transactional(readOnly = true)
    public Page<Unlock> unlocks(GrowLoopPrincipal principal, @Nullable UUID selected, @Nullable String status, int page, int size) {
        UUID businessId = access.customerBusiness(principal, selected);
        StringBuilder where = new StringBuilder(" where u.customer_id = ? and u.business_id = ?");
        List<Object> args = new ArrayList<>(List.of(principal.subjectId(), businessId));
        if (status != null) {
            where.append(" and u.status = ?");
            args.add(status);
        }
        Long total = jdbc.queryForObject("select count(*) from reward_unlocks u" + where, Long.class, args.toArray());
        args.add(size);
        args.add((long) page * size);
        List<Unlock> items = jdbc.query("""
                select u.id, u.business_id, u.reward_id, u.reward_version_id, u.status, u.balance_at_unlock, u.unlocked_at, u.redemption_id,
                    u.resolved_at, cv.expires_at as reward_expires_at
                from reward_unlocks u join rewards r on r.id = u.reward_id join reward_versions cv on cv.id = r.current_version_id""" + where
                        + " order by u.unlocked_at desc, u.id limit ? offset ?",
                (rs, i) -> new Unlock(rs.getObject("id", UUID.class), rs.getObject("business_id", UUID.class),
                        rewards.version(rs.getObject("reward_version_id", UUID.class)).summary(rs.getObject("reward_id", UUID.class)),
                        rs.getString("status"), rs.getLong("balance_at_unlock"), rs.getTimestamp("unlocked_at").toInstant(),
                        rs.getObject("redemption_id", UUID.class), RewardService.instant(rs.getTimestamp("reward_expires_at")),
                        RewardService.instant(rs.getTimestamp("resolved_at"))),
                args.toArray());
        return Page.of(items, page, size, total == null ? 0 : total);
    }
}
