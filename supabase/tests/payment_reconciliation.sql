begin;
select plan(37);
select has_table('public','verified_payments','financial ledger exists');
select ok(not has_function_privilege('authenticated','public.reconcile_payment(uuid,jsonb)','EXECUTE'),'reconciliation backend only');
select ok(not has_function_privilege('service_role','public.apply_payment_event(uuid,text,text,public.license_status,timestamptz,timestamptz)','EXECUTE'),'legacy application disabled for API role');
insert into auth.users(id,raw_user_meta_data) values('11111111-1111-4111-8111-111111111111','{}');
insert into businesses(id,name,created_by) values('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','A','11111111-1111-4111-8111-111111111111');
insert into memberships(business_id,user_id,role) values('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','11111111-1111-4111-8111-111111111111','owner');
insert into devices(id,business_id,installation_hash) values('dddddddd-dddd-4ddd-8ddd-dddddddddddd','aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',repeat('a',64));
insert into checkout_intents(id,business_id,device_id,actor_id,request_key,plan,amount_cents,state,provider_resource_id,checkout_url)
values('cccccccc-cccc-4ccc-8ccc-cccccccccccc','aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','dddddddd-dddd-4ddd-8ddd-dddddddddddd','11111111-1111-4111-8111-111111111111',gen_random_uuid(),'monthly',1990,'ready','preapproval1','https://www.mercadopago.com.br/x');
create function pg_temp.payment_doc(pid text,st text,changed timestamptz) returns jsonb language sql as $$
select jsonb_build_object('checkout_id','cccccccc-cccc-4ccc-8ccc-cccccccccccc','payment_id',pid,'invoice_id','invoice-'||pid,
 'status',st,'provider_updated_at',changed,'amount_cents',1990,'refunded_cents',case when st='refunded' then 1990 else 0 end,
 'currency','BRL','period_start',now()-interval '1 day','period_end',((now()-interval '1 day') at time zone 'UTC'+interval '1 month') at time zone 'UTC','provider_resource_id','preapproval1'); $$;
create function pg_temp.event(pid text) returns uuid language plpgsql as $$ declare e uuid;begin
insert into payment_events(provider_event_id,event_type,resource_id,payload,payload_sha256) values(gen_random_uuid()::text,'payment',pid,'{}',repeat('a',64)) returning id into e;return e;end $$;
insert into payment_events(id,provider_event_id,event_type,resource_id,payload,payload_sha256) values('eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee','mandate-1','subscription_preapproval','preapproval1','{}',repeat('a',64));
select lives_ok($$select record_verified_mandate('eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee',jsonb_build_object('checkout_id','cccccccc-cccc-4ccc-8ccc-cccccccccccc','provider_resource_id','preapproval1','status','authorized','provider_updated_at',now()))$$,'mandate authorization can be recorded');
select is((select count(*) from licenses),0::bigint,'authorized mandate alone creates no license');
select ok(not has_function_privilege('authenticated','public.record_verified_mandate(uuid,jsonb)','EXECUTE'),'mandate backend only');
select lives_ok($$select reconcile_payment(pg_temp.event('p1'),pg_temp.payment_doc('p1','approved',now()-interval '1 minute'))$$,'approved creates commercial license');
select is((select status::text from licenses),'active','license active from paid period');
select is((select valid_until from licenses),(pg_temp.payment_doc('p1','approved',now())->>'period_end')::timestamptz,'expiry anchored to invoice not delivery');
select lives_ok($$select reconcile_payment(pg_temp.event('p1'),pg_temp.payment_doc('p1','approved',now()-interval '1 minute'))$$,'duplicate resource no extension');
select is((select count(*) from verified_payments),1::bigint,'one financial contribution');
select throws_ok($$select reconcile_payment(pg_temp.event('p1'),pg_temp.payment_doc('p1','rejected',now()-interval '1 minute'))$$,'P0001','conflicting resource version','equal timestamp different state rejected');
select lives_ok($$select reconcile_payment(pg_temp.event('p1'),pg_temp.payment_doc('p1','pending',now()-interval '2 minutes'))$$,'older event safely ignored');
select is((select status::text from licenses),'active','older pending cannot revoke paid period');
select throws_ok($$select reconcile_payment(pg_temp.event('p2'),pg_temp.payment_doc('p2','approved',now())||'{"amount_cents":1}')$$,'P0001','payment mismatch','wrong price cannot grant');
select is((select count(*) from verified_payments),1::bigint,'failure rolls back ledger');
select lives_ok($$select reconcile_payment(pg_temp.event('p2'),pg_temp.payment_doc('p2','approved',now()))$$,'another approved resource recorded');
select lives_ok($$select reconcile_payment(pg_temp.event('p1'),pg_temp.payment_doc('p1','refunded',now()))$$,'refund updates only its contribution');
select is((select status::text from licenses),'active','other paid resource preserves license');
select lives_ok($$select reconcile_payment(pg_temp.event('p2'),pg_temp.payment_doc('p2','refunded',now()+interval '1 second'))$$,'final refund applied');
select is((select status::text from licenses),'expired','no paid contribution disables license');
select throws_ok($$select reconcile_payment(pg_temp.event('future'),pg_temp.payment_doc('future','approved',now())||jsonb_build_object('period_start',now()+interval '1 day','period_end',((now()+interval '1 day') at time zone 'UTC'+interval '1 month') at time zone 'UTC'))$$,'P0001','invalid billing period','future period deferred rather than authorizing a gap');
select throws_ok($$select reconcile_payment(pg_temp.event('p1'),pg_temp.payment_doc('p1','approved',now()-interval '3 minutes')||jsonb_build_object('period_start',now()-interval '2 days','period_end',((now()-interval '2 days') at time zone 'UTC'+interval '1 month') at time zone 'UTC'))$$,'P0001','immutable payment binding','older resource cannot change invoice period');
select throws_ok($$select reconcile_payment(pg_temp.event('other'),pg_temp.payment_doc('p1','approved',now()))$$,'P0001','event mismatch','event resource must match normalized payment');
select lives_ok($$select reconcile_payment(pg_temp.event('partial'),pg_temp.payment_doc('partial','approved',now())||'{"refunded_cents":1}')$$,'partial refund recorded');
select is((select status::text from licenses),'expired','partial refund does not grant entitlement');
update licenses set status='blocked';
select lives_ok($$select reconcile_payment(pg_temp.event('held'),pg_temp.payment_doc('held','approved',now()))$$,'payment recorded during administrative hold');
select is((select status::text from licenses),'blocked','payment cannot bypass administrative hold with another license');
select ok(not has_table_privilege('authenticated','public.verified_payments','SELECT'),'raw financial ledger not exposed to authenticated clients');
update devices set revoked_at=now();
select throws_ok($$select reconcile_payment(pg_temp.event('p3'),pg_temp.payment_doc('p3','approved',now()))$$,'P0001','device revoked','payment cannot reactivate device');
select ok((select relrowsecurity from pg_class where oid='public.verified_payments'::regclass),'financial ledger RLS enabled');
insert into businesses(id,name,created_by) values('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb','B','11111111-1111-4111-8111-111111111111');
insert into devices(id,business_id,installation_hash) values('ffffffff-ffff-4fff-8fff-ffffffffffff','bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',repeat('b',64));
insert into checkout_intents(id,business_id,device_id,actor_id,request_key,plan,amount_cents,state,provider_resource_id,checkout_url)
values('99999999-9999-4999-8999-999999999999','bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb','ffffffff-ffff-4fff-8fff-ffffffffffff','11111111-1111-4111-8111-111111111111',gen_random_uuid(),'lifetime',1990,'ready','preference1','https://www.mercadopago.com.br/x');
create function pg_temp.lifetime_doc(st text,refund integer,changed timestamptz) returns jsonb language sql as $$
select pg_temp.payment_doc('life',st,changed)||jsonb_build_object('checkout_id','99999999-9999-4999-8999-999999999999','provider_resource_id','preference1','invoice_id',null,'period_start',null,'period_end',null,'refunded_cents',refund); $$;
select lives_ok($$select reconcile_payment(pg_temp.event('life'),pg_temp.lifetime_doc('approved',0,now()-interval '1 minute'))$$,'approved lifetime grants license');
select is((select status::text from licenses where business_id='bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),'active','lifetime active');
select is((select valid_until from licenses where business_id='bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),null::timestamptz,'lifetime has no rolling expiry');
select lives_ok($$select reconcile_payment(pg_temp.event('life'),pg_temp.lifetime_doc('approved',1,now()))$$,'partial lifetime refund applied');
select is((select status::text from licenses where business_id='bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),'expired','refunded lifetime cannot be signed');
update devices set revoked_at=null;
select throws_ok($$select reconcile_payment(pg_temp.event('life'),pg_temp.payment_doc('life','approved',now()-interval '2 minutes'))$$,'P0001','immutable payment binding','foreign checkout cannot hijack an old payment binding');
select * from finish();
rollback;
