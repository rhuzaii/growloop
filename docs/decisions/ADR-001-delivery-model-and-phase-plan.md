# ADR-001 — Single-developer delivery model and phase plan

- **ADR ID:** ADR-001
- **Status:** Accepted
- **Date:** 2026-11-28
- **Owners:** Project owner (single developer and approver; Person A + Person B workstreams)
- **Decisions covered:** A1, A2

## Context

The delivery kit assumes two people working in parallel. Each builds against mocks of the other's APIs, and both must approve shared contracts. One developer delivers both workstreams in a single monorepo.

The PRD (§15, Phases 1–7) and `07_PHASED_EXECUTION_PLAN.md` (Phases 0–8) group the work differently.

## Options considered

1. Simulate the two-person process in full: parallel mocks and self-review by role.
2. Keep Person A/B only as ownership boundaries and build in phase order (chosen).
3. Drop the A/B distinction.

For the phase plan:
1. Follow `07` (chosen).
2. Follow the PRD's phase list.
3. A hybrid of the two.

## Decision

### Delivery model (A1)
- Person A and Person B remain **ownership boundaries** for folders, services, contracts and handoffs, as in `02` §7. A change stays inside one owner's area wherever possible, and each phase handoff is labelled A, B or Joint.
- The project owner is the **single approver** of shared contracts. Claude stops and asks before changing any shared contract.
- Work proceeds **in phase order**: contract first, then the backend, then the portal integration. Mock implementations are added only where:
  - a contract test needs fixtures that conform to OpenAPI, or
  - a portal screen is deliberately built before its backend exists.
- The independent-run requirement in `11` §2 still holds. Each service has a local profile and can start and be tested without the other workstream's services running.

### Phase plan (A2)
- Follow `07_PHASED_EXECUTION_PLAN.md` (Phases 0–8).
- Every PRD §15 item is mapped to a phase below. Nothing is dropped.
- **Basic reward notifications are kept in the MVP.** In Phase 5 they are delivered as in-app notifications in the Customer Portal (ADR-013). Campaigns and external-channel or advanced notifications stay in Phase 7.

### PRD §15 → execution phase mapping

| PRD phase and item | Execution phase |
|---|---|
| P1 Project structure, microservices foundation, Gateway, PostgreSQL | 1 |
| P1 Authentication/authorization, business registration, customer registration, portal foundations, data isolation | 2 |
| P2 Customer profiles, QR generation, QR onboarding, customer–business association | 2 |
| P2 Staff management | 2 |
| P2 Purchase recording, history, validation, cancellation | 3 |
| P3 Loyalty program, stamps, points, configurable rules, ledger, dashboard, automatic calculation, history | 4 |
| P4 Reward catalogue, eligibility, redemption codes, verification, history | 5 |
| P4 **Reward notifications** | **5 (in-app, ADR-013)**; external channel in 7 |
| P5 Campaigns, offers, segmentation, scheduling, notification integration, preferences, campaign redemption | 7 |
| P6 Business dashboard (basic) | 6 (basic counts, ADR-011); full analytics in 7 |
| P6 Customer, purchase, loyalty, reward, campaign analytics; date filters | 7 |
| P7 Docker, CI/CD, AWS, logs, metrics, security/integration/load testing, backup/recovery | 1 (Compose, CI baseline), 6 (integration/security tests), 8 (rest) |
| §6.3 Account deletion | Designed now (ADR-012); built in 6; production gate in 8 |

### Phase-plan adjustments caused by other ADRs
- **Phase 1:** Docker Compose includes PostgreSQL (one database per service), Kafka **and Redis**. Redis is required by ADR-005.
- **Phase 2:**
  - Identity customer OTP and service-to-service tokens are added to Person A's scope (ADR-003, ADR-005).
  - Customer Service publishes `CustomerRegistered` through a transactional outbox, so Kafka and the outbox pattern start in Phase 2, not Phase 3 (ADR-006).
  - The durable owner-registration workflow is built here (ADR-002).
- **Phase 4:** the Loyalty ledger includes holds for redemption (ADR-008), and the Customer summary projection is added (ADR-011).
- **Phase 5:**
  - Rewards consumes loyalty events and emits `RewardUnlocked` (ADR-007).
  - The REDEEMING state and recovery handling are built (ADR-008).
  - In-app reward notifications are delivered (ADR-013).
- **Phase 6:** the customer erasure workflow is built for the core services (ADR-012).
- **Phase 8:** a verified end-to-end erasure test is an exit gate (ADR-012).

## Consequences

- Fewer throwaway mocks; portals integrate against real services as soon as each backend phase lands.
- The ownership labels keep the original two-person handoff templates usable, so a second developer could join later without restructuring.
- No new microservices are introduced. The service list stays the 7 MVP services plus the 3 later services already named in `03`.

## Contract updates required
- [x] Phase plan (`07`)
- [x] Root `CLAUDE.md` §3
- [ ] OpenAPI: n/a
- [ ] Event schema: n/a

## Amendment (2026-11-29, ADR-015)
Phase 6 is now customer engagement and gamification. The former Phase 6 (end-to-end hardening, erasure workflow, summary dashboard) moves to Phase 8, after Phase 7 (campaigns, notifications, analytics); production readiness becomes Phase 9.
