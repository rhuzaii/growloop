# Claude Phase Handoff — Phase 2 (Identity, Business and Customer foundation)

- **Project:** GrowLoop
- **Owner:** Joint.
  - Person A: Identity, Gateway, Business, Business Portal.
  - Person B: Customer, customer-link projections, Customer Portal.
  - One developer and approver (ADR-001).
- **Phase and task:** Phase 2 (`07` Phase 2)
- **Branch / commit:** `main`.
  - Contracts in `e6deec9`; CI secret-scan fix in `76df5ad`; implementation in the Phase 2 commit that follows.
- **Contract version:** v1. Phase 2 transcription approved, with C1–C12 and Q1 (C12 approved with Phase 2, OI-8).

## Implemented
- **Identity (A):**
  - Owner registration step 1 and idempotent owner activation (ticket single-use, idempotent per registration).
  - Staff provisioning, one-time activation codes (Crockford `XXXXX-XXXXX`, 72 h, 5 attempts) and staff activation.
  - Argon2id passwords with a policy; login lockout with a generic error.
  - Customer OTP: Redis-HMAC challenges, 5 min, 5 attempts, 30 s cooldown, 5/hour; the development adapter is refused under `prod`.
  - Exactly one identity per mobile number.
  - RS256 access tokens with the ADR-004 claims; JWKS.
  - Rotating refresh sessions stored hashed, family revocation on reuse, CSRF synchronizer plus exact Origin check, `__Secure-` HttpOnly SameSite=Strict cookies.
  - Logout; active-business selection and switching; authoritative role grants.
  - Grant suspension revokes sessions.
  - Client-credentials service tokens with `aud` and scopes; internal endpoints protected by scope; customer contact lookup (OI-1).
  - Append-only audit log.
- **Gateway (A):** every rule in `contracts/gateway/README.md`:
  - ordered routes;
  - JWT validation via JWKS;
  - Redis rate limits (`429` Problem Details with `Retry-After`);
  - strict CORS;
  - header stripping;
  - correlation IDs and access log;
  - `404`/`401`/`503` as Problem Details;
  - internal paths never routed.
- **Business (A):**
  - **Registration:** a durable workflow (`PENDING_IDENTITY → COMPLETED`; `COMPENSATING → FAILED` releases the slug; `STUCK` with hourly reconciliation), recovery worker (`SKIP LOCKED`), encrypted ticket wiped at the terminal state, idempotency key.
  - **Business identifiers:** `businessCode` (`CAF-10001…`), unique join slugs.
  - **Profile:** ETag/If-Match; join slug and status are owner only.
  - **QR join link.**
  - **Staff directory:** durable identity operations (add, code, role, suspend/reactivate) and lazy activation reconciliation (C2).
  - **Permissions:** ADR-011 §3 role rules, with the business taken from the token only.
- **Customer (B):**
  - Authenticated join (customerId = `sub`).
  - Verified mobile number from Identity, never from the client.
  - Idempotent memberships, consents and preferences, profile merge updates.
  - `CustomerRegistered` v1 through the transactional outbox; topic and DLT created by Customer.
- **Purchase / Loyalty / Rewards (B, Q1):** customer-link projection only:
  - inbox deduplication;
  - version-guarded upsert;
  - DLT for poison messages;
  - no business logic, and the APIs still deny all requests.
- **`platform-common`:** shared technical helpers only:
  - JWT validators, converter and principal;
  - Problem Details security handlers;
  - service-token provider;
  - HTTP client with timeouts;
  - outbox writer and relay, inbox store, envelope parser, Kafka DLT error handling.
- **Business Portal (A):**
  - registration with status polling;
  - sign-in, business selection and switching, staff activation;
  - protected dashboard with the QR join link (copy/download);
  - staff management (add, activation code shown once, role changes, revoke and restore access);
  - settings (profile, join link, status).
- **Customer Portal (B, mobile-first):**
  - QR join (café landing, then phone, then OTP; new customers get a profile form with separate terms and marketing consent; existing customers auto-join);
  - returning-customer sign-in;
  - protected home and profile (read-only verified number, marketing consent).
- **Both portals:** access token in memory only, CSRF token in `localStorage`, single-flight refresh serialized by Web Locks, one refresh-and-retry on `401`, types generated from the contracts.
- **Developer experience:**
  - `.env.example` Phase 2 variables;
  - `init-env.sh` upgrade mode (macOS bash 3.2 compatible);
  - `make run-*` passing each service only its own secrets;
  - README "Try the Phase 2 journeys".

