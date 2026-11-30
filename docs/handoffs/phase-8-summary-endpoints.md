# Claude Phase Handoff — Phase 8 (summary endpoints for customer, purchase, rewards)

- **Project:** GrowLoop
- **Owner:** Person B (Customer, Purchase, Rewards services and their contracts). Person A consumes the endpoints in the Business Portal dashboard.
- **Phase / task:** Phase 8, first work package: the `GET .../summary` endpoints of ADR-011 §8 that were deferred by Phase 3 D7 and Phase 5 R12.
- **Branch / commit:** `feat/phase8-summary-endpoints` (pull request to `main`, not merged).
- **Contract version:** v1, additive only (three new paths and their schemas; nothing existing changed).

## Implemented

| Endpoint | Roles | Response |
|---|---|---|
| `GET /api/v1/customers/summary` | OWNER, MANAGER. STAFF, customers and service tokens get `403`. | `{timeZone, totalCustomers, newLast7Days, newLast30Days}` |
| `GET /api/v1/purchases/summary` | OWNER, MANAGER get `view: FULL`. STAFF get `view: LIMITED`. | `{view, timeZone, today, last7Days, last30Days}`; each window is `{count, total, cancelled}` |
| `GET /api/v1/rewards/summary` | OWNER, MANAGER get `view: FULL`. STAFF get `view: LIMITED`. | `{view, timeZone, today, last7Days, last30Days}`; each window is `{redeemed}` |

- **Tenant:** the business is always the token's `business_id`. There are no query parameters; a `businessId` in the query string is ignored (tested).
- **Windows:** business calendar days in the café time zone, always including today, so `today ⊆ last7Days ⊆ last30Days`. `last7Days` starts at the first instant of the day 6 days before today and `last30Days` at the day 29 days before. The upper bound is the first instant of tomorrow. Starts are local midnights, never "now minus 24 h", so daylight-saving days are correct (unit-tested).
- **Purchases:** `count` and `total` are `COMPLETED` only; `total` is a two-decimal string (INR, `BigDecimal` in the database query). A `CANCELLED` purchase is reported in `cancelled`, in the window of its original `purchasedAt`.
- **Rewards:** counts only `REDEEMED` (the permanent Loyalty debit is confirmed, ADR-008), by `redeemed_at`. `RESERVING`, `ISSUED`, `REDEEMING`, `RELEASING`, `EXPIRED`, `CANCELLED`, `FAILED` and `NEEDS_REVIEW` are never counted.
- **Customers:** counts `ACTIVE` memberships of the business, from Customer Service's own `customer_memberships`. "New" is `joined_at` in the window.
- **STAFF (limited view):** only what that staff member did (`recorded_by` for purchases, `redeemed_by` for redemptions), only `today`; `last7Days` and `last30Days` are `null`.
- **No cross-service reads.** Each endpoint reads only its own service's tables. No new dependency, no migration, no event.

## Files and services changed
- `contracts/customer/openapi.yaml`, `contracts/purchase/openapi.yaml`, `contracts/rewards/openapi.yaml`: new paths, schemas, examples, role-table rows.
- `services/purchase-service`: `PurchaseSummaryService`, `SummaryWindows`, `PurchaseController`, `SecurityConfig`, `Dtos`.
- `services/rewards-service`: `RewardsSummaryService`, `SummaryWindows`, `RedemptionController`, `SecurityConfig`, `Dtos`, `RewardsProperties`, `application.yml`.
- `services/customer-service`: `BusinessSummaryService`, `SummaryWindows`, `CustomerDirectoryController`, `SecurityConfig`, `DirectoryDtos`, `CustomerProperties`, `application.yml`.
- Tests: `PurchaseSummaryIT`, `rewards/SummaryIT`, `BusinessSummaryIT`, and a `SummaryWindowsTest` in each service.
- READMEs of the three services; this handoff.

`SummaryWindows` is a small record repeated in each service on purpose: services share no domain code, and `platform-common` is technical helpers owned by Person A.

## API/event contract changes
Three additive v1 paths (see the table above). No event changes. `docs/product/04_API_CONTRACTS.md` still says these endpoints are "Phase 6"; it is a joint document and was not edited (see follow-up).

## Database migrations
None.

## Configuration (environment variables)
All optional, with defaults. The Makefile's `run-*` targets start each service with a clean environment, so the defaults apply without any root change.

