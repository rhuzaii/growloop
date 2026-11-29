# Phase 0 — Shared Decision Log

> **Status:** Phase 0 decisions approved by the project owner on 2026-11-28. One developer delivers Person A and Person B (ADR-001), so "owner" below is the workstream that implements the decision. The original blank log is in commit `4108192`.

## 1. Original decisions D-01 … D-15

| ID | Decision required | Proposed default (original) | Final decision / owner / date |
|---|---|---|---|
| D-01 | Java and Spring Boot exact versions | Java 21; one pinned Spring Boot 3.x | **Changed.** Java 21; **Spring Boot 4.1.x + Spring Cloud 2025.1.x (from 2025.1.2)**. Candidate pin 4.1.3 + 2025.1.5, re-verified and pinned at the start of Phase 1. ADR-014. Owner: A (root build). 2026-11-28 |
| D-02 | Build structure | Maven multi-module monorepo; independently runnable Spring Boot apps | **Approved as proposed.** No shared domain module; `platform-common` for technical helpers only. `08`, ADR-014. Owner: A. 2026-11-28 |
| D-03 | Business registration orchestration | Identity creates identity; Business creates business via explicit orchestration/compensation | **Changed.** Identity is a leaf. **Business coordinates** a durable registration workflow (`PENDING_IDENTITY → COMPLETED / COMPENSATING → FAILED / STUCK`) after the owner first creates a pending identity in Identity (`POST /auth/owner-registrations`). Activation is idempotent; compensation only on definitive rejection. ADR-002. Owner: A. 2026-11-28 |
| D-04 | Customer identity and OTP boundary | Identity owns credentials/OTP; Customer owns profile and association | **Approved, detailed.** Identity OTP request/verify (find-or-create one identity per mobile number); authenticated `POST /customers/register`; **customerId = Identity `sub`**. ADR-003. Owners: A (Identity), B (Customer). 2026-11-28 |
| D-05 | Customer auth MVP | Mobile OTP; dev OTP adapter locally; real provider before production | **Approved.** Dev fixed-code adapter that cannot start under `prod`; production SMS provider is open item OI-3 (before Phase 8). ADR-003. Owner: A. 2026-11-28 |
| D-06 | Business/staff auth MVP | Email/password with secure hashing | **Approved.** Staff set their own password with a one-time activation code; the password never passes through Business. ADR-002, ADR-005. Owner: A. 2026-11-28 |
| D-07 | JWT claims | iss, aud, sub, iat, exp, jti, authorities; avoid PII | **Approved with additions:** `nbf`, `auth_time`, `principal_type`, single-role `authorities`, staff `business_id` (active business). No `business_ids` list. RS256 + JWKS. ADR-004, ADR-005. Owner: A. 2026-11-28 |
| D-08 | Membership authorization | Resolve trusted membership; never trust browser businessId | **Approved, detailed.** Identity role grants are authoritative. Explicit active-business selection/switching (`POST /auth/session/active-business`). Customer business context verified against the customer-link projection. ADR-004, ADR-006. Owners: A + B. 2026-11-28 |
| D-09 | Loyalty redemption consistency | Loyalty idempotent reserve/consume/release; Rewards owns lifecycle | **Approved with modification:** hold/consume/release keyed by `redemptionId`; Rewards states incl. **`REDEEMING`**; `REDEEMED` only after Loyalty confirms the debit; recovery worker; Loyalty never auto-releases. ADR-008. Owner: B. 2026-11-28 |
| D-10 | Event delivery | Transactional outbox + consumer inbox/idempotency | **Approved, detailed.** Outbox and inbox rules, DLT, bounded retries, readiness handling. ADR-006, `05` §4. Owners: A + B. 2026-11-28 |
| D-11 | Initial loyalty mode | One active program per business, stamps or points | **Approved with modification:** immutable program versions, append-only ledger, documented precision, rounding, reversal, partial-refund (deferred) and deactivation rules. ADR-010. Owner: B. 2026-11-28 |
| D-12 | Notification channel | Defer until core loop | **Approved with modification:** external channel still deferred to Phase 7 (OI-4), but **basic reward notifications are delivered in-app in Phase 5**. ADR-013. Owners: B (Rewards, Customer Portal). 2026-11-28 |
| D-13 | Local ports and service names | Record in docker-compose and README files | **Approved:** see §3. Owner: A (Compose); each service README. 2026-11-28 |
| D-14 | Frontend conventions | React + TS + Vite; one styling approach | **Approved:** React, TypeScript (strict), Vite, Tailwind CSS, TanStack Query, React Router, MSW (dev-only), openapi-typescript, Vitest, Testing Library, Playwright. ADR-014. Owners: A + B. 2026-11-28 |
| D-15 | API error format | RFC 7807 Problem Details + code + correlationId | **Approved** with the optional `retryable` field added. `04` §3. Owners: A + B. 2026-11-28 |

