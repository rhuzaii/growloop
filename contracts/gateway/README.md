# Gateway routing and security contract (v1)

**Owner:** Person A.
**Sources:** `04` §10, ADR-005, ADR-011 §9.

The Gateway handles edge concerns only. **Gateway validation never replaces backend authorization:** every service validates the JWT again and enforces roles and tenant scope itself.

## 1. Ordered route table (first match wins)

| # | Method + path | Target (env var) | Gateway authentication | Rate limit (key, limit) |
|---|---|---|---|---|
| 1 | any `/internal/**`, `/.well-known/**`, `/actuator/**` (except the Gateway's own `/actuator/health/**` and `/actuator/info`) | **none: `404 NOT_FOUND`** | n/a | n/a |
| 2 | `POST /api/v1/auth/login` | identity (`IDENTITY_URI`) | public | IP, 10/min |
| 3 | `POST /api/v1/auth/owner-registrations` | identity | public | IP, 5/hour |
| 4 | `POST /api/v1/auth/staff-activations` | identity | public | IP, 10/hour |
| 5 | `POST /api/v1/auth/customer/otp/request` | identity | public | IP, 5/min |
| 6 | `POST /api/v1/auth/customer/otp/verify` | identity | public | IP, 10/min |
| 7 | `POST /api/v1/auth/refresh`, `/logout`, `/customer/refresh`, `/customer/logout` | identity | public (cookie and CSRF checked by Identity) | IP, 30/min |
| 8 | `GET /api/v1/auth/me`, `POST /api/v1/auth/session/active-business` | identity | **bearer** | sub, 300/min |
| 9 | any other `/api/v1/auth/**` | identity | public | IP, 60/min |
| 10 | `POST /api/v1/businesses/register` | business (`BUSINESS_URI`) | public | IP, 5/hour |
| 11 | `GET /api/v1/businesses/registrations/**`, `GET /api/v1/businesses/public/**` | business | public | IP, 60/min |
| 12 | `/api/v1/businesses/**`, `/api/v1/staff/**` | business | **bearer** | sub, 300/min |
| 13 | `/api/v1/customers/me/purchases/**` | purchase (`PURCHASE_URI`) | **bearer** | sub, 300/min |
| 14 | `/api/v1/customers/**` | customer (`CUSTOMER_URI`) | **bearer** | sub, 300/min |
| 15 | `/api/v1/purchases/**` | purchase | **bearer** | sub, 300/min |
| 16 | `/api/v1/loyalty/**` | loyalty (`LOYALTY_URI`) | **bearer** | sub, 300/min |
| 17 | `POST /api/v1/rewards/redemptions/verify` | rewards (`REWARDS_URI`) | **bearer** | sub, 30/min |
| 18 | `/api/v1/rewards/**` | rewards | **bearer** | sub, 300/min |
| 19 | `/api/v1/engagement/**` | engagement (`ENGAGEMENT_URI`, Phase 6, ADR-015) | **bearer** | sub, 300/min |
| 19 | anything else | **none: `404 NOT_FOUND`** | n/a | n/a |

Routes 13 and 15–18 exist from Phase 2. Their backends deny all requests until their phases.

## 2. JWT validation at the Gateway
- **Algorithm:** RS256 only. Keys come from `IDENTITY_JWKS_URI` (internal network) and are cached; refreshed on an unknown `kid`.
- **Checks:** `iss` equals `JWT_ISSUER`; `aud` contains `growloop-api`; `exp`/`nbf` with 30 s clock skew; `principal_type` is `STAFF` or `CUSTOMER`.
- **Rejected:** service tokens (`principal_type: SERVICE`) on public routes, `401`.
- **Missing or invalid token on a bearer route:** `401 UNAUTHENTICATED` Problem Details. The Gateway does **no role or tenant checks**; those belong to the services.
- **Forwarding:** the `Authorization` header is passed unchanged.

## 3. Headers
- **Stripped from every inbound request:**
  - any `X-Internal-*` and `X-User-*` header;
  - `Forwarded`, `X-Forwarded-*` (Phase 8 configures trusted proxies).
- **`X-Correlation-Id`:**
  - a valid UUID is kept, otherwise a new one is generated;
  - forwarded downstream and echoed in the response;
  - included in the Gateway access log (method, route ID, status, duration, correlation ID; never tokens or cookies).
- **Response headers:**
  - `Cache-Control: no-store` on `/api/v1/auth/**`;
  - `X-Content-Type-Options: nosniff`;
  - `Referrer-Policy: no-referrer`;
  - HSTS is added in deployed environments (Phase 8).

## 4. CORS
- **Origins:** an exact allowlist from `CORS_ALLOWED_ORIGINS` (comma-separated; local: `http://localhost:5173,http://localhost:5174`). No wildcards, no `null`. Credentials are allowed for allowlisted origins only.
- **Methods:** `GET, POST, PUT, PATCH, DELETE, OPTIONS`.
- **Allowed headers:** `Authorization, Content-Type, Idempotency-Key, If-Match, X-Correlation-Id, X-CSRF-Token, X-GrowLoop-App`.
- **Exposed headers:** `X-Correlation-Id, Retry-After, Location, ETag, Idempotent-Replayed`.
- **Preflight max-age:** 600 s.
- **Disallowed origins:** a preflight from a disallowed origin gets `403`, and actual requests get no CORS headers.

## 5. Errors produced by the Gateway

All Gateway errors use the Problem Details format (`contracts/shared/problem-details.schema.json`):

| Situation | Status | `code` |
|---|---|---|
| Unknown route, blocked internal path | `404` | `NOT_FOUND` |
| Missing or invalid bearer token | `401` | `UNAUTHENTICATED` |
| Rate limit exceeded | `429` + `Retry-After` | `RATE_LIMITED` |
| Downstream service unreachable or timed out | `503` + `Retry-After` | `SERVICE_UNAVAILABLE` (`retryable: true`) |

Downstream timeouts: connect 1 s, response 10 s.

## 6. Contract tests (Gateway integration tests)
- **Every route row:** the right target, and the right public or bearer policy.
- **Internal paths:** `/internal/v1/customer-identities/{id}/contact` and `/.well-known/jwks.json` are **unreachable** (`404`), with or without any token.
- **Token rejection:** invalid signature, wrong issuer, wrong audience, expired, `alg=HS256` and service tokens on bearer routes are all rejected.
- **Headers:** spoofed `X-User-*` / `X-Internal-*` headers never reach a service, and the correlation ID is propagated.
- **CORS:** allowlist enforced for both preflight and actual requests.
- **Rate limits:** `429` with `Retry-After` when exceeded.
