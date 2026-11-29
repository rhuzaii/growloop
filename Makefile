# GrowLoop developer commands. Run `make help`. Requires: JDK 21, Docker, Node 24 (nvm use) and pnpm via corepack.
SHELL := /bin/bash
.DEFAULT_GOAL := help

-include .env

JAVA_HOME := $(shell infra/scripts/java-home.sh)
export JAVA_HOME
MVN := ./mvnw -B -ntp
VERSION := 0.1.0-SNAPSHOT
COMPOSE := docker compose --env-file .env -f infra/docker/docker-compose.yml
POSTGRES_PORT ?= 5432
REDIS_PORT ?= 6379
KAFKA_BOOTSTRAP_SERVERS ?= localhost:9092

.PHONY: help setup env check-node install \
        infra-up infra-down infra-reset infra-ps infra-logs infra-verify \
        build build-backend build-frontend build-service test test-unit test-integration test-frontend \
        contracts-validate lint e2e ci \
        run-gateway run-identity run-business run-customer run-purchase run-loyalty run-rewards run-engagement purchase-events \
        loyalty-events loyalty-dead-letters rewards-events rewards-dead-letters engagement-events engagement-dead-letters infra-ensure-dbs \
        dev-business-portal dev-customer-portal dev-portals clean

help: ## List commands
	@grep -hE '^[a-zA-Z0-9_-]+:.*?## ' $(MAKEFILE_LIST) | awk 'BEGIN{FS=":.*?## "}{printf "  \033[36m%-22s\033[0m %s\n", $$1, $$2}'

# ---------- setup ----------
setup: env install ## First-time setup: create .env and install frontend/contract dependencies

env: ## Create .env from .env.example with random local credentials (never overwrites)
	@infra/scripts/init-env.sh

check-node:
	@node -v | grep -qE '^v24\.' || { echo "Node 24 required (run: nvm use). Found $$(node -v)"; exit 1; }

install: check-node ## Install pnpm workspace dependencies (frontend + contracts)
	pnpm install --frozen-lockfile

# ---------- infrastructure ----------
infra-up: ## Start PostgreSQL, Kafka and Redis and wait until healthy
	$(COMPOSE) up -d --wait

infra-down: ## Stop infrastructure (data volumes kept)
	$(COMPOSE) down

infra-reset: ## Stop infrastructure AND delete its data volumes (re-runs database initialisation)
	$(COMPOSE) down -v

infra-ps: ## Show infrastructure status
	$(COMPOSE) ps

infra-logs: ## Follow infrastructure logs
	$(COMPOSE) logs -f

infra-ensure-dbs: ## Create any missing service database and role in an existing volume (idempotent; e.g. engagement_db in Phase 6)
	@$(COMPOSE) exec -T $(foreach v,IDENTITY BUSINESS CUSTOMER PURCHASE LOYALTY REWARDS ENGAGEMENT,-e $(v)_DB_PASSWORD='$($(v)_DB_PASSWORD)') postgres \
	  bash /docker-entrypoint-initdb.d/01-create-service-databases.sh

infra-verify: ## Verify health, per-service database ownership/isolation, Kafka and Redis auth
	infra/scripts/verify-infra.sh

# ---------- build & test ----------
build: build-backend build-frontend ## Build everything

build-backend: ## Compile and package all backend modules (no tests)
	$(MVN) package -DskipTests

build-service: ## Build one backend service: make build-service SERVICE=identity-service
	@test -n "$(SERVICE)" || { echo "usage: make build-service SERVICE=<module>"; exit 1; }
	$(MVN) -pl services/$(SERVICE) -am package -DskipTests

build-frontend: check-node ## Build both portals
	pnpm build

test: test-unit test-integration test-frontend ## All backend and frontend tests

test-unit: ## Backend unit tests (no Docker needed)
	$(MVN) test

test-integration: ## Backend integration tests (Testcontainers; Docker required)
	$(MVN) verify -DskipUTs=true

test-frontend: check-node ## Frontend unit/component tests (Vitest)
	pnpm test

contracts-validate: check-node ## Validate shared JSON Schemas, examples and OpenAPI documents
	pnpm contracts:validate

lint: check-node ## Frontend lint + typecheck
	pnpm lint && pnpm typecheck

e2e: check-node ## Playwright smoke tests (first run: pnpm --filter @growloop/business-portal exec playwright install chromium)
	pnpm -r --filter "./frontend/*" e2e

ci: contracts-validate lint test-frontend build-frontend ## Local equivalent of CI (backend unit + integration included)
	$(MVN) verify