## 2. Phase 0 architecture decisions A1 … A14

| ID | Decision | Outcome | ADR |
|---|---|---|---|
| A1 | Single-developer delivery model | Approved | ADR-001 |
| A2 | Phase plan | Approved with modification (basic reward notifications kept in the MVP) | ADR-001, ADR-013 |
| A3 | Identity as leaf; Business coordinates registration and staff | Approved with modification (durable, recoverable workflow) | ADR-002 |
| A4 | Customer OTP and identity | Approved | ADR-003 |
| A5 | JWT claims | Approved with modification (explicit active-business selection/switching) | ADR-004 |
| A6 | Customer–business link propagation | Approved with modification (outbox, inbox, readiness handling, retry safety) | ADR-006 |
| A7 | Reward unlock ownership | **Recommendation changed:** Rewards owns eligibility and emits `RewardUnlocked` per `rewardId` | ADR-007 |
| A8 | Redemption/debit consistency | Approved with modification (`REDEEMING` state, recovery) | ADR-008 |
| A9 | Redemption codes and verification | Approved with modification (verification proof, full revalidation) | ADR-009 |
| A10 | Token, session and edge security | Approved with modification (CSRF, strict CORS, secure cookies, reuse detection) | ADR-005 |
| A11 | Loyalty program model | Approved with modification (money, rounding, reversal, refunds, deactivation documented) | ADR-010 |
| A12 | Cross-cutting conventions | Approved with modification (account deletion kept as a production requirement) | ADR-011, ADR-012 |
| A13 | Documentation consolidation | Approved (kit committed as delivered in `4108192`, then consolidated) | — (see `PRD_CHANGE_REGISTER.md` §3) |
| A14 | Technology versions | Approved with modification (Boot 4.1.x + Cloud 2025.1.x, verified) | ADR-014 |

## 3. Local ports, service names, databases and environment variables (D-13)

| Service / app | Docker service name | Local port | Database (own credentials) | Kafka consumer group |
|---|---|---|---|---|
| API Gateway | `api-gateway` | 8080 | — | — |
| Identity | `identity-service` | 8081 | `identity_db` | `identity-service-v1` |
| Business | `business-service` | 8082 | `business_db` | — |
| Customer | `customer-service` | 8083 | `customer_db` | `customer-service-v1` |
| Purchase | `purchase-service` | 8084 | `purchase_db` | `purchase-service-v1` |
| Loyalty | `loyalty-service` | 8085 | `loyalty_db` | `loyalty-service-v1` |
| Rewards | `rewards-service` | 8086 | `rewards_db` | `rewards-service-v1` |
| Business Portal | — (Vite dev server) | 5173 | — | — |
| Customer Portal | — (Vite dev server) | 5174 | — | — |
| PostgreSQL | `postgres` | 5432 | one instance, six databases, six users | — |
| Kafka (KRaft) | `kafka` | 9092 | — | — |
| Redis | `redis` | 6379 | — | — |

