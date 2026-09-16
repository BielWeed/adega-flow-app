begin;
select no_plan();
-- This suite runs first without automatic CRUD grants, but with hosted residual
-- TRUNCATE/REFERENCES/TRIGGER defaults and service_role sequence UPDATE.
select ok(has_table_privilege('service_role','public.payment_events','SELECT'),'backend can inspect stored webhook events');
select ok(has_table_privilege('service_role','public.payment_events','INSERT'),'backend can durably insert authenticated webhook events');
select ok(has_column_privilege('service_role','public.payment_events','processing_error','UPDATE'),'backend can mark deferred reconciliation');
select ok(not has_table_privilege('service_role','public.payment_events','UPDATE'),'backend direct table update is not broadly granted');
select ok(not has_column_privilege('service_role','public.payment_events','processed_at','UPDATE'),'event completion remains privileged RPC only');
select ok(not has_column_privilege('service_role','public.payment_events','payload','UPDATE'),'stored provider payload is not directly mutable');
select ok(not has_table_privilege('service_role','public.payment_events','DELETE,TRUNCATE,REFERENCES,TRIGGER'),'backend has no destructive or structural payment ledger privileges');
select ok(not has_sequence_privilege('service_role','public.audit_events_id_seq','USAGE,SELECT,UPDATE'),'definer audit writes need no caller sequence grants');
select ok(has_table_privilege('service_role','public.checkout_intents','SELECT') and has_table_privilege('service_role','public.checkout_intents','UPDATE'),'checkout permissions remain explicit');
select ok(has_table_privilege('service_role','public.verified_payments','SELECT'),'normalizer can read verified payment bindings');
select ok(has_table_privilege('authenticated','public.devices','SELECT'),'license cache retains authenticated device reads');
select ok(has_table_privilege('authenticated','public.licenses','SELECT'),'license cache retains authenticated license reads');
select ok(not has_table_privilege('authenticated','public.payment_events','SELECT,INSERT,UPDATE,DELETE'),'client cannot access raw payment events');
select ok(not has_table_privilege('anon','public.payment_events','SELECT,INSERT,UPDATE,DELETE'),'anonymous cannot access raw payment events');
select ok(not has_table_privilege('service_role','public.profiles','SELECT,UPDATE'),'unneeded direct profile access is not granted');
set local role service_role;
select lives_ok($sql$
 insert into payment_events(provider_event_id,event_type,resource_id,provider_created_at,payload,payload_sha256)
 values('grant-regression','payment','grant-payment',now(),'{"type":"payment"}',repeat('0',64))
 on conflict(provider,provider_event_id) do nothing returning id
$sql$,'actual webhook insert and returning succeed without auto exposure');
select lives_ok($sql$
 insert into payment_events(provider_event_id,event_type,resource_id,payload,payload_sha256)
 values('grant-regression','payment','grant-payment','{}',repeat('0',64))
 on conflict(provider,provider_event_id) do nothing returning id
$sql$,'webhook duplicate insertion remains idempotent with minimum grants');
select lives_ok($sql$
 select id,processed_at from payment_events where provider='mercado_pago' and provider_event_id='grant-regression'
$sql$,'duplicate lookup can read completion state');
select lives_ok($sql$
 update payment_events set processing_error='awaiting_binding' where provider_event_id='grant-regression' and processed_at is null
$sql$,'deferred status update uses the allowed column');
select throws_ok($sql$update payment_events set payload='{}' where provider_event_id='grant-regression'$sql$,
 '42501','permission denied for table payment_events','service role cannot rewrite raw payload directly');
select throws_ok($sql$delete from payment_events where provider_event_id='grant-regression'$sql$,
 '42501','permission denied for table payment_events','service role cannot erase ledger directly');
reset role;
select is((select count(*) from payment_events where provider_event_id='grant-regression'),1::bigint,'duplicate insert leaves one persisted event');
select is((select processing_error from payment_events where provider_event_id='grant-regression'),'awaiting_binding','deferred update persisted');
set local role authenticated;
select throws_ok($sql$select payload from payment_events$sql$,'42501','permission denied for table payment_events','authenticated user cannot read raw provider content');
reset role;
select * from finish();
rollback;
