# Phase 0 — Shared Decision Log

Use this document in the joint Phase 0 meeting. Record one final answer per decision and update the relevant contracts before coding.

| ID | Decision required | Proposed default | Final decision / owner / date |
|---|---|---|---|
| D-01 | Java and Spring Boot exact versions | Java 21; one pinned compatible Spring Boot 3.x version | |
| D-02 | Build structure | Maven multi-module monorepo; independently runnable Spring Boot apps | |
| D-03 | Business registration orchestration | Identity creates identity; Business creates business via explicit orchestration/compensation | |
| D-04 | Customer identity and OTP boundary | Identity owns credentials/OTP verification; Customer owns profile and business association | |
| D-05 | Customer auth MVP | Mobile OTP; development OTP adapter locally; real provider before production | |
| D-06 | Business/staff auth MVP | Email/password with secure password hashing | |
| D-07 | JWT claims | iss, aud, sub, iat, exp, jti, authorities; avoid PII | |
| D-08 | Membership authorization | Resolve trusted business membership; never trust browser-supplied businessId | |
| D-09 | Loyalty redemption consistency | Loyalty provides idempotent reserve/consume/release operations; Rewards owns redemption lifecycle | |
| D-10 | Event delivery | Transactional outbox + consumer inbox/idempotency | |
| D-11 | Initial loyalty mode | One active program per business, either stamps or points | |
| D-12 | Notification channel | Defer until core loop; select one provider/channel later | |
| D-13 | Local ports and service names | Record in docker-compose and service README files | |
| D-14 | Frontend shared conventions | React + TypeScript + Vite; select one styling/component approach | |
| D-15 | API error format | RFC 7807-style Problem Details with GrowLoop code and correlationId | |

## Approval

- Person A:
- Person B:
- Date:
- Contract version approved:
