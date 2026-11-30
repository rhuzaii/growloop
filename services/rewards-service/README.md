# rewards-service

**Owner:** Person B · **Port:** 8086 · **Database:** `rewards_db` (user `rewards_svc`, owned exclusively) · **Package:** `com.growloop.rewards`

## Responsibility
Reward catalogue and eligibility, RewardUnlocked per reward, redemption state machine with recovery, codes and verification proofs, in-app reward notifications, loyalty balance and customer-link projections.

Binding decisions: ADR-007, ADR-008, ADR-009, ADR-013. Contracts: `docs/product/04_API_CONTRACTS.md`, `05_EVENT_CONTRACTS.md`.
Contracts: `contracts/rewards/openapi.yaml`, `contracts/rewards/README.md` (eligibility, redemption protocol, recovery, decisions R1–R16), `contracts/events/reward/`.

## Phase 8 addition (customer erasure, ADR-012)
- Consumes `CustomerMembershipStatusChanged`: an `ERASED` link blocks new redemptions; an older version never reactivates it.
- Consumes `CustomerErasureRequested` in one transaction: the customer in-app notifications are deleted, every `ISSUED` redemption starts its release (`RELEASING`, target `CANCELLED`, reason `CUSTOMER_ERASED`) so the recovery worker releases the Loyalty hold (ADR-008), then Rewards confirms through its outbox.
- Once the link is `ERASED`, a late loyalty event is still acknowledged and keeps the balance projection in sequence, but it creates no unlock, no `RewardUnlocked` and no notification, and no new redemption is accepted.
- Redemptions, wallet entries and their history are kept with the pseudonymous customer ID. `RESERVING` and `REDEEMING` redemptions finish through the normal recovery worker; they are not cancelled.

## Phase 8 addition (summary, ADR-011 §8)
- `GET /api/v1/rewards/summary`: OWNER and MANAGER (FULL), STAFF (LIMITED: redemptions they completed, today only).
- Counts only `REDEEMED` redemptions (confirmed Loyalty debit) by `redeemed_at` over today, 7 and 30 business calendar days; every other state is ignored.
- Calendar: `REWARDS_BUSINESS_TIME_ZONE` (default `Asia/Kolkata`).

## Phase 6 note
`LoyaltyBonusAwarded` (entry type BONUS, source ENGAGEMENT) is applied to the balance projection like any other ledger event, so a mission bonus can unlock a reward.

## Phase 5 status (rewards and redemption)
- **Catalogue:** rewards with descriptive types (free item, free add-on, percent or fixed discount: staff apply them, GrowLoop never prices), limits, a validity window and instructions.
  - Lifecycle: DRAFT → ACTIVE ⇄ INACTIVE → ARCHIVED; rewards are never deleted.
  - Immutable versions after activation, guarded by a trigger.
  - The loyalty type must match the café's program; it is checked with Loyalty.
- **Eligibility and unlocks:** consumes `growloop.loyalty.events.v1` (group `rewards-service-v1`) into a non-authoritative balance projection, applied strictly in `accountSequence` order; a gap is transient.
  - Every upward crossing of an active reward's requirement creates one wallet entry, one `RewardUnlocked` (with `rewardId`) and one in-app notification, per reward.
  - A balance drop marks unused entries LAPSED.
- **Redemption (ADR-008):** request → `RESERVING` → Loyalty hold → `ISSUED` with a one-time code → staff verify (2-minute proof bound to staff member and business) → redeem → `REDEEMING` → Loyalty consume → `REDEEMED`.
  - Expiry and cancel go `ISSUED` → `RELEASING` → `EXPIRED` / `CANCELLED`.
  - An unknown Loyalty answer never fails a redemption: it stays in its state for the recovery worker.
- **Codes (ADR-009):** 8 Crockford Base32 characters, valid 15 minutes, stored only as `HMAC-SHA256(REDEMPTION_CODE_PEPPER, businessId:code)`; never logged, stored or put in events.
  - More than 20 failed verifications per café in 5 minutes lock that café out for 5 minutes (`429`).