**Environment variable names** (names only; never commit values; `.env.example` holds placeholders):
- **Common:** `SPRING_PROFILES_ACTIVE`, `SERVER_PORT`, `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD`, `KAFKA_BOOTSTRAP_SERVERS`, `JWT_ISSUER`, `JWT_AUDIENCE`, `IDENTITY_JWKS_URI`.
- **Callers of internal APIs:** `IDENTITY_TOKEN_URI`, `SERVICE_CLIENT_ID`, `SERVICE_CLIENT_SECRET`.
- **Gateway:** `CORS_ALLOWED_ORIGINS`, `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`, `<SERVICE>_URI` per route target.
- **Identity:** `JWT_PRIVATE_KEY_PATH`, `JWT_KEY_ID`, `OTP_SENDER` (`dev-fixed-code` | provider), `GROWLOOP_DEV_OTP` (dev only), `IDENTITY_HMAC_KEY` (OTP challenges and activation codes; **[Phase 2]** replaces the planned `OTP_HMAC_KEY` name), `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`, `CORS_ALLOWED_ORIGINS` (Origin checks), `BUSINESS_SERVICE_CLIENT_SECRET_SHA256`, `CUSTOMER_SERVICE_CLIENT_SECRET_SHA256` (**[Phase 2]** hashed client secrets, one variable per client instead of `SERVICE_CLIENTS_CONFIG`).
- **Business:** `IDENTITY_INTERNAL_URI`, `REGISTRATION_TICKET_ENCRYPTION_KEY`, `CUSTOMER_PORTAL_BASE_URL` (join URL).
- **Customer:** `BUSINESS_PUBLIC_URI`, `CUSTOMER_TERMS_VERSION` (**[Phase 2]** current terms version).
- **Local `.env` only:** `BUSINESS_SERVICE_CLIENT_SECRET`, `CUSTOMER_SERVICE_CLIENT_SECRET` (passed to each service as its own `SERVICE_CLIENT_SECRET` by `make run-*`).
- **Purchase:** `PURCHASE_MAX_AMOUNT`.
- **Rewards:** `LOYALTY_INTERNAL_URI`, `REDEMPTION_CODE_PEPPER`.

## 4. Open items (not blocking Phase 1 unless stated)

