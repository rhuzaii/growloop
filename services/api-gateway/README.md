# api-gateway

**Owner:** Person A · **Port:** 8080 · **Database:** none (never connects to a service database) · **Package:** `com.growloop.gateway`

## Responsibility
The browser-facing entry point. It handles **edge concerns only**:
- ordered routing (04 §10);
- JWT validation (every service validates again);
- strict CORS allowlist;
- Redis-backed rate limits;
- stripping spoofable headers;
- `X-Correlation-Id` propagation.

It never routes `/internal/**` or `/.well-known/**`, and contains no business logic (ADR-005, 03 §4).

## Phase 1 status
Spring Cloud Gateway (reactive) foundation:
- correlation-ID `WebFilter`;
- deny-all security baseline (health and info public);
- Redis connection with a readiness probe.

**No routes yet.** They are added in Phase 2, together with JWT validation, CORS and rate limits.

## Configuration
| Variable | Purpose |
|---|---|
| `SERVER_PORT` | HTTP port (default `8080`) |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | Redis for rate limiting |
| `CORS_ALLOWED_ORIGINS`, `<SERVICE>_URI` | Phase 2 (routing and CORS) |
| `SPRING_PROFILES_ACTIVE` | `json` for structured ECS logs |

## Run and test
```bash
make infra-up && make run-gateway
curl -s localhost:8080/actuator/health/readiness
./mvnw -pl services/api-gateway -am verify
```
