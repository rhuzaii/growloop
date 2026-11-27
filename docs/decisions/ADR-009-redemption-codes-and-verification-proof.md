# ADR-009 — Redemption codes, two-step verification and verification proof

- **ADR ID:** ADR-009
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (Rewards: Person B; Business Portal verification UI: Person A)
- **Decision covered:** A9 (approved with modification: a short-lived verification proof bound to the staff member and business; every condition revalidated at final redemption)
- **Areas:** authentication/security, transaction consistency

## Context

`04`/`06` require codes that are high-entropy, time-limited, single-use and stored hashed, but specify no format, lifetime, rate limits or verification steps. PRD §5.6 describes staff *verifying* a code (step 4) and the reward then being *marked redeemed* (step 6). The PRD also requires redemption limits and availability, which are missing from the original contract.

## Decision

### Code
- **8 characters** from the Crockford Base32 alphabet `0123456789ABCDEFGHJKMNPQRSTVWXYZ` (no I, L, O or U), giving 32⁸ ≈ 1.1 × 10¹² possibilities. Generated with `SecureRandom`.
- Displayed as `XXXX-XXXX` and also as a QR code in the Customer Portal. The QR contains **only the code**: no URL, token or customer data.
- **Input normalization:** convert to upper case, remove spaces and hyphens, map `O → 0` and `I`/`L → 1`.
- **Storage:** only `code_lookup = HMAC-SHA256(REDEMPTION_CODE_PEPPER, businessId + ":" + normalizedCode)` is stored, with a unique index on `(business_id, code_lookup)`. The pepper is a secret held outside the database, so a leaked database cannot be brute-forced offline. A collision on generation means generate again.
- The plain code is returned **once**, in the response that issues it (ADR-008). It is never stored, logged or put in events.
- **Lifetime:** 15 minutes from `ISSUED`.
- At most **one open (`RESERVING` / `ISSUED` / `REDEEMING`) redemption per customer per reward**, enforced by a partial unique index.

### Reward limits and availability (PRD §5.6)
New reward fields:
- `perCustomerLimit` (integer ≥ 1, or `null` for unlimited);
- `totalLimit` (integer ≥ 1, or `null`);
- `validFrom`, `expiresAt` (UTC, optional);
- `active`.

Both limits count redemptions in `ISSUED`, `REDEEMING` and `REDEEMED`. They are checked when a redemption is **requested** and again at **redeem**.

### Step 1 — verify (no state change)
`POST /api/v1/rewards/redemptions/verify` `{code}`, by `ROLE_OWNER`, `ROLE_MANAGER` or `ROLE_STAFF`, with the business-scoped token (ADR-004).
- The lookup is limited to `business_id` from the token. A code from another business behaves exactly like an invalid code.
- Success (`200`): `{redemptionId, customerId, reward {rewardId, name, description, requiredBalance, loyaltyType}, expiresAt, verificationToken, verificationExpiresAt}`.
  - The customer's name is **not** in Rewards. The Business Portal gets it from Customer Service (`GET /api/v1/customers/{customerId}`, permission-filtered per ADR-011), so Rewards holds no personal data.
- Errors (Problem Details):
  - `404 REDEMPTION_CODE_INVALID` (unknown, or another business's code);
  - `409 REDEMPTION_EXPIRED`;
  - `409 REDEMPTION_ALREADY_REDEEMED`;
  - `409 REDEMPTION_IN_PROGRESS` (`REDEEMING`);
  - `409 REDEMPTION_NOT_REDEEMABLE` (cancelled, failed, reward deactivated, limit reached).
  - None of these return any customer data.
- **Verification proof:**
  - `verificationToken` is 256-bit random and stored as a SHA-256 hash in `redemption_verifications(id, redemption_id, staff_user_id, business_id, created_at, expires_at, consumed_at)`.
  - It is valid for **2 minutes**, single-use, and **bound to** the redemption, the staff user (`sub`) and the business (`business_id`).
  - A new verify call for the same redemption invalidates earlier unconsumed proofs.

### Step 2 — redeem (final, revalidates everything)
`POST /api/v1/rewards/redemptions/{redemptionId}/redeem` `{verificationToken}` + `Idempotency-Key`, same roles. Every check below runs in the transaction that performs `ISSUED → REDEEMING` (ADR-008):
1. The proof exists for this `redemptionId`, its hash matches, it is not consumed and not expired.
2. The proof's `staff_user_id` equals the token's `sub` **and** its `business_id` equals the token's `business_id`.
3. The caller still has an allowed role, taken from the token.
4. The redemption belongs to that business, is `ISSUED`, and `expires_at > now`.
5. The reward is still `ACTIVE` and inside its validity window.
6. `perCustomerLimit` and `totalLimit` are still satisfied.
7. The proof is marked consumed and the state changes by a conditional update. **Either everything commits or nothing does.**

Failures: `409 VERIFICATION_PROOF_INVALID` (stale, used, wrong staff or wrong business) or the specific redemption error above. The response is `200 REDEEMED` or `202 REDEEMING` per ADR-008.

### Rate limiting and abuse detection
- Gateway: 30 verify calls per minute per staff `sub` (ADR-005).
- Rewards: more than 20 failed verifications for one business within 5 minutes → `429 VERIFICATION_RATE_LIMITED` for that business for 5 minutes, plus a `SECURITY_VERIFY_BRUTE_FORCE` audit record. Attempts are counted in the Rewards database with no code values.
- Expected effort to guess a valid code: about 10¹² possibilities × few live codes ÷ rate limit makes it infeasible within a 15-minute lifetime.

## Consequences

- Staff see the reward and confirm the right customer before the irreversible step, matching PRD §5.6.
- A stolen or replayed verify response cannot be used by another staff member or another business, or after 2 minutes.
- `04` §9 changes: the redeem endpoint, reward limit fields and the status endpoint are added. Original single-step `verify` semantics are replaced.

## Contract updates required
- [x] API contract (`04` §9)
- [x] Data ownership (`06`: verification table)
- [x] Security contract (`06` §6)
