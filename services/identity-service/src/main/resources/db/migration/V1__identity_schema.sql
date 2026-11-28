-- identity-service schema (ADR-002..005). Owned exclusively by identity-service in identity_db.

create table identities (
    id                 uuid primary key,
    principal_type     varchar(16)  not null check (principal_type in ('STAFF', 'CUSTOMER')),
    email              varchar(254),
    mobile_number      varchar(16),
    display_name       varchar(120),
    password_hash      varchar(255),
    status             varchar(24)  not null check (status in ('PENDING_ACTIVATION', 'ACTIVE', 'ERASED')),
    mobile_verified_at timestamptz,
    failed_login_count integer      not null default 0,
    lock_level         integer      not null default 0,
    locked_until       timestamptz,
    created_at         timestamptz  not null,
    updated_at         timestamptz  not null,
    version            bigint       not null default 0,
    constraint staff_identity_has_email check (principal_type <> 'STAFF' or email is not null),
    constraint customer_identity_has_mobile check (principal_type <> 'CUSTOMER' or mobile_number is not null)
);
-- One staff login per email; one customer identity per verified mobile number (PRD 8.1, ADR-003).
create unique index ux_identities_staff_email on identities (lower(email)) where principal_type = 'STAFF';
create unique index ux_identities_customer_mobile on identities (mobile_number) where principal_type = 'CUSTOMER';

create table owner_registration_tickets (
    id                          uuid primary key,
    identity_id                 uuid        not null references identities (id),
    ticket_hash                 varchar(64) not null unique,
    expires_at                  timestamptz not null,
    invalidated_at              timestamptz,
    consumed_at                 timestamptz,
    consumed_by_registration_id uuid unique,
    created_at                  timestamptz not null
);
create index ix_registration_tickets_identity on owner_registration_tickets (identity_id);

-- Authoritative role grants (ADR-002): Identity mints tokens from these and never calls Business.
create table role_grants (
    id             uuid primary key,
    user_id        uuid         not null references identities (id),
    business_id    uuid         not null,
    role           varchar(16)  not null check (role in ('OWNER', 'MANAGER', 'STAFF')),
    status         varchar(16)  not null check (status in ('ACTIVE', 'SUSPENDED')),
    business_label varchar(120) not null,
    version        bigint       not null default 1,
    created_at     timestamptz  not null,
    updated_at     timestamptz  not null,
    constraint ux_role_grants_user_business unique (user_id, business_id)
);
create index ix_role_grants_business on role_grants (business_id);

create table staff_activation_codes (
    id              uuid primary key,
    identity_id     uuid        not null references identities (id),
    business_id     uuid        not null,
    code_hash       varchar(64) not null,
    expires_at      timestamptz not null,
    failed_attempts integer     not null default 0,
    consumed_at     timestamptz,
    invalidated_at  timestamptz,
    created_at      timestamptz not null
);
create index ix_activation_codes_identity on staff_activation_codes (identity_id);

-- Refresh sessions (ADR-005 §2): only SHA-256 hashes of tokens are stored; rotation within a family.
create table refresh_sessions (
    id                  uuid primary key,
    family_id           uuid        not null,
    parent_id           uuid,
    user_id             uuid        not null references identities (id),
    principal_type      varchar(16) not null,
    active_business_id  uuid,
    auth_time           timestamptz not null,
    token_hash          varchar(64) not null unique,
    csrf_token_hash     varchar(64) not null,
    status              varchar(16) not null check (status in ('ACTIVE', 'ROTATED', 'REVOKED')),
    created_at          timestamptz not null,
    last_used_at        timestamptz not null,
    idle_expires_at     timestamptz not null,
    absolute_expires_at timestamptz not null,
    revoked_at          timestamptz,
    revoke_reason       varchar(40)
);
create index ix_refresh_sessions_family on refresh_sessions (family_id);
create index ix_refresh_sessions_user on refresh_sessions (user_id);

-- Idempotency of internal operations keyed by the caller's operationId (ADR-002 §4).
create table internal_operations (
    operation_id        uuid primary key,
    kind                varchar(40) not null,
    request_fingerprint varchar(64) not null,
    response            jsonb       not null,
    created_at          timestamptz not null
);

-- Append-only audit trail (ADR-011 §2); IDs only, never secrets or personal data.
create table audit_log (
    id             uuid primary key,
    occurred_at    timestamptz  not null,
    actor_type     varchar(16)  not null check (actor_type in ('STAFF', 'CUSTOMER', 'SERVICE', 'SYSTEM', 'ANONYMOUS')),
    actor_id       varchar(100),
    business_id    uuid,
    action         varchar(80)  not null,
    target_type    varchar(40),
    target_id      varchar(100),
    reason         varchar(500),
    correlation_id varchar(36),
    metadata       jsonb
);
create index ix_audit_log_target on audit_log (target_type, target_id);

create function forbid_audit_log_changes() returns trigger language plpgsql as $$
begin
    raise exception 'audit_log is append-only';
end;
$$;
create trigger audit_log_append_only before update or delete on audit_log
    for each row execute function forbid_audit_log_changes();
