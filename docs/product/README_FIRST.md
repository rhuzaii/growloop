# GrowLoop Claude Delivery Kit

> **Repository note (Phase 0, 2026-11-28):** the kit was committed exactly as delivered (`4108192`), then consolidated. The master `CLAUDE.md` is at the repository root, the contract pack is in `docs/product/`, the person packs are in `docs/product/person-a|b/`, and the ADRs are in `docs/decisions/`. Identical duplicate copies were removed. One developer delivers both workstreams (ADR-001).

This kit contains the full product context and the controlled implementation plan for two people working in parallel with Claude.

## Choose the right package

- **Master pack:** use when Claude needs the whole project context and both owners' boundaries.
- **Person A pack:** give this to Person A's Claude session.
- **Person B pack:** give this to Person B's Claude session.

## Required files in every Claude session

1. Original GrowLoop PRD — product truth.
2. `CLAUDE.md` — global implementation rules.
3. The shared architecture/API/event/security contracts.
4. The relevant person's ownership and phase prompts.

## How to start

1. Create/choose the Git repository.
2. Put `CLAUDE.md` at repository root.
3. Give the relevant person ZIP to each person's Claude session.
4. Start with Phase 0 only. Do not ask for feature implementation before both people approve unresolved contracts.
5. Give Claude one phase prompt at a time.
6. Require tests, a handoff report, and an explicit `READY_FOR_INTEGRATION` result before merging.

## Product context

GrowLoop is a café-focused B2B2C loyalty and engagement platform. It has a Business Portal, a QR-based mobile-first Customer Portal, and independently deployable Java/Spring Boot microservices. The supplied PRD is included in full.

## Important

The contracts include proposed engineering defaults where the PRD leaves implementation choices open. Those choices must be confirmed in Phase 0. Do not let either Claude session independently change shared contracts.
