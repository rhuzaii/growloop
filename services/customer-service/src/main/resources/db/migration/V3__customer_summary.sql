-- Customer summary projection (ADR-011 §4; Phase 4 L3). Non-authoritative: built only from purchase and loyalty
-- events, used for search/list screens. Detail screens call the owning services.
create table processed_events (
    event_id     uuid primary key,
    event_type   varchar(100) not null,
    consumer     varchar(100) not null,
    processed_at timestamptz  not null,
    outcome      varchar(50)  not null
);

create table customer_business_summaries (
    customer_id      uuid        not null,
    business_id      uuid        not null,
    total_purchases  integer     not null default 0 check (total_purchases >= 0),
    last_purchase_at timestamptz,
    loyalty_type     varchar(8)  check (loyalty_type in ('STAMPS', 'POINTS')),
    loyalty_balance  bigint,
    loyalty_sequence bigint      not null default 0,
    updated_at       timestamptz not null,
    primary key (customer_id, business_id)
);