## Database migrations
| Service | Migration | Tables |
|---|---|---|
| identity | `V1__identity_schema.sql` | identities (unique staff email, unique customer mobile), owner_registration_tickets, role_grants, staff_activation_codes, refresh_sessions, internal_operations, audit_log (append-only trigger) |
| business | `V1__business_schema.sql` | businesses (+ `business_code_seq`, live-slug unique index), business_registrations, staff_directory, identity_operations, idempotency_records, audit_log |
| customer | `V1__customer_schema.sql` | customers (id = identity sub), customer_memberships (unique pair), communication_preferences, consent_records, outbox_events, audit_log |
| purchase, loyalty, rewards | `V1__customer_link_projection.sql` | processed_events, customer_business_links |

## API/event contract changes
- Implemented exactly as `contracts/identity|business|customer/openapi.yaml`, `contracts/gateway/README.md` and `contracts/events/customer/CustomerRegistered.v1.schema.json` (approved C1–C11, Q1).
- **C12 (approved, OI-8):** owner-activation response adds `email` and `displayName` (additive, internal).

## Tests and exact results (2026-11-28)
| Command | Result |
|---|---|
| `make ci` (contracts, lint, typecheck, Vitest, builds, `./mvnw verify`) | exit 0 |
| Backend unit + integration | **89 tests, 0 failures**: platform-common 16, gateway 11 (9 contract IT), identity 27, business 16, customer 7, purchase/loyalty/rewards 4 each |
| Frontend Vitest | Business Portal 14, Customer Portal 12, all pass |
| Contract validation | 3 JSON Schemas, 18 example checks, 4 OpenAPI documents valid |
| Playwright E2E against the real stack | 4/4: owner onboarding → staff activation → staff sign-in (incl. reload restore, sign-out); customer QR join → OTP → profile → home (incl. reload, re-login) |
| Manual `curl` journey through the Gateway | all steps as expected (see the final report) |

## Security and failure cases checked (automated)
- **Tokens:** invalid signature, expired, wrong audience, wrong issuer, `HS256` and service tokens on user endpoints all rejected (Identity and Gateway).
- **Authorization:** unauthorized role; unscoped staff token; customer on staff APIs; staff on customer APIs.
- **Tenant isolation:** cross-business staff access (`404`, no data); customer A cannot see customer B.
- **OTP:** expiry, 5-attempt limit, single use, cooldown suppression, wrong number for a challenge.
- **Identities:** a duplicate mobile gives one identity; a pending staff identity cannot be taken over through owner registration.
- **Sessions:** refresh rotation and reuse detection (family revoked), CSRF token and Origin enforcement, logout.
- **Activation codes:** invalid, reused, and invalidated after 5 failures.
- **Internal API:** called without a token, with a user token, or with the wrong scope; and through the Gateway (`404`).
- **Registration:** outage, timeout, definitive rejection with compensation, STUCK then recovery, concurrent duplicates.
- **Events:** duplicate `CustomerRegistered` deliveries, stale versions, poison messages to the DLT.
- **Hygiene:** append-only audit logs; no personal data in event payloads; no MSW code in production bundles.

## Known limitations / follow-up
- Development signing keys are ephemeral (regenerated on Identity restart, so existing sessions end). Production requires `JWT_PRIVATE_KEY_PATH` (Phase 8).
- No real SMS provider: development fixed-code OTP only (OI-3).
- The common-password list is small (MVP). Extend it before production.
- Gateway rate limiting fails open if Redis is unavailable (logged); Identity's own lockout and OTP limits still apply.
- A disallowed CORS Origin gets a bare `403` from the CORS filter, without a Problem Details body.
- The Customer Portal shows café names for memberships only for cafés joined on that device; memberships carry IDs only. A name lookup needs a later contract addition.
- The outbox relay preserves order within one instance (`SKIP LOCKED`); multi-instance ordering per key is revisited in Phase 8.
- Shutdown noise in test logs: outbox and Lettuce reconnect messages after containers stop.
- CI does not run the Playwright E2E tests yet; they need the full stack, planned for Phase 6.

**READY_FOR_INTEGRATION:** YES. All Phase 2 completion criteria are met; C12 approved (OI-8). **Phase 3 has not started.**