| ID | Item | Recommendation | Needed before |
|---|---|---|---|
| OI-1 | How Customer Service gets the customer's verified mobile number | **Resolved 2026-11-28 by the project owner: internal lookup.** `GET /internal/v1/customer-identities/{customerId}/contact` on Identity, service token scope `identity.customer-contact`, called at first profile creation. ADR-003, ADR-005, `04` §6 and §11. | Done |
| OI-2 | Retention period for financial, loyalty and audit records after erasure | Product owner / legal to decide | Phase 8 |
| OI-3 | Production SMS/OTP provider | Choose with notification channel review | Phase 8 (production) |
| OI-4 | External notification channel (email, SMS or WhatsApp) | Decide at Phase 7 start | Phase 7 |
| OI-5 | When machine-readable contracts (OpenAPI YAML, JSON Schemas, example fixtures) are written | **Resolved 2026-11-28 by the project owner: per phase.** v1 is frozen in `04`/`05`. `contracts/shared/*` (error, event envelope) is the first Phase 1 task. Each service's OpenAPI and its event schemas and examples are written at the start of the phase that implements them, before any code, and must match `04`/`05`. | Done |
| OI-6 | npm vs pnpm workspaces | **Resolved 2026-11-28 (Phase 1): pnpm 12.23.0 workspaces** (`contracts`, `frontend/*`), pinned via `packageManager` and corepack. Strict lockfile, no phantom dependencies, cached CI installs, `--filter` per portal. No compatibility issue found. pnpm's minimum-release-age supply-chain guard stays fully enabled (no exclusions). ADR-014. | Done |
| OI-8 | [Phase 2] C12: `POST /internal/v1/owner-activations` also returns `email` and `displayName` (additive, internal) so Business can create the owner's staff-directory row | **Resolved 2026-11-28 by the project owner: C12 approved** with Phase 2. Recorded in `contracts/identity/openapi.yaml` and `04` | Phase 2 |
| OI-7 | Confirm Boot 4.1 OSS support dates and Java 21 support from official sources | **Resolved 2026-11-28 (Phase 1).** spring.io generations API: Boot 4.1.x open-source support until **2027-07-31**, commercial until 2028-07-31; Spring Cloud 2025.1.x linked to Boot 4.0.x/4.1.x, open-source support until 2027-07-31. Boot 4.1.3 system requirements: Java 17 up to and including Java 27, so Java 21 is supported. Pinned **Boot 4.1.3 + Cloud 2025.1.5**. ADR-014. | Done |
| OI-9 | [Phase 3] Purchase contract decisions D1–D9: D1 event name `PurchaseCreated` (no `PurchaseCompleted`); D2 staff "today" = Asia/Kolkata calendar day; D3 customer summary fields `null` until Phase 4; D4 `ids` lookup on `GET /customers`; D5 codes `CUSTOMER_MEMBERSHIP_NOT_ACTIVE`, `SEARCH_TERM_TOO_SHORT`; D6 additive cancellation fields; D7 `/purchases/summary` and `/customers/summary` moved to Phase 6; D8 full cancellation of any `COMPLETED` purchase, no time limit; D9 description or items required (ADR-010) | **Resolved 2026-11-28 by the project owner: all approved.** Recorded in `contracts/purchase`, `contracts/customer`, `contracts/events/purchase`, `04` and `05`. Two representation-only fixes during implementation (no behaviour change): explicit `BusinessCustomer` discriminator mapping; `CreatePurchaseRequest` rule moved from `anyOf` to its description (see `docs/handoffs/phase-3.md`) | Phase 3 |
| OI-10 | [Phase 4] Loyalty decisions L1–L12: L1 consume `PurchaseCreated` (no `PurchaseCompleted`); L2 holds and `LoyaltyRedeemed` move to Phase 5; L3 customer summary projection built in Phase 4; L4 endpoints preview/accounts/transactions/ledger and summary now; L5 adjustments included; L6 new error codes; L7 outcome `NOTHING_TO_AWARD` replaces `NOT_ELIGIBLE` plus cancellation outcomes; L8 versioning rules (draft in place, immediate versions, status history, no retroactive awards); L9 ADR-010 entry types plus loyaltyType; L10 no earning caps (PRD defines none); L11 metrics on the service port, alert-only reconciliation, `make loyalty-dead-letters`; L12 server-side progress against `rewardThreshold` | **Resolved 2026-11-28 by the project owner: all approved.** Recorded in `contracts/loyalty`, `contracts/events/loyalty`, `04`, `05` | Phase 4 |
| OI-11 | [Phase 5] Rewards decisions R1–R16: R1 descriptive reward types, discount fields, category, instructions, no image; R2 DRAFT/ACTIVE/INACTIVE/ARCHIVED, no delete; R3 immutable reward versions; R4 wallet of unlocked instances with derived statuses; R5 no zero-cost rewards; R6 eligibility hints; R7 hold API details and `LoyaltyRedeemed`; R8 `rewards-service` client in Identity configuration plus env vars; R9 verify normalization and failure counting; R10 internal Loyalty program-type read; R11 in-app reward notifications built in Phase 5 (ADR-013 confirmed, inside Rewards, no Notification Service); R12 rewards summary stays Phase 6; R13 redemption history and filters; R14 new error codes; R15 QR code with the `qrcode` library; R16 ACTIVE membership required | **Resolved 2026-11-29 by the project owner: all approved.** Recorded in `contracts/rewards`, `contracts/loyalty`, `contracts/events/reward`, `04`, `05`, `PRD_CHANGE_REGISTER` P-25–P-28 | Phase 5 |
| OI-12 | [Phase 6] Gamification: ADR-015 G1–G16 (new Engagement Service, port 8087, `engagement_db`; engagement before the hardening phase, which moves to Phase 8; outcomes as Loyalty `BONUS` entries via an internal bonus API) and contract decisions E1–E12 (business time zone default Asia/Kolkata; a visit is a local day with a qualifying purchase; five mission types; derived progress; completion exactly once; 24-hour late-event grace; cancellations correct incomplete progress and current streaks only; streak runs with allowed gap; badges once; append-only achievements; bonus worker; security) | **Resolved 2026-11-29 by the project owner: all approved.** Recorded in ADR-015, `contracts/engagement`, `contracts/events/engagement`, `contracts/loyalty`, `03`, `04`, `05`, `07`, PRD change register P-29 | Phase 6 |

## Approval

- Project owner (Person A and Person B workstreams): approved decisions A1–A14 with modifications, 2026-11-28 (chat approval). OI-1 resolved (internal lookup) and OI-5 resolved (per phase), 2026-11-28.
- Contract version approved: **v1 (Phase 0 revision)**. API contract `04` and event contract `05` frozen as of 2026-11-28.
