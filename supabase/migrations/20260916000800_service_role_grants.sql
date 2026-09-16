-- Webhook ingestion/reconciliation must work with automatic table exposure off.
-- Hosted defaults may retain non-CRUD privileges; replace this table's backend
-- ACL explicitly rather than depending on either permissive or restricted defaults.
revoke all privileges on table public.payment_events from service_role;
grant select,insert on table public.payment_events to service_role;
grant update(processing_error) on table public.payment_events to service_role;

-- Audit insertion runs only inside SECURITY DEFINER functions. Callers do not
-- need sequence access, including residual UPDATE granted by hosted defaults.
revoke all privileges on sequence public.audit_events_id_seq from service_role;
