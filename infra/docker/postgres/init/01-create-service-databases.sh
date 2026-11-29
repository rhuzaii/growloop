#!/usr/bin/env bash
# Runs once, when the postgres volume is first initialised. Creates one database and one login role per
# service (06 §1, 09 §3). Each role owns only its database; CONNECT is revoked from PUBLIC so no role can open
# another service's database. Passwords come from the container environment (repository-root .env).
set -euo pipefail

create_service_db() {
  local svc="$1" password="$2"
  local role="${svc}_svc" db="${svc}_db"
  # Idempotent (Phase 6): an existing role or database is left unchanged, so `make infra-ensure-dbs` can add a new
  # service's database to an already-initialised volume.
  if [[ "$(psql -tA --username "$POSTGRES_USER" --dbname postgres -c "SELECT 1 FROM pg_roles WHERE rolname = '${role}'")" == "1" ]]; then
    echo "${role} already exists"
  else
    psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres -v role="$role" -v pw="$password" <<'SQL'
CREATE ROLE :"role" LOGIN PASSWORD :'pw' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION;
SQL
  fi
  if [[ "$(psql -tA --username "$POSTGRES_USER" --dbname postgres -c "SELECT 1 FROM pg_database WHERE datname = '${db}'")" == "1" ]]; then
    echo "${db} already exists"
    return 0
  fi
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres -v role="$role" -v db="$db" <<'SQL'
CREATE DATABASE :"db" OWNER :"role" ENCODING 'UTF8' TEMPLATE template0;
REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
GRANT CONNECT, TEMPORARY ON DATABASE :"db" TO :"role";
SQL
  echo "created ${db} owned by ${role}"
}

create_service_db identity "$IDENTITY_DB_PASSWORD"
create_service_db business "$BUSINESS_DB_PASSWORD"
create_service_db customer "$CUSTOMER_DB_PASSWORD"
create_service_db purchase "$PURCHASE_DB_PASSWORD"
create_service_db loyalty  "$LOYALTY_DB_PASSWORD"
create_service_db rewards  "$REWARDS_DB_PASSWORD"
create_service_db engagement "$ENGAGEMENT_DB_PASSWORD"

# Service roles must not reach the maintenance databases either.
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<'SQL'
REVOKE CONNECT ON DATABASE postgres FROM PUBLIC;
REVOKE CONNECT ON DATABASE template1 FROM PUBLIC;
SQL
