# identity_db migrations

Flyway migrations owned exclusively by `identity-service`, applied to `identity_db` with the `identity_svc` credentials.
Naming: `V<version>__<description>.sql` (for example `V1__create_<table>.sql`). Never edit an applied migration;
add a new version. No migrations exist in Phase 1; the first ones arrive in Phase 2.