# ---------- run backend services (each process gets ONLY its own credentials) ----------
# $(1)=module  $(2)=environment for that service only. `env -i` starts from an empty environment.
define run_service
	$(MVN) -q -pl services/$(1) -am package -DskipTests
	env -i PATH="$$PATH" HOME="$$HOME" JAVA_HOME="$(JAVA_HOME)" $(2) "$(JAVA_HOME)/bin/java" -jar services/$(1)/target/$(1)-$(VERSION).jar
endef

run-gateway: ## Run api-gateway on :8080
	$(call run_service,api-gateway,REDIS_HOST=localhost REDIS_PORT=$(REDIS_PORT) REDIS_PASSWORD='$(REDIS_PASSWORD)' JWT_ISSUER='$(JWT_ISSUER)' CORS_ALLOWED_ORIGINS='$(CORS_ALLOWED_ORIGINS)')

run-identity: ## Run identity-service on :8081
	$(call run_service,identity-service,DATABASE_URL=jdbc:postgresql://localhost:$(POSTGRES_PORT)/identity_db DATABASE_USERNAME=identity_svc DATABASE_PASSWORD='$(IDENTITY_DB_PASSWORD)' REDIS_HOST=localhost REDIS_PORT=$(REDIS_PORT) REDIS_PASSWORD='$(REDIS_PASSWORD)' JWT_ISSUER='$(JWT_ISSUER)' JWT_PRIVATE_KEY_PATH='$(JWT_PRIVATE_KEY_PATH)' IDENTITY_HMAC_KEY='$(IDENTITY_HMAC_KEY)' OTP_SENDER='$(OTP_SENDER)' GROWLOOP_DEV_OTP='$(GROWLOOP_DEV_OTP)' CORS_ALLOWED_ORIGINS='$(CORS_ALLOWED_ORIGINS)' BUSINESS_SERVICE_CLIENT_SECRET_SHA256='$(BUSINESS_SERVICE_CLIENT_SECRET_SHA256)' CUSTOMER_SERVICE_CLIENT_SECRET_SHA256='$(CUSTOMER_SERVICE_CLIENT_SECRET_SHA256)' REWARDS_SERVICE_CLIENT_SECRET_SHA256='$(REWARDS_SERVICE_CLIENT_SECRET_SHA256)' ENGAGEMENT_SERVICE_CLIENT_SECRET_SHA256='$(ENGAGEMENT_SERVICE_CLIENT_SECRET_SHA256)')

run-business: ## Run business-service on :8082
	$(call run_service,business-service,DATABASE_URL=jdbc:postgresql://localhost:$(POSTGRES_PORT)/business_db DATABASE_USERNAME=business_svc DATABASE_PASSWORD='$(BUSINESS_DB_PASSWORD)' JWT_ISSUER='$(JWT_ISSUER)' SERVICE_CLIENT_SECRET='$(BUSINESS_SERVICE_CLIENT_SECRET)' REGISTRATION_TICKET_ENCRYPTION_KEY='$(REGISTRATION_TICKET_ENCRYPTION_KEY)' CUSTOMER_PORTAL_BASE_URL='$(CUSTOMER_PORTAL_BASE_URL)')

run-customer: ## Run customer-service on :8083
	$(call run_service,customer-service,DATABASE_URL=jdbc:postgresql://localhost:$(POSTGRES_PORT)/customer_db DATABASE_USERNAME=customer_svc DATABASE_PASSWORD='$(CUSTOMER_DB_PASSWORD)' KAFKA_BOOTSTRAP_SERVERS=$(KAFKA_BOOTSTRAP_SERVERS) JWT_ISSUER='$(JWT_ISSUER)' SERVICE_CLIENT_SECRET='$(CUSTOMER_SERVICE_CLIENT_SECRET)' CUSTOMER_TERMS_VERSION='$(CUSTOMER_TERMS_VERSION)')

run-purchase: ## Run purchase-service on :8084
	$(call run_service,purchase-service,DATABASE_URL=jdbc:postgresql://localhost:$(POSTGRES_PORT)/purchase_db DATABASE_USERNAME=purchase_svc DATABASE_PASSWORD='$(PURCHASE_DB_PASSWORD)' KAFKA_BOOTSTRAP_SERVERS=$(KAFKA_BOOTSTRAP_SERVERS) JWT_ISSUER='$(JWT_ISSUER)' PURCHASE_MAX_AMOUNT='$(PURCHASE_MAX_AMOUNT)')

run-loyalty: ## Run loyalty-service on :8085
	$(call run_service,loyalty-service,DATABASE_URL=jdbc:postgresql://localhost:$(POSTGRES_PORT)/loyalty_db DATABASE_USERNAME=loyalty_svc DATABASE_PASSWORD='$(LOYALTY_DB_PASSWORD)' KAFKA_BOOTSTRAP_SERVERS=$(KAFKA_BOOTSTRAP_SERVERS) JWT_ISSUER='$(JWT_ISSUER)')

run-rewards: ## Run rewards-service on :8086
	$(call run_service,rewards-service,DATABASE_URL=jdbc:postgresql://localhost:$(POSTGRES_PORT)/rewards_db DATABASE_USERNAME=rewards_svc DATABASE_PASSWORD='$(REWARDS_DB_PASSWORD)' KAFKA_BOOTSTRAP_SERVERS=$(KAFKA_BOOTSTRAP_SERVERS) JWT_ISSUER='$(JWT_ISSUER)' SERVICE_CLIENT_SECRET='$(REWARDS_SERVICE_CLIENT_SECRET)' LOYALTY_INTERNAL_URI='$(LOYALTY_INTERNAL_URI)' REDEMPTION_CODE_PEPPER='$(REDEMPTION_CODE_PEPPER)')


run-engagement: ## Run engagement-service on :8087
	$(call run_service,engagement-service,DATABASE_URL=jdbc:postgresql://localhost:$(POSTGRES_PORT)/engagement_db DATABASE_USERNAME=engagement_svc DATABASE_PASSWORD='$(ENGAGEMENT_DB_PASSWORD)' KAFKA_BOOTSTRAP_SERVERS=$(KAFKA_BOOTSTRAP_SERVERS) JWT_ISSUER='$(JWT_ISSUER)' SERVICE_CLIENT_SECRET='$(ENGAGEMENT_SERVICE_CLIENT_SECRET)' LOYALTY_INTERNAL_URI='$(LOYALTY_INTERNAL_URI)')
# ---------- local development helpers ----------
purchase-events: ## Print every event on growloop.purchase.events.v1 (key = customerId), then exit (read-only)
	@$(COMPOSE) exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
	  --topic growloop.purchase.events.v1 --from-beginning --formatter-property print.key=true --timeout-ms 10000 2>/dev/null || true

loyalty-events: ## Print every event on growloop.loyalty.events.v1 (key = customerId), then exit (read-only)
	@$(COMPOSE) exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
	  --topic growloop.loyalty.events.v1 --from-beginning --formatter-property print.key=true --timeout-ms 10000 2>/dev/null || true

loyalty-dead-letters: ## Print purchase events Loyalty could not process (growloop.purchase.events.v1.dlt), then exit (read-only)
	@$(COMPOSE) exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
	  --topic growloop.purchase.events.v1.dlt --from-beginning --formatter-property print.key=true --formatter-property print.headers=true \
	  --timeout-ms 10000 2>/dev/null || true

rewards-events: ## Print every event on growloop.reward.events.v1 (key = customerId), then exit (read-only)
	@$(COMPOSE) exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
	  --topic growloop.reward.events.v1 --from-beginning --formatter-property print.key=true --timeout-ms 10000 2>/dev/null || true

rewards-dead-letters: ## Print loyalty events Rewards could not process (growloop.loyalty.events.v1.dlt), then exit (read-only)
	@$(COMPOSE) exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
	  --topic growloop.loyalty.events.v1.dlt --from-beginning --formatter-property print.key=true --formatter-property print.headers=true \
	  --timeout-ms 10000 2>/dev/null || true

engagement-events: ## Print every event on growloop.engagement.events.v1 (key = customerId), then exit (read-only)
	@$(COMPOSE) exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
	  --topic growloop.engagement.events.v1 --from-beginning --formatter-property print.key=true --timeout-ms 10000 2>/dev/null || true

engagement-dead-letters: ## Print purchase events Engagement (or Loyalty) could not process (growloop.purchase.events.v1.dlt), then exit (read-only)
	@$(COMPOSE) exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
	  --topic growloop.purchase.events.v1.dlt --from-beginning --formatter-property print.key=true --formatter-property print.headers=true \
	  --timeout-ms 10000 2>/dev/null || true

# ---------- frontend ----------
dev-business-portal: check-node ## Business Portal dev server on :5173
	pnpm dev:business

dev-customer-portal: check-node ## Customer Portal dev server on :5174
	pnpm dev:customer

dev-portals: check-node ## Both portals in parallel
	pnpm dev:portals

clean: ## Remove backend and frontend build outputs
	$(MVN) -q clean
	rm -rf frontend/business-portal/dist frontend/customer-portal/dist
	rm -rf frontend/business-portal/src/lib/api/generated frontend/customer-portal/src/lib/api/generated