- **Recovery worker:** leases due `RESERVING` / `REDEEMING` / `RELEASING` rows (`FOR UPDATE SKIP LOCKED`), reads the hold state before acting, retries with backoff (5 s up to 5 min) and records every attempt in `recovery_attempts`.
  - It gives up on reservations after 15 minutes (release first) and sends impossible answers to `NEEDS_REVIEW`.
- **Notifications (ADR-013):** in-app reward unlocked, redeemed and expired.
- **Events published:** `RewardUnlocked`, `RewardRedemptionRequested`, `RewardRedeemed` v1 on `growloop.reward.events.v1` (key customerId) via the outbox.
- **Operations:**
  - metrics on this port only: `growloop.rewards.redemptions.open` / `oldest_age_seconds` (by status), `growloop.rewards.recovery.attempts`, `growloop.rewards.events`, `growloop.rewards.unlocks`, `growloop.rewards.verify.failures`, `growloop.rewards.alerts`, `growloop.rewards.dead_letters`;
  - `make rewards-events`, `make rewards-dead-letters`.
- **History:** redemptions and their transitions are never deleted (triggers).

## Phase 1 status
Foundation only:
- the Spring Boot application, its own datasource, Flyway, and the infrastructure clients it owns (PostgreSQL, Kafka);
- health, liveness and readiness probes;
- Problem Details and correlation IDs (through `platform-common`);
- a deny-all security baseline.

**No business functionality is implemented yet.**

## Phase 2 addition (approved Q1)
Customer-link projection only:
- consumes `growloop.customer.events.v1` (group `rewards-service-v1`);
- inbox table `processed_events`, so duplicate deliveries are skipped;
- `customer_business_links`, an ID-only projection that ignores stale `membershipVersion`s;
- poison messages go to `growloop.customer.events.v1.dlt`.

(Phase 2: no API yet. Phase 5 adds the API above.)

## Configuration
| Variable | Purpose |
|---|---|
| `SERVER_PORT` | HTTP port (default `8086`) |
| `DATABASE_URL` | JDBC URL (default `jdbc:postgresql://localhost:5432/rewards_db`) |
| `DATABASE_USERNAME` | DB user (default `rewards_svc`) |
| `DATABASE_PASSWORD` | DB password, **required, no default** |
| `SPRING_PROFILES_ACTIVE` | `json` for structured ECS logs |
| `SPRINGDOC_ENABLED` | `true` to expose generated `/v3/api-docs` and Swagger UI (default `false`) |
| `KAFKA_BOOTSTRAP_SERVERS` | Kafka brokers (default `localhost:9092`); consumer group `rewards-service-v1` |
| `JWT_ISSUER` | Expected token issuer, **required** |
| `IDENTITY_JWKS_URI` | Identity public keys (default `http://localhost:8081/.well-known/jwks.json`) |
| `REDEMPTION_CODE_PEPPER` | HMAC key for redemption codes, **required** (at least 32 characters; never stored in the database) |
| `LOYALTY_INTERNAL_URI` | Loyalty internal API (default `http://localhost:8085`) |
| `IDENTITY_TOKEN_URI` | Client-credentials token endpoint (default `http://localhost:8081/internal/v1/oauth/token`) |
| `SERVICE_CLIENT_ID` / `SERVICE_CLIENT_SECRET` | Rewards' service client (`rewards-service`; secret from `REWARDS_SERVICE_CLIENT_SECRET`) |
| `REWARDS_RECOVERY_DELAY` / `REWARDS_EXPIRY_DELAY` | Recovery worker and expiry job intervals (defaults `2s`, `30s`) |
| `REWARDS_BUSINESS_TIME_ZONE` | Calendar for the summary windows (default `Asia/Kolkata`) |

## Run and test
```bash
make infra-up                       # PostgreSQL, Kafka, Redis (from the repository root)
make run-rewards                     # runs this service with ONLY its own credentials from .env
curl -s localhost:8086/actuator/health/readiness
./mvnw -pl services/rewards-service -am verify   # unit + Testcontainers integration tests (Docker required)
```

## Rules
- Reads and writes **only** `rewards_db`. It never queries another service's database.
- Never depends on another service module; the Maven Enforcer bans it.
- Data from other services arrives only through its documented REST contracts or Kafka events.
