package com.growloop.rewards.service;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import com.growloop.rewards.api.Dtos.Notification;
import com.growloop.rewards.api.Dtos.NotificationPage;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * In-app reward notifications (ADR-013, R11): created in the same transaction as the unlock or redemption change; transactional
 * messages, independent of marketing consent. They hold IDs only; the reward name is joined from the catalogue.
 */
@Service
public class NotificationService {

    private final JdbcTemplate jdbc;

    NotificationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void create(UUID customerId, UUID businessId, String type, UUID rewardId, @Nullable UUID redemptionId) {
        // ADR-012: an erased customer gets no new notification, even from a change that was already in flight.
        jdbc.update("""
                insert into customer_reward_notifications (id, customer_id, business_id, type, reward_id, redemption_id, created_at)
                select ?, ?, ?, ?, ?, ?, now()
                where not exists (select 1 from customer_business_links where customer_id = ? and business_id = ? and status = 'ERASED')""",
                UUID.randomUUID(), customerId, businessId, type, rewardId, redemptionId, customerId, businessId);
    }

    @Transactional(readOnly = true)
    public NotificationPage list(GrowLoopPrincipal principal, boolean unreadOnly, int page, int size) {
        UUID customer = principal.subjectId();
        String filter = unreadOnly ? " and n.read_at is null" : "";
        List<Notification> items = jdbc.query("""
                select n.id, n.business_id, n.type, n.reward_id, v.name, n.redemption_id, n.created_at, n.read_at
                from customer_reward_notifications n join rewards r on r.id = n.reward_id join reward_versions v on v.id = r.current_version_id
                where n.customer_id = ?""" + filter + " order by n.created_at desc, n.id limit ? offset ?",
                (rs, i) -> new Notification(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class),
                        rs.getString(5), rs.getObject(6, UUID.class), rs.getTimestamp(7).toInstant(), ts(rs.getTimestamp(8))),
                customer, size, (long) page * size);
        Long total = jdbc.queryForObject("select count(*) from customer_reward_notifications n where n.customer_id = ?" + filter, Long.class, customer);
        Long unread = jdbc.queryForObject("select count(*) from customer_reward_notifications where customer_id = ? and read_at is null", Long.class,
                customer);
        long t = total == null ? 0 : total;
        return new NotificationPage(items, page, size, t, (int) ((t + size - 1) / size), unread == null ? 0 : unread);
    }

    @Transactional
    public void markRead(GrowLoopPrincipal principal, UUID notificationId) {
        Boolean exists = jdbc.queryForObject("select exists (select 1 from customer_reward_notifications where id = ? and customer_id = ?)",
                Boolean.class, notificationId, principal.subjectId());
        if (!Boolean.TRUE.equals(exists)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOTIFICATION_NOT_FOUND", "Notification not found", "No such notification.");
        }
        jdbc.update("update customer_reward_notifications set read_at = coalesce(read_at, now()) where id = ?", notificationId);
    }

    @Transactional
    public void markAllRead(GrowLoopPrincipal principal) {
        jdbc.update("update customer_reward_notifications set read_at = now() where customer_id = ? and read_at is null", principal.subjectId());
    }

    private static java.time.@Nullable Instant ts(@Nullable Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
