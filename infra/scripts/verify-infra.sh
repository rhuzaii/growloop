#!/usr/bin/env bash
# Verifies the local infrastructure (Phase 1 acceptance):
#  - postgres, kafka and redis containers are healthy;
#  - each service role can connect to ITS OWN database with its own password;
#  - each service role is DENIED every other service database and the maintenance database;
#  - a wrong password is rejected;
#  - Kafka accepts admin operations (topic create/list/delete) with auto-creation disabled;
#  - Redis requires authentication.
# Connections are made from a separate container over the compose network, so real password auth is exercised.
set -uo pipefail
cd "$(dirname "$0")/../.."
[[ -f .env ]] || { echo "Missing .env (run: make env)"; exit 1; }
set -a; source .env; set +a

COMPOSE=(docker compose --env-file .env -f infra/docker/docker-compose.yml)
NETWORK=growloop_default
PG_IMAGE=postgres:18.7-alpine
SERVICES=(identity business customer purchase loyalty rewards engagement)
failures=0
pass() { printf '  \033[32mPASS\033[0m %s\n' "$1"; }
fail() { printf '  \033[31mFAIL\033[0m %s\n' "$1"; failures=$((failures + 1)); }

psql_as() { # role password database
  docker run --rm --network "$NETWORK" -e PGPASSWORD="$2" -e PGCONNECT_TIMEOUT=5 "$PG_IMAGE" \
    psql -h postgres -U "$1" -d "$3" -tAc "select current_user || '@' || current_database()" 2>&1
}
password_for() { local var; var="$(echo "$1" | tr '[:lower:]' '[:upper:]')_DB_PASSWORD"; echo "${!var}"; }

echo "1. Container health"
for c in postgres kafka redis; do
  status=$("${COMPOSE[@]}" ps --format '{{.Health}}' "$c" 2>/dev/null)
  [[ "$status" == "healthy" ]] && pass "$c is healthy" || fail "$c health is '${status:-not running}'"
done

echo "2. Database ownership: own database reachable"
for s in "${SERVICES[@]}"; do
  out=$(psql_as "${s}_svc" "$(password_for "$s")" "${s}_db")
  [[ "$out" == "${s}_svc@${s}_db" ]] && pass "${s}_svc -> ${s}_db" || fail "${s}_svc -> ${s}_db: $out"
done

echo "3. Database isolation: every other database denied"
for s in "${SERVICES[@]}"; do
  for other in "${SERVICES[@]}" postgres; do
    [[ "$other" == "$s" ]] && continue
    target="${other}_db"; [[ "$other" == postgres ]] && target=postgres
    out=$(psql_as "${s}_svc" "$(password_for "$s")" "$target")
    if [[ "$out" == *"permission denied"* ]]; then pass "${s}_svc -> ${target} denied"; else fail "${s}_svc -> ${target} NOT denied: $out"; fi
  done
done

echo "4. Wrong password rejected"
out=$(psql_as identity_svc "wrong-password" identity_db)
[[ "$out" == *"password authentication failed"* ]] && pass "identity_svc with wrong password rejected" || fail "wrong password: $out"

echo "5. Kafka (KRaft) admin operations"
K=("${COMPOSE[@]}" exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:29092)
"${K[@]}" --create --if-not-exists --topic growloop.infra-check.v1 --partitions 1 --replication-factor 1 >/dev/null 2>&1 \
  && "${K[@]}" --list 2>/dev/null | grep -qx growloop.infra-check.v1 \
  && "${K[@]}" --delete --topic growloop.infra-check.v1 >/dev/null 2>&1 \
  && pass "create/list/delete topic" || fail "Kafka topic operations"
auto=$("${COMPOSE[@]}" exec -T kafka /opt/kafka/bin/kafka-configs.sh --bootstrap-server kafka:29092 --entity-type brokers --entity-name 1 --describe --all 2>/dev/null | grep -o 'auto.create.topics.enable=[a-z]*' | head -1)
[[ "$auto" == "auto.create.topics.enable=false" ]] && pass "topic auto-creation disabled" || fail "auto-create setting: ${auto:-unknown}"

echo "6. Redis authentication"
out=$("${COMPOSE[@]}" exec -T redis redis-cli ping 2>&1)
[[ "$out" == "PONG" ]] && pass "authenticated PING" || fail "authenticated PING: $out"
out=$("${COMPOSE[@]}" exec -T -e REDISCLI_AUTH= redis redis-cli ping 2>&1)
[[ "$out" == *NOAUTH* ]] && pass "unauthenticated access rejected" || fail "unauthenticated access: $out"

echo
if (( failures > 0 )); then echo "Infrastructure verification FAILED ($failures check(s))"; exit 1; fi
echo "Infrastructure verification passed."
