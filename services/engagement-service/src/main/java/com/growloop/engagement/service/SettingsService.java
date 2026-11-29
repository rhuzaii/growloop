package com.growloop.engagement.service;

import com.growloop.engagement.api.Dtos.Settings;
import com.growloop.engagement.api.Dtos.SettingsRequest;
import com.growloop.engagement.api.Dtos.StreakSettings;
import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.Timestamp;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Per-business engagement settings (E1): time zone and streak rules; defaults until an owner or manager saves them. */
@Service
public class SettingsService {

    public static final String DEFAULT_ZONE = "Asia/Kolkata";

    public record Row(ZoneId zone, boolean streakEnabled, int allowedGapDays, List<Integer> milestones, BigDecimal streakMinimum, long etagVersion,
            @Nullable Instant updatedAt) {
        public String etag() {
            return "\"" + etagVersion + "\"";
        }
    }

    private static final Row DEFAULTS = new Row(ZoneId.of(DEFAULT_ZONE), true, 0, List.of(3, 7, 14), new BigDecimal("0.00"), 0, null);

    private final JdbcTemplate jdbc;
    private final Access access;
    private final AuditLog audit;

    SettingsService(JdbcTemplate jdbc, Access access, AuditLog audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.audit = audit;
    }

    public Row row(UUID businessId) {
        return jdbc.query("select * from engagement_settings where business_id = ?", (rs, i) -> {
            Array a = rs.getArray("milestones");
            Integer[] ms = (Integer[]) a.getArray();
            Timestamp updated = rs.getTimestamp("updated_at");
            return new Row(ZoneId.of(rs.getString("time_zone")), rs.getBoolean("streak_enabled"), rs.getInt("allowed_gap_days"),
                    Arrays.stream(ms).sorted().toList(), rs.getBigDecimal("streak_minimum_amount"), rs.getLong("etag_version"), updated.toInstant());
        }, businessId).stream().findFirst().orElse(DEFAULTS);
    }

    @Transactional(readOnly = true)
    public Settings get(GrowLoopPrincipal principal) {
        return dto(row(access.businessUser(principal)));
    }

    @Transactional
    public Settings update(GrowLoopPrincipal principal, SettingsRequest request, @Nullable String ifMatch) {
        UUID businessId = access.manager(principal);
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new ApiException(HttpStatus.PRECONDITION_REQUIRED, "PRECONDITION_REQUIRED", "If-Match required", "Send the settings' ETag in If-Match.");
        }
        ZoneId zone;
        try {
            zone = ZoneId.of(request.timeZone().trim());
        } catch (DateTimeException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed",
                    "timeZone must be an IANA time-zone name such as Asia/Kolkata.");
        }
        jdbc.queryForList("select business_id from engagement_settings where business_id = ? for update", UUID.class, businessId);
        Row current = row(businessId);
        if (!current.etag().equals(ifMatch.trim())) {
            throw new ApiException(HttpStatus.PRECONDITION_FAILED, "PRECONDITION_FAILED", "Settings changed",
                    "The settings were changed by someone else. Reload them and try again.");
        }
        StreakSettings s = request.streak();
        Integer[] milestones = s.milestones().stream().sorted().toArray(Integer[]::new);
        jdbc.update("""
                insert into engagement_settings (business_id, time_zone, streak_enabled, allowed_gap_days, milestones, streak_minimum_amount,
                    etag_version, updated_by, updated_at)
                values (?, ?, ?, ?, ?, ?, 1, ?, now())
                on conflict (business_id) do update set time_zone = excluded.time_zone, streak_enabled = excluded.streak_enabled,
                    allowed_gap_days = excluded.allowed_gap_days, milestones = excluded.milestones,
                    streak_minimum_amount = excluded.streak_minimum_amount, etag_version = engagement_settings.etag_version + 1,
                    updated_by = excluded.updated_by, updated_at = now()""",
                businessId, zone.getId(), s.enabled(), s.allowedGapDays(),
                jdbc.execute((java.sql.Connection c) -> c.createArrayOf("integer", milestones)),
                new BigDecimal(s.minimumPurchaseAmount()), principal.subjectId());
        audit.staff(principal, businessId, "ENGAGEMENT_SETTINGS_CHANGED", "Business", businessId,
                "timeZone " + zone.getId() + ", gap " + s.allowedGapDays());
        requestReevaluation(jdbc, businessId, "SETTINGS");
        return dto(row(businessId));
    }

    /** Queues a re-evaluation of every customer of the business (settings change, mission resume), done by the jobs worker. */
    public static void requestReevaluation(JdbcTemplate jdbc, UUID businessId, String sourceType) {
        jdbc.update("""
                insert into reevaluation_requests (business_id, source_type, requested_at) values (?, ?, now())
                on conflict (business_id) do update set requested_at = now(), source_type = excluded.source_type""", businessId, sourceType);
    }

    static Settings dto(Row r) {
        return new Settings(r.zone().getId(), new StreakSettings(r.streakEnabled(), r.allowedGapDays(), r.milestones(),
                r.streakMinimum().setScale(2).toPlainString()), r.etagVersion() == 0 ? "\"0\"" : r.etag(), r.updatedAt());
    }
}
