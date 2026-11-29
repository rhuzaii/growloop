package com.growloop.rewards.service;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.platform.web.ApiException;
import com.growloop.rewards.api.Dtos.BusinessRedemption;
import com.growloop.rewards.api.Dtos.IssuedRedemption;
import com.growloop.rewards.api.Dtos.Page;
import com.growloop.rewards.api.Dtos.PendingRedemption;
import com.growloop.rewards.api.Dtos.Redemption;
import com.growloop.rewards.api.Dtos.RedeemResponse;
import com.growloop.rewards.api.Dtos.VerifyResponse;
import com.growloop.rewards.config.RewardsProperties;
import com.growloop.rewards.domain.Eligibility;
import com.growloop.rewards.domain.RedemptionCodes;
import com.growloop.rewards.service.IdempotencyStore.Claim;
import com.growloop.rewards.service.LoyaltyClient.Result;
import com.growloop.rewards.service.RedemptionStore.Actor;
import com.growloop.rewards.service.RedemptionStore.Row;
import com.growloop.rewards.service.RewardService.RewardRow;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redemption flows (ADR-008, ADR-009; contracts/rewards/README.md §3–§4). Each flow is: a local transaction that validates
 * and records the intent, an idempotent call to Loyalty outside any transaction, and a second local transaction that records
 * the confirmed result. An unknown Loyalty outcome leaves the redemption in RESERVING or REDEEMING for the recovery worker;
 * it is never treated as a failure, and a redemption is REDEEMED only after Loyalty confirmed the debit.
 */
@Service
public class RedemptionService {

    private static final Logger log = LoggerFactory.getLogger(RedemptionService.class);
    private static final String OPEN_OR_COUNTED = "('RESERVING', 'ISSUED', 'REDEEMING', 'REDEEMED')";

    /** A response with its HTTP status (201/202/200) and whether it replays an earlier request. */
    public record Response<T>(int status, T body, boolean replayed) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TransactionTemplate newTx;
    private final RedemptionStore store;
    private final RewardService rewards;
    private final LoyaltyClient loyalty;
    private final IdempotencyStore idempotency;
    private final Access access;
    private final AuditLog audit;
    private final RewardsMetrics metrics;
    private final RewardsProperties properties;
    private final JsonMapper json;
    private final SecureRandom random = new SecureRandom();

