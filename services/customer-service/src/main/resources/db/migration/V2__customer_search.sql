-- Phase 3: business-user customer search (ADR-011 §3). Memberships are listed per business, newest first.
create index ix_memberships_business_status_joined on customer_memberships (business_id, status, joined_at desc);
