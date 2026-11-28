package com.growloop.identity.service;

import com.growloop.identity.api.Dtos.OtpRequestResponse;
import com.growloop.identity.config.IdentityProperties;
import com.growloop.identity.persistence.IdentityEntity;
import com.growloop.identity.persistence.IdentityRepository;
import com.growloop.platform.web.ApiException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Customer OTP (ADR-003). Challenges live in Redis as HMACs (never the code), keyed by an otpRequestId, with a
 * 5-attempt limit, 5-minute TTL, 30 s resend cooldown and 5 requests/hour per number. Responses never reveal whether
 * a number is registered.
 */
@Service
public class OtpService {

    private static final String PREFIX = "identity:otp:";

    private final StringRedisTemplate redis;
    private final IdentityProperties properties;
    private final OtpSender sender;
    private final IdentityRepository identities;
    private final TransactionTemplate tx;
    private final AuditLog audit;

    public OtpService(StringRedisTemplate redis, IdentityProperties properties, OtpSender sender,
            IdentityRepository identities, TransactionTemplate tx, AuditLog audit) {
        this.redis = redis;
        this.properties = properties;
        this.sender = sender;
        this.identities = identities;
        this.tx = tx;
        this.audit = audit;
    }

    public OtpRequestResponse request(String mobileNumber) {
        IdentityProperties.Otp otp = properties.otp();
        Instant now = Instant.now();
        UUID requestId = UUID.randomUUID();
        String numberKey = Secrets.hmacHex(properties.hmacKey(), "mobile:" + mobileNumber);
        Long hourly = redis.opsForValue().increment(PREFIX + "hourly:" + numberKey);
        if (hourly != null && hourly == 1) {
            redis.expire(PREFIX + "hourly:" + numberKey, java.time.Duration.ofHours(1));
        }
        Boolean cooldownFree = redis.opsForValue().setIfAbsent(PREFIX + "cooldown:" + numberKey, "1", otp.resendCooldown());
        boolean allowed = Boolean.TRUE.equals(cooldownFree) && hourly != null && hourly <= otp.maxRequestsPerHour();
        if (allowed) {
            String code = sender.generateCode();
            String key = PREFIX + "req:" + requestId;
            redis.opsForHash().putAll(key, Map.of(
                    "number", numberKey,
                    "code", Secrets.hmacHex(properties.hmacKey(), "otp:" + requestId + ":" + code),
                    "attempts", "0"));
            redis.expire(key, otp.ttl());
            sender.send(mobileNumber, code);
        }
        // Identical response whether or not a code was sent (limits, unknown numbers).
        return new OtpRequestResponse(requestId, now.plus(otp.ttl()), now.plus(otp.resendCooldown()));
    }

    /** Verifies the code and returns the single customer identity for the number (found or created). */
    public IdentityEntity verify(UUID requestId, String mobileNumber, String code) {
        String key = PREFIX + "req:" + requestId;
        Map<Object, Object> challenge = redis.opsForHash().entries(key);
        if (challenge.isEmpty()) {
            throw invalid();
        }
        long attempts = redis.opsForHash().increment(key, "attempts", 1);
        String numberKey = Secrets.hmacHex(properties.hmacKey(), "mobile:" + mobileNumber);
        boolean numberMatches = Secrets.constantTimeEquals(numberKey, (String) challenge.get("number"));
        boolean codeMatches = Secrets.constantTimeEquals(
                Secrets.hmacHex(properties.hmacKey(), "otp:" + requestId + ":" + code), (String) challenge.get("code"));
        if (attempts > properties.otp().maxAttempts() || !numberMatches || !codeMatches) {
            if (attempts >= properties.otp().maxAttempts()) {
                redis.delete(key);
            }
            throw invalid();
        }
        redis.delete(key);
        return findOrCreateCustomer(mobileNumber);
    }

    private IdentityEntity findOrCreateCustomer(String mobileNumber) {
        try {
            return tx.execute(status -> identities.findCustomerByMobile(mobileNumber).map(existing -> {
                existing.setMobileVerifiedAt(Instant.now());
                return existing;
            }).orElseGet(() -> {
                IdentityEntity created = identities.saveAndFlush(IdentityEntity.customer(mobileNumber));
                audit.record("CUSTOMER", created.getId(), null, "CUSTOMER_IDENTITY_CREATED", "IDENTITY", created.getId(), null);
                return created;
            }));
        } catch (DataIntegrityViolationException concurrentCreate) {
            // Two verifications raced for the same number: the unique index kept exactly one identity.
            return identities.findCustomerByMobile(mobileNumber).orElseThrow(() -> concurrentCreate);
        }
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "OTP_INVALID", "Invalid code",
                "The code is invalid or has expired. Request a new code.");
    }
}
