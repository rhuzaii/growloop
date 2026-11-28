-- purchase-service Phase 3 schema (ADR-010 §1 and §5, ADR-011 §1, §2 and §7). Owned exclusively by purchase-service.
-- Purchases are never deleted: cancellation adds columns to the original row (COMPLETED -> CANCELLED, one way).

create table purchases (
    id                 uuid primary key,
    business_id        uuid          not null,
    customer_id        uuid          not null,
    amount             numeric(12,2) not null check (amount > 0),
    currency           char(3)       not null check (currency = 'INR'),
    description        varchar(500),
    status             varchar(16)   not null check (status in ('COMPLETED', 'CANCELLED')),
    purchased_at       timestamptz   not null,
    recorded_by        uuid          not null,
    cancelled_at       timestamptz,
    cancelled_by       uuid,
    cancel_reason_code varchar(32)   check (cancel_reason_code in ('ENTERED_IN_ERROR', 'CUSTOMER_RETURNED', 'DUPLICATE', 'OTHER')),
    cancel_note        varchar(500),
    created_at         timestamptz   not null,
    -- Cancellation fields are all present exactly when the purchase is CANCELLED.
    constraint ck_purchase_cancellation check (
        (status = 'COMPLETED' and cancelled_at is null and cancelled_by is null and cancel_reason_code is null and cancel_note is null)
        or (status = 'CANCELLED' and cancelled_at is not null and cancelled_by is not null and cancel_reason_code is not null)),
    constraint ck_purchase_other_note check (cancel_reason_code is distinct from 'OTHER' or cancel_note is not null)
);
-- Every query is scoped by business; these cover the list filters and the customer history.
create index ix_purchases_business_time on purchases (business_id, purchased_at desc, id);
create index ix_purchases_business_customer_time on purchases (business_id, customer_id, purchased_at desc);

create table purchase_items (
    purchase_id uuid          not null references purchases (id),
    line_no     smallint      not null,
    name        varchar(120)  not null,
    quantity    integer       not null check (quantity between 1 and 1000),
    unit_price  numeric(12,2) not null check (unit_price >= 0),
    line_total  numeric(14,2) not null,
    primary key (purchase_id, line_no)
);

-- Idempotency-Key records (ADR-011 §1): written in the same transaction as the domain change, kept 24 hours.
-- scope = '<business_id>|<METHOD route-template>'. The primary key makes concurrent duplicates impossible.
create table idempotency_records (
    scope               varchar(200) not null,
    idem_key            varchar(64)  not null,
    request_fingerprint char(64)     not null,
    response_status     integer      not null,
    response_body       jsonb        not null,
    created_at          timestamptz  not null,
    expires_at          timestamptz  not null,
    primary key (scope, idem_key)
);
create index ix_idempotency_expires on idempotency_records (expires_at);

-- Transactional outbox (05 §4, ADR-006); same shape as every producer.
create table outbox_events (
    id              uuid primary key,
    topic           varchar(200) not null,
    partition_key   varchar(200) not null,
    event_type      varchar(100) not null,
    event_version   integer      not null,
    producer        varchar(100) not null,
    aggregate_type  varchar(100) not null,
    aggregate_id    uuid         not null,
    business_id     uuid,
    correlation_id  uuid         not null,
    causation_id    uuid,
    occurred_at     timestamptz  not null,
    payload         jsonb        not null,
    status          varchar(16)  not null default 'PENDING' check (status in ('PENDING', 'PUBLISHED', 'FAILED')),
    attempts        integer      not null default 0,
    next_attempt_at timestamptz  not null,
    published_at    timestamptz,
    last_error      varchar(500)
);
create index ix_outbox_pending on outbox_events (status, next_attempt_at, occurred_at);

-- Append-only audit trail (ADR-011 §2): IDs only, no personal data.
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
create function forbid_audit_log_changes() returns trigger language plpgsql as $$
begin
    raise exception 'audit_log is append-only';
end;
$$;
create trigger audit_log_append_only before update or delete on audit_log
    for each row execute function forbid_audit_log_changes();

-- Purchases are financial records: the application may never delete them or their items.
create function forbid_purchase_delete() returns trigger language plpgsql as $$
begin
    raise exception 'purchases are never deleted';
end;
$$;
create trigger purchases_no_delete before delete on purchases for each row execute function forbid_purchase_delete();
create trigger purchase_items_no_delete before delete on purchase_items for each row execute function forbid_purchase_delete();
