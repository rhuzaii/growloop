# customer_db migrations

Flyway migrations owned exclusively by `customer-service`, applied to `customer_db` with the `customer_svc` credentials.
Naming: `V<version>__<description>.sql` (for example `V1__create_<table>.sql`). Never edit an applied migration;
add a new version. No migrations exist in Phase 1; the first ones arrive in Phase 2.