    RedemptionService(JdbcTemplate jdbc, TransactionTemplate tx, RedemptionStore store, RewardService rewards, LoyaltyClient loyalty,
            IdempotencyStore idempotency, Access access, AuditLog audit, RewardsMetrics metrics, RewardsProperties properties, JsonMapper json) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.newTx = new TransactionTemplate(tx.getTransactionManager());
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.store = store;
        this.rewards = rewards;
        this.loyalty = loyalty;
        this.idempotency = idempotency;
        this.access = access;
        this.audit = audit;
        this.metrics = metrics;
        this.properties = properties;
        this.json = json;
    }

    // ================================================================== customer: request

    public Response<?> request(GrowLoopPrincipal principal, UUID rewardId, @Nullable String key) {
        IdempotencyStore.requireKey(key);
        UUID customerId = customer(principal);
        String scope = "customer:" + customerId + ":request-redemption";
        Claim claim = idempotency.claim(scope, key, IdempotencyStore.fingerprint("POST /api/v1/rewards/" + rewardId + "/redemptions"),
                UUID.randomUUID());
        if (!claim.fresh()) {
            if (claim.status() != null && claim.status() >= 400 && claim.body() != null) {
                throw IdempotencyStore.replayedProblem(claim.status(), claim.body());
            }
            Optional<Row> existing = store.find(claim.resourceId());
            if (existing.isPresent()) {
                return replayRequest(existing.get(), customerId);
            }
        }
        try {
            Response<?> response = doRequest(principal, customerId, rewardId, claim.resourceId());
            idempotency.complete(scope, key, response.status(), json.createObjectNode().put("redemptionId", claim.resourceId().toString()));
            return response;
        } catch (ApiException e) {
            if (e.isRetryable() || e.getStatus().is5xxServerError()) {
                idempotency.abandon(scope, key);
            } else {
                idempotency.complete(scope, key, e.getStatus().value(), idempotency.problem(e));
            }
            throw e;
        } catch (RuntimeException e) {
            idempotency.abandon(scope, key);
            throw e;
        }
    }

    private Response<?> doRequest(GrowLoopPrincipal principal, UUID customerId, UUID rewardId, UUID redemptionId) {
        Row reserving;
        try {
            reserving = tx.execute(s -> {
                RewardRow reward = rewards.findAny(rewardId).orElseThrow(RewardService::notFound);
                requireMembership(principal, reward.businessId());
                rewards.lock(reward.businessId(), rewardId);
                RewardRow current = rewards.find(reward.businessId(), rewardId);
                Eligibility.Rule rule = current.version().rule(current.status());
                if (!Eligibility.available(rule, Instant.now())) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "REWARD_NOT_AVAILABLE", "Reward not available",
                            "This reward is not available right now.");
                }
                if (count("customer_id = ? and reward_id = ? and status in ('RESERVING', 'ISSUED', 'REDEEMING')", customerId, rewardId) > 0) {
                    throw alreadyOpen();
                }
                if (Eligibility.customerLimitReached(rule, count("customer_id = ? and reward_id = ? and status in " + OPEN_OR_COUNTED, customerId,
                        rewardId)) || Eligibility.totalLimitReached(rule, count("reward_id = ? and status in " + OPEN_OR_COUNTED, rewardId))) {
                    throw limitReached();
                }
                store.insertReserving(redemptionId, current.businessId(), customerId, rewardId, current.version().id(), current.loyaltyType(),
                        current.version().requiredBalance());
                return store.find(redemptionId).orElseThrow();
            });
        } catch (DuplicateKeyException e) {
            throw alreadyOpen(); // a concurrent request for the same reward won the one-open-redemption index
        }
        Result hold = loyalty.createHold(redemptionId, customerId, reserving.businessId(), reserving.loyaltyType(), reserving.amount());
        if (hold.isOk()) {
            return issueAfterHold(reserving);
        }
        if (hold.isRejected()) {
            tx.executeWithoutResult(s -> store.fail(store.lock(redemptionId).orElseThrow(), hold.code(), Actor.CUSTOMER, customerId));
            throw holdRejection(hold.code());
        }
        jdbc.update("update redemptions set next_attempt_at = now() where id = ? and status = 'RESERVING'", redemptionId);
        log.warn("Redemption hold outcome unknown redemptionId={}; recovery will resolve it", redemptionId);
        return new Response<>(202, new PendingRedemption(redemptionId, "RESERVING"), false);
    }

    private Response<?> issueAfterHold(Row reserving) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Optional<Response<?>> issued = tx.execute(s -> {
                    Row r = store.lock(reserving.id()).orElseThrow();
                    if ("RESERVING".equals(r.status())) {
                        String code = store.issue(r, true, Actor.CUSTOMER, r.customerId(), "HOLD_CONFIRMED").orElseThrow();
                        return Optional.of(issuedResponse(store.find(r.id()).orElseThrow(), code, 201, false));
                    }
                    if ("ISSUED".equals(r.status())) {
                        return Optional.of(issuedResponse(r, store.reissueCode(r), 201, false)); // recovery got there first
                    }
                    return Optional.empty();
                });
                if (issued != null && issued.isPresent()) {
                    return issued.get();
                }
                Row now = store.find(reserving.id()).orElseThrow();
                return new Response<>(202, new PendingRedemption(now.id(), now.status()), false);
            } catch (DuplicateKeyException e) {
                // A code collision inside the business (40-bit codes): try again with a new code.
            }
        }
        throw new IllegalStateException("could not issue a redemption code");
    }

    private Response<?> replayRequest(Row r, UUID customerId) {
        if (!r.customerId().equals(customerId)) {
            throw notFound();
        }
        return switch (r.status()) {
            case "ISSUED" -> tx.execute(s -> {
                Row locked = store.lock(r.id()).orElseThrow();
                if (!"ISSUED".equals(locked.status()) || locked.expiresAt() == null || !locked.expiresAt().isAfter(Instant.now())) {
                    throw stateError(locked);
                }
                // The code is never stored, so a replay gets a new code (the lost one stops working).
                return issuedResponse(locked, store.reissueCode(locked), 201, true);
            });
            case "RESERVING" -> new Response<>(202, new PendingRedemption(r.id(), "RESERVING"), true);
            default -> throw stateError(r);
        };
    }

    // ================================================================== customer: code, cancel, reads

    public IssuedRedemption reissueCode(GrowLoopPrincipal principal, UUID redemptionId) {
        UUID customerId = customer(principal);
        return tx.execute(s -> {
            Row r = store.lock(redemptionId).filter(x -> x.customerId().equals(customerId)).orElseThrow(RedemptionService::notFound);
            if (!"ISSUED".equals(r.status())) {
                throw stateError(r);
            }
            if (r.expiresAt() == null || !r.expiresAt().isAfter(Instant.now())) {
                throw expired();
            }
            return (IssuedRedemption) issuedResponse(r, store.reissueCode(r), 200, false).body();
        });
    }

    public Redemption cancel(GrowLoopPrincipal principal, UUID redemptionId, RecoveryWorker recovery) {
        UUID customerId = customer(principal);
        Row r = tx.execute(s -> {
            Row locked = store.lock(redemptionId).filter(x -> x.customerId().equals(customerId)).orElseThrow(RedemptionService::notFound);
            switch (locked.status()) {
                case "ISSUED" -> {
                    store.startRelease(locked, "CANCELLED", Actor.CUSTOMER, customerId, "CUSTOMER_CANCELLED");
                    return store.find(redemptionId).orElseThrow();
                }
                case "RELEASING", "CANCELLED" -> {
                    return locked;
                }
                default -> throw stateError(locked);
            }
        });
        if ("RELEASING".equals(r.status())) {
            recovery.process(r.id()); // release right away; if Loyalty is unavailable the worker retries
        }
        return store.customerView(store.find(redemptionId).orElseThrow());
    }

    public Page<Redemption> myRedemptions(GrowLoopPrincipal principal, @Nullable UUID selected, @Nullable String status, int page, int size) {
        UUID customerId = customer(principal);
        UUID businessId = access.customerBusiness(principal, selected);
        StringBuilder where = new StringBuilder("customer_id = ? and business_id = ?");
        List<Object> args = new ArrayList<>(List.of(customerId, businessId));
        if (status != null) {
            where.append(" and status = ?");
            args.add(status);
        }
        long total = count(where.toString(), args.toArray());
        args.add(size);
        args.add((long) page * size);
        List<Redemption> items = jdbc.query("select * from redemptions where " + where + " order by created_at desc, id limit ? offset ?",
                RedemptionStore::row, args.toArray()).stream().map(store::customerView).toList();
        return Page.of(items, page, size, total);
    }

    public Redemption myRedemption(GrowLoopPrincipal principal, UUID redemptionId) {
        UUID customerId = customer(principal);
        return store.find(redemptionId).filter(r -> r.customerId().equals(customerId)).map(store::customerView)
                .orElseThrow(RedemptionService::notFound);
    }

    // ================================================================== staff: verify (step 1, no state change)

    public VerifyResponse verify(GrowLoopPrincipal principal, String input) {
        UUID businessId = access.businessUser(principal);
        UUID staffId = principal.subjectId();
        lockedOut(businessId);
        Optional<String> code = RedemptionCodes.normalize(input);
        if (code.isEmpty()) {
            fail(businessId, staffId, "MALFORMED");
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation failed",
                    "A redemption code has 8 characters, for example 7K3M-Q9TX.");
        }
        String lookup = RedemptionCodes.lookup(properties.codePepper(), businessId, code.get());
        Optional<Row> found = jdbc.query("select * from redemptions where business_id = ? and code_lookup = ?", RedemptionStore::row, businessId,
                lookup).stream().findFirst();
        if (found.isEmpty()) {
            fail(businessId, staffId, "UNKNOWN_CODE");
            throw new ApiException(HttpStatus.NOT_FOUND, "REDEMPTION_CODE_INVALID", "Invalid code", "This code is not valid at this café.");
        }
        Row r = found.get();
        try {
            checkRedeemable(r);
        } catch (ApiException e) {
            fail(businessId, staffId, e.getCode());
            throw e;
        }
        String token = RedemptionCodes.newProof(random);
        Instant now = RedemptionStore.now();
        Instant proofExpires = now.plus(properties.proofTtl());
        tx.executeWithoutResult(s -> {
            store.supersedeProofs(r.id());
            jdbc.update("""
                    insert into redemption_verifications (id, redemption_id, business_id, staff_user_id, token_hash, created_at, expires_at)
                    values (?, ?, ?, ?, ?, ?, ?)""", UUID.randomUUID(), r.id(), businessId, staffId, RedemptionCodes.sha256(token), Timestamp.from(now),
                    Timestamp.from(proofExpires));
        });
        log.info("Redemption code verified redemptionId={} staff={}", r.id(), staffId);
        return new VerifyResponse(r.id(), r.customerId(), rewards.version(r.rewardVersionId()).summary(r.rewardId()), r.expiresAt(), token,
                proofExpires);
    }

    // ================================================================== staff: redeem (step 2, revalidates everything)

    public Response<RedeemResponse> redeem(GrowLoopPrincipal principal, UUID redemptionId, String token, @Nullable String key,
            RecoveryWorker recovery) {
        IdempotencyStore.requireKey(key);
        UUID businessId = access.businessUser(principal);
        UUID staffId = principal.subjectId();
        String scope = "business:" + businessId + ":staff:" + staffId + ":redeem";
        Claim claim = idempotency.claim(scope, key, IdempotencyStore.fingerprint(redemptionId + "|" + RedemptionCodes.sha256(token)), redemptionId);
        if (!claim.fresh()) {
            if (claim.status() != null && claim.status() >= 400 && claim.body() != null) {
                throw IdempotencyStore.replayedProblem(claim.status(), claim.body());
            }
            return replayRedeem(businessId, redemptionId);
        }
        try {
            Response<RedeemResponse> response = doRedeem(principal, businessId, staffId, redemptionId, token, recovery);
            idempotency.complete(scope, key, response.status(), json.valueToTree(response.body()));
            return response;
        } catch (ApiException e) {
            if (e.isRetryable() || e.getStatus().is5xxServerError()) {
                idempotency.abandon(scope, key);
            } else {
                idempotency.complete(scope, key, e.getStatus().value(), idempotency.problem(e));
            }
            throw e;
        } catch (RuntimeException e) {
            idempotency.abandon(scope, key);
            throw e;
        }
    }

    private Response<RedeemResponse> doRedeem(GrowLoopPrincipal principal, UUID businessId, UUID staffId, UUID redemptionId, String token,
            RecoveryWorker recovery) {
        Row redeeming = tx.execute(s -> {
            Row r = store.lock(redemptionId).filter(x -> x.businessId().equals(businessId)).orElseThrow(RedemptionService::notFound);
            List<Map<String, Object>> proofs = jdbc.queryForList("""
                    select id, staff_user_id, business_id, expires_at, consumed_at, superseded_at from redemption_verifications
                    where token_hash = ? and redemption_id = ?""", RedemptionCodes.sha256(token), redemptionId);
            if (proofs.isEmpty()) {
                throw proofInvalid();
            }
            Map<String, Object> proof = proofs.getFirst();
            boolean valid = proof.get("consumed_at") == null && proof.get("superseded_at") == null
                    && ((Timestamp) proof.get("expires_at")).toInstant().isAfter(Instant.now())
                    && staffId.equals(proof.get("staff_user_id")) && businessId.equals(proof.get("business_id"));
            if (!valid) {
                throw proofInvalid();
            }
            access.businessUser(principal); // role still allowed (from the token)
            rewards.lock(businessId, r.rewardId());
            checkRedeemable(r);
            if (!store.startRedeem(r, (UUID) proof.get("id"), staffId)) {
                throw proofInvalid();
            }
            return store.find(redemptionId).orElseThrow();
        });
        Result consumed = loyalty.consume(redemptionId);
        if (consumed.isOk() && consumed.body() != null) {
            UUID ledgerEntryId = UUID.fromString(consumed.body().path("ledgerEntryId").asString());
            tx.executeWithoutResult(s -> store.finishRedeem(store.lock(redemptionId).orElseThrow(), ledgerEntryId, Actor.STAFF, "DEBIT_CONFIRMED"));
            Row done = store.find(redemptionId).orElseThrow();
            if ("REDEEMED".equals(done.status())) {
                return new Response<>(200, new RedeemResponse(redemptionId, "REDEEMED", done.redeemedAt()), false);
            }
        } else if (consumed.isRejected()) {
            tx.executeWithoutResult(s -> store.needsReview(store.lock(redemptionId).orElseThrow(), "CONSUME_" + consumed.code()));
            throw new ApiException(HttpStatus.CONFLICT, "REDEMPTION_NOT_REDEEMABLE", "Redemption needs review",
                    "The loyalty debit could not be completed. Do not hand over the reward; the redemption has been flagged for review.");
        } else {
            jdbc.update("update redemptions set next_attempt_at = now() where id = ? and status = 'REDEEMING'", redemptionId);
            log.warn("Redemption consume outcome unknown redemptionId={}; recovery will complete it", redeeming.id());
        }
        Row now = store.find(redemptionId).orElseThrow();
        return "REDEEMED".equals(now.status())
                ? new Response<>(200, new RedeemResponse(redemptionId, "REDEEMED", now.redeemedAt()), false)
                : new Response<>(202, new RedeemResponse(redemptionId, "REDEEMING", null), false);
    }

    private Response<RedeemResponse> replayRedeem(UUID businessId, UUID redemptionId) {
        Row r = store.find(redemptionId).filter(x -> x.businessId().equals(businessId)).orElseThrow(RedemptionService::notFound);
        return switch (r.status()) {
            case "REDEEMED" -> new Response<>(200, new RedeemResponse(r.id(), "REDEEMED", r.redeemedAt()), true);
            case "REDEEMING" -> new Response<>(202, new RedeemResponse(r.id(), "REDEEMING", null), true);
            default -> throw stateError(r);
        };
    }

    // ================================================================== business reads

    public BusinessRedemption businessRedemption(GrowLoopPrincipal principal, UUID redemptionId) {
        UUID businessId = access.businessUser(principal);
        Row r = store.find(redemptionId).filter(x -> x.businessId().equals(businessId)).orElseThrow(RedemptionService::notFound);
        return store.businessView(r, principal.hasRole(java.util.Set.of("OWNER", "MANAGER")));
    }

    public Page<BusinessRedemption> businessRedemptions(GrowLoopPrincipal principal, @Nullable String status, @Nullable UUID rewardId,
            @Nullable UUID customerId, @Nullable Instant from, @Nullable Instant to, int page, int size) {
        UUID businessId = access.manager(principal);
        StringBuilder where = new StringBuilder("business_id = ?");
        List<Object> args = new ArrayList<>(List.of(businessId));
        if (status != null) {
            where.append(" and status = ?");
            args.add(status);
        }
        if (rewardId != null) {
            where.append(" and reward_id = ?");
            args.add(rewardId);
        }
        if (customerId != null) {
            where.append(" and customer_id = ?");
            args.add(customerId);
        }
        if (from != null) {
            where.append(" and created_at >= ?");
            args.add(Timestamp.from(from));
        }
        if (to != null) {
            where.append(" and created_at < ?");
            args.add(Timestamp.from(to));
        }
        long total = count(where.toString(), args.toArray());
        args.add(size);
        args.add((long) page * size);
        List<BusinessRedemption> items = jdbc.query("select * from redemptions where " + where + " order by created_at desc, id limit ? offset ?",
                RedemptionStore::row, args.toArray()).stream().map(r -> store.businessView(r, false)).toList();
        return Page.of(items, page, size, total);
    }

    // ================================================================== checks

    /** ADR-009 step 2 checks 4–6 (also used by verify): ISSUED, unexpired, reward still available, limits still satisfied. */
    private void checkRedeemable(Row r) {
        switch (r.status()) {
            case "ISSUED" -> {
            }
            case "EXPIRED" -> throw expired();
            case "REDEEMED" -> throw new ApiException(HttpStatus.CONFLICT, "REDEMPTION_ALREADY_REDEEMED", "Already redeemed",
                    "This reward has already been redeemed.");
            case "REDEEMING" -> throw new ApiException(HttpStatus.CONFLICT, "REDEMPTION_IN_PROGRESS", "Redemption in progress",
                    "This redemption is being completed. Do not hand over the reward until it shows as redeemed.");
            default -> throw notRedeemable("This redemption can no longer be redeemed.");
        }
        if (r.expiresAt() == null || !r.expiresAt().isAfter(Instant.now())) {
            throw expired();
        }
        RewardRow reward = rewards.find(r.businessId(), r.rewardId());
        Eligibility.Rule rule = reward.version().rule(reward.status());
        if (!Eligibility.available(rule, Instant.now())) {
            throw notRedeemable("This reward is no longer available.");
        }
        long mine = count("customer_id = ? and reward_id = ? and id <> ? and status in ('ISSUED', 'REDEEMING', 'REDEEMED')", r.customerId(), r.rewardId(),
                r.id());
        long all = count("reward_id = ? and id <> ? and status in ('ISSUED', 'REDEEMING', 'REDEEMED')", r.rewardId(), r.id());
        if (Eligibility.customerLimitReached(rule, mine) || Eligibility.totalLimitReached(rule, all)) {
            throw notRedeemable("The redemption limit for this reward has been reached.");
        }
    }

    /** ADR-006 link from the projection, and R16: the membership must be ACTIVE. */
    private void requireMembership(GrowLoopPrincipal principal, UUID businessId) {
        List<String> status = jdbc.queryForList("select status from customer_business_links where customer_id = ? and business_id = ?", String.class,
                principal.subjectId(), businessId);
        if (status.isEmpty()) {
            throw Access.linkPending();
        }
        if (!"ACTIVE".equals(status.getFirst())) {
            throw new ApiException(HttpStatus.CONFLICT, "CUSTOMER_MEMBERSHIP_NOT_ACTIVE", "Membership not active",
                    "Your membership at this café is not active.");
        }
    }

    /** ADR-009 rate limit: a business that is locked out after too many failed verifications. */
    private void lockedOut(UUID businessId) {
        Boolean locked = jdbc.queryForObject("select exists (select 1 from verify_lockouts where business_id = ? and locked_until > now())",
                Boolean.class, businessId);
        if (Boolean.TRUE.equals(locked)) {
            metrics.verifyFailure("RATE_LIMITED");
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "VERIFICATION_RATE_LIMITED", "Too many failed attempts",
                    "Too many invalid codes were entered at this café. Try again in a few minutes.");
        }
    }

    /** Records a failed attempt (committed even though the request fails) and locks the business out above the limit. */
    private void fail(UUID businessId, UUID staffId, String reason) {
        metrics.verifyFailure(reason);
        newTx.executeWithoutResult(s -> {
            jdbc.update("insert into verify_failures (id, business_id, staff_user_id, reason, at) values (?, ?, ?, ?, now())", UUID.randomUUID(),
                    businessId, staffId, reason);
            Long recent = jdbc.queryForObject("select count(*) from verify_failures where business_id = ? and at > now() - make_interval(secs => ?)",
                    Long.class, businessId, (double) properties.verifyFailureWindow().toSeconds());
            if (recent != null && recent > properties.verifyFailureLimit()) {
                jdbc.update("""
                        insert into verify_lockouts (business_id, locked_until) values (?, now() + make_interval(secs => ?))
                        on conflict (business_id) do update set locked_until = excluded.locked_until""", businessId,
                        (double) properties.verifyLockout().toSeconds());
                audit.write("STAFF", staffId, businessId, "SECURITY_VERIFY_BRUTE_FORCE", "Business", businessId.toString(),
                        recent + " failed verifications");
                log.warn("SECURITY_VERIFY_BRUTE_FORCE businessId={} failures={}", businessId, recent);
            }
        });
    }

    private Response<?> issuedResponse(Row r, String code, int status, boolean replayed) {
        Row current = store.find(r.id()).orElseThrow();
        return new Response<>(status, new IssuedRedemption(r.id(), "ISSUED", RedemptionCodes.display(code), current.expiresAt(),
                rewards.version(r.rewardVersionId()).summary(r.rewardId())), replayed);
    }

    private long count(String where, Object... args) {
        Long n = jdbc.queryForObject("select count(*) from redemptions where " + where, Long.class, args);
        return n == null ? 0 : n;
    }

    private static UUID customer(GrowLoopPrincipal principal) {
        if (!principal.isCustomer()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied", "A customer token is required.");
        }
        return principal.subjectId();
    }

    private static ApiException holdRejection(@Nullable String code) {
        return switch (code == null ? "" : code) {
            case "INSUFFICIENT_AVAILABLE_BALANCE", "LOYALTY_ACCOUNT_NOT_FOUND" -> new ApiException(HttpStatus.CONFLICT,
                    "INSUFFICIENT_AVAILABLE_BALANCE", "Not enough balance", "You do not have enough stamps or points for this reward yet.");
            case "LOYALTY_TYPE_MISMATCH" -> new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "LOYALTY_TYPE_MISMATCH", "Loyalty type mismatch",
                    "This reward does not match the café's loyalty program.");
            default -> notRedeemable("The reward could not be reserved.");
        };
    }

    private static ApiException stateError(Row r) {
        return switch (r.status()) {
            case "REDEEMED" -> new ApiException(HttpStatus.CONFLICT, "REDEMPTION_ALREADY_REDEEMED", "Already redeemed",
                    "This reward has already been redeemed.");
            case "REDEEMING" -> new ApiException(HttpStatus.CONFLICT, "REDEMPTION_IN_PROGRESS", "Redemption in progress",
                    "This redemption is being completed.");
            case "EXPIRED" -> expired();
            default -> notRedeemable("This redemption can no longer be used.");
        };
    }

    static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "REDEMPTION_NOT_FOUND", "Redemption not found", "No such redemption.");
    }

    private static ApiException expired() {
        return new ApiException(HttpStatus.CONFLICT, "REDEMPTION_EXPIRED", "Code expired", "This code has expired. Ask the customer to request the reward again.");
    }

    private static ApiException notRedeemable(String detail) {
        return new ApiException(HttpStatus.CONFLICT, "REDEMPTION_NOT_REDEEMABLE", "Not redeemable", detail);
    }

    private static ApiException proofInvalid() {
        return new ApiException(HttpStatus.CONFLICT, "VERIFICATION_PROOF_INVALID", "Verification no longer valid",
                "Verify the code again before confirming the redemption.");
    }

    private static ApiException alreadyOpen() {
        return new ApiException(HttpStatus.CONFLICT, "REDEMPTION_ALREADY_OPEN", "Redemption already open",
                "You already have an open redemption for this reward.");
    }

    private static ApiException limitReached() {
        return new ApiException(HttpStatus.CONFLICT, "REWARD_LIMIT_REACHED", "Limit reached", "The redemption limit for this reward has been reached.");
    }
}