| Variable | Service | Default |
|---|---|---|
| `PURCHASE_BUSINESS_TIME_ZONE` | purchase-service (existing; now also the summary calendar) | `Asia/Kolkata` |
| `REWARDS_BUSINESS_TIME_ZONE` | rewards-service (new) | `Asia/Kolkata` |
| `CUSTOMER_BUSINESS_TIME_ZONE` | customer-service (new) | `Asia/Kolkata` |

All three must be set to the same value, because the café time zone is not yet stored per business (Phase 3 D2).

## Tests and exact results

| Command | Result |
|---|---|
| `./mvnw -B -ntp verify` (all modules, Docker running) | **BUILD SUCCESS**, 366 tests, 0 failures, 0 errors |
| Per module (before → after) | customer-service 18 → 25 (+4 integration, +3 unit); purchase-service 77 → 86 (+6 integration, +3 unit); rewards-service 61 → 70 (+6 integration, +3 unit); platform-common 16, api-gateway 11, identity 29, business 16, loyalty 68 and engagement 45 unchanged |
| `npx @redocly/cli@2.84.0 lint --config contracts/redocly.yaml` | all 8 OpenAPI documents validated, no errors (this lint found and fixed a YAML quoting error in the customer contract before commit) |
| `pnpm contracts:validate`, `pnpm lint`, `pnpm typecheck`, `pnpm test`, `pnpm build` | **not run**: Node 24 is not installed on this machine (Node 22.19.0) and corepack's pnpm 12.23.0 does not start under Node 22. No frontend file was changed. |

What the new tests cover:
- **Windows:** exact boundaries (first and last instant of today, of day 7 and of day 30; tomorrow and the instant before day 30 in no window) in Asia/Kolkata, plus a daylight-saving day.
- **Purchases:** cancelled purchases are never counted or summed and appear in `cancelled`; STAFF see only their own.
- **Rewards:** each of the eight non-redeemed states is ignored; STAFF see only their own.
- **Customers:** each non-ACTIVE membership status is ignored.
- **Access:** empty data, tenant isolation (including a client-supplied `businessId`), and `401` (no token, unknown signing key, HS256) and `403` (customer token, staff token without an active business, and STAFF for customers).

## Manual verification
1. `make infra-up`, run identity, business, customer, purchase, rewards and the gateway, then log in as an owner.
2. `GET http://localhost:8080/api/v1/purchases/summary` (and `/rewards/summary`, `/customers/summary`) with the owner's bearer token.
3. Record a purchase as staff and call the purchase summary again as staff (`LIMITED`, today only) and as owner (`FULL`). Cancel it and confirm `count` and `total` drop while `cancelled` rises.

## Known limitations / follow-up
- Windows are calendar days in a single configured time zone, not per café (Phase 3 D2).
- Rolling counts, charts, trends and date filters belong to Analytics (Phase 7, ADR-011 §8).
- `docs/product/04_API_CONTRACTS.md` (lines about `/customers/summary`, `/purchases/summary` and `/rewards/summary`) and `docs/decisions/ADR-011` still describe these endpoints as Phase 6; correcting them needs the owner's approval because they are joint documents.
- The frontend commands above should be re-run on a Node 24 machine or in CI.

## Security and failure cases checked
- Authorization is enforced twice: in `SecurityConfig` and again in each service method.
- Tenant isolation: the token's `business_id` is the only business input.
- `Purchase` and `Rewards` summaries are not reachable by customer tokens; `Customer` summary is not reachable by STAFF.
- No personal data, customer IDs or redemption codes appear in any summary response.

## Integration notes for Person A (Business Portal dashboard)
- Call through the Gateway, with the same bearer token as the rest of the portal. The existing routes already cover the three paths (`/api/v1/customers/**`, `/api/v1/purchases/**`, `/api/v1/rewards/**`), so no Gateway change is needed. Loyalty (`/api/v1/loyalty/summary`) and Engagement (`/api/v1/engagement/summary`) already exist.
- Render one card per endpoint. For STAFF, `/customers/summary` returns `403`; hide that card. `/purchases/summary` and `/rewards/summary` return `view: LIMITED` with `last7Days` and `last30Days` set to `null`; show only "today (yours)".
- `total` in the purchase summary is a string (`"3150.00"`, INR); format it for display and never add it up in the browser.
- Types are in the OpenAPI files: `PurchaseSummary`, `RewardsSummary`, `CustomerSummary`.
- Suggested MSW fixtures are the `examples` in each OpenAPI path.

**READY_FOR_INTEGRATION:** YES, for the backend and contracts. The three endpoints are ready for the Business Portal dashboard. The frontend checks are pending a Node 24 environment.
