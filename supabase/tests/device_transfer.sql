begin;
select no_plan();
select has_function('public','list_owned_businesses',array[]::text[],'owner business discovery RPC exists');
select has_function('public','transfer_device',array['uuid','uuid','text'],'idempotent transfer RPC exists');
select has_function('public','recover_checkout',array['uuid','uuid'],'ready checkout recovery RPC exists');
select has_table('public','device_transfer_requests','transfer request ledger exists');
insert into auth.users(id,raw_user_meta_data) values
('71000000-0000-4000-8000-000000000001','{}'),('71000000-0000-4000-8000-000000000002','{}'),
('71000000-0000-4000-8000-000000000003','{}'),('71000000-0000-4000-8000-000000000004','{}');
insert into businesses(id,name,timezone,created_by) values
('72000000-0000-4000-8000-000000000001','Trial','America/Sao_Paulo','71000000-0000-4000-8000-000000000001'),
('72000000-0000-4000-8000-000000000002','Before trial','America/Sao_Paulo','71000000-0000-4000-8000-000000000002'),
('72000000-0000-4000-8000-000000000003','Monthly','America/Sao_Paulo','71000000-0000-4000-8000-000000000001'),
('72000000-0000-4000-8000-000000000004','Lifetime','America/Sao_Paulo','71000000-0000-4000-8000-000000000001');
insert into memberships(business_id,user_id,role) select id,created_by,'owner' from businesses;
insert into memberships values('72000000-0000-4000-8000-000000000001','71000000-0000-4000-8000-000000000003','manager',now());
insert into devices(id,business_id,installation_hash) values
('73000000-0000-4000-8000-000000000001','72000000-0000-4000-8000-000000000001',repeat('a',64)),
('73000000-0000-4000-8000-000000000002','72000000-0000-4000-8000-000000000002',repeat('b',64)),
('73000000-0000-4000-8000-000000000003','72000000-0000-4000-8000-000000000003',repeat('c',64)),
('73000000-0000-4000-8000-000000000004','72000000-0000-4000-8000-000000000004',repeat('d',64));
insert into business_registration_requests(actor_id,request_key,name,timezone,installation_hash,business_id,device_id)
 select b.created_by,d.id,b.name,b.timezone,d.installation_hash,b.id,d.id from businesses b join devices d on d.business_id=b.id;
create temp table test_transfer_results(name text primary key,result jsonb);
grant all on test_transfer_results to authenticated;
set local role authenticated;
select throws_ok($$select list_owned_businesses()$$,'P0001','not authenticated','discovery requires authentication');
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000001',gen_random_uuid(),repeat('e',64))$$,'P0001','not authenticated','transfer requires authentication');
select set_config('request.jwt.claim.sub','71000000-0000-4000-8000-000000000003',true);
select is(list_owned_businesses(),'{"businesses":[]}'::jsonb,'manager does not discover owner-only businesses');
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000001',gen_random_uuid(),repeat('e',64))$$,'P0001','not authorized','manager cannot transfer');
select set_config('request.jwt.claim.sub','71000000-0000-4000-8000-000000000004',true);
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000001',gen_random_uuid(),repeat('e',64))$$,'P0001','not authorized','other user cannot transfer');
select set_config('request.jwt.claim.sub','71000000-0000-4000-8000-000000000001',true);
select is(jsonb_array_length(list_owned_businesses()->'businesses'),3,'owner discovers exactly own businesses');
select throws_ok($$select transfer_device(null,gen_random_uuid(),repeat('e',64))$$,'P0001','invalid input','null business rejected');
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000001',null,repeat('e',64))$$,'P0001','invalid input','null key rejected');
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000001',gen_random_uuid(),'bad')$$,'P0001','invalid input','invalid installation rejected');
select activate_trial('72000000-0000-4000-8000-000000000001','73000000-0000-4000-8000-000000000001');
insert into test_transfer_results values('trial_before',(select to_jsonb(l) from licenses l where business_id='72000000-0000-4000-8000-000000000001'));
insert into test_transfer_results values('trial',transfer_device('72000000-0000-4000-8000-000000000001','74000000-0000-4000-8000-000000000001',repeat('E',64)));
select is(transfer_device('72000000-0000-4000-8000-000000000001','74000000-0000-4000-8000-000000000001',repeat('e',64)),(select result from test_transfer_results where name='trial'),'normalized replay is identical');
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000001','74000000-0000-4000-8000-000000000001',repeat('f',64))$$,'P0001','request conflict','same key cannot change destination');
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000003','74000000-0000-4000-8000-000000000001',repeat('e',64))$$,'P0001','request conflict','same key cannot change business');
select is((select count(*) from devices where business_id='72000000-0000-4000-8000-000000000001' and revoked_at is null),1::bigint,'exactly one active device after transfer');
select ok((select revoked_at is not null from devices where id='73000000-0000-4000-8000-000000000001'),'old installation revoked');
select is((select device_id::text from licenses where business_id='72000000-0000-4000-8000-000000000001'),(select result->>'device_id' from test_transfer_results where name='trial'),'trial license moves to target');
select is((select to_jsonb(l)-'device_id'-'updated_at' from licenses l where business_id='72000000-0000-4000-8000-000000000001'),(select result-'device_id'-'updated_at' from test_transfer_results where name='trial_before'),'trial plan status and expiry unchanged');
select throws_ok($$select recover_business(repeat('a',64))$$,'P0001','device revoked','old installation recovery stays revoked');
select is(recover_business(repeat('e',64))->>'device_id',(select result->>'device_id' from test_transfer_results where name='trial'),'destination recovers transferred identity');
reset role;
select is((select count(*) from trial_device_claims where business_id='72000000-0000-4000-8000-000000000001'),2::bigint,'old and new trial device claims retained');
select is((select count(*) from audit_events where action='device.transferred'),1::bigint,'replay does not duplicate audit');
select ok((select relrowsecurity from pg_class where oid='public.device_transfer_requests'::regclass),'transfer ledger has RLS');
select ok(not has_table_privilege('authenticated','public.device_transfer_requests','INSERT,UPDATE,DELETE'),'clients cannot mutate transfer ledger');
select ok(not has_function_privilege('anon','public.transfer_device(uuid,uuid,text)','EXECUTE'),'anonymous transfer forbidden');
select ok(not has_function_privilege('anon','public.list_owned_businesses()','EXECUTE'),'anonymous discovery forbidden');
select ok(not has_function_privilege('anon','public.recover_checkout(uuid,uuid)','EXECUTE'),'anonymous checkout recovery forbidden');
insert into trial_device_claims values(repeat('f',64),'72000000-0000-4000-8000-000000000002',now());
set local role authenticated;
select set_config('request.jwt.claim.sub','71000000-0000-4000-8000-000000000001',true);
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000001',gen_random_uuid(),repeat('f',64))$$,'P0001','trial device already claimed','active trial cannot move onto another business claimed installation');
select is((select count(*) from device_transfer_requests),1::bigint,'failed transfer leaves no request');
select set_config('request.jwt.claim.sub','71000000-0000-4000-8000-000000000002',true);
select is((select count(*) from device_transfer_requests),0::bigint,'other actor cannot read transfer ledger');
insert into test_transfer_results values('pretrial',transfer_device('72000000-0000-4000-8000-000000000002','74000000-0000-4000-8000-000000000002',repeat('1',64)));
reset role;
select is((select count(*) from trial_device_claims where installation_hash=repeat('1',64)),0::bigint,'transfer before trial never consumes destination claim');
select ok((select trial_started_at is null from businesses where id='72000000-0000-4000-8000-000000000002'),'transfer does not activate trial');
set local role authenticated;
select set_config('request.jwt.claim.sub','71000000-0000-4000-8000-000000000002',true);
select lives_ok($$select activate_trial('72000000-0000-4000-8000-000000000002',(select (result->>'device_id')::uuid from test_transfer_results where name='pretrial'))$$,'first trial remains available after pretrial transfer');
reset role;
-- Administrative holds and uncertain checkouts must not be escaped by moving devices.
insert into licenses(business_id,device_id,plan,status,valid_until) values('72000000-0000-4000-8000-000000000004','73000000-0000-4000-8000-000000000004','lifetime','blocked',null);
set local role authenticated;
select set_config('request.jwt.claim.sub','71000000-0000-4000-8000-000000000001',true);
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000004',gen_random_uuid(),repeat('2',64))$$,'P0001','administratively blocked','blocked license prevents transfer');
reset role;
update licenses set status='revoked' where business_id='72000000-0000-4000-8000-000000000004';
set local role authenticated;
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000004',gen_random_uuid(),repeat('2',64))$$,'P0001','administratively blocked','revoked license prevents transfer');
reset role;
update licenses set status='active' where business_id='72000000-0000-4000-8000-000000000004';
insert into subscriptions(business_id,plan,status) values('72000000-0000-4000-8000-000000000004','lifetime','blocked');
set local role authenticated;
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000004',gen_random_uuid(),repeat('2',64))$$,'P0001','administratively blocked','blocked subscription prevents transfer');
reset role;
update subscriptions set status='active' where business_id='72000000-0000-4000-8000-000000000004';
insert into checkout_intents(id,business_id,device_id,actor_id,request_key,plan,amount_cents,state)
 values('75000000-0000-4000-8000-000000000004','72000000-0000-4000-8000-000000000004','73000000-0000-4000-8000-000000000004','71000000-0000-4000-8000-000000000001',gen_random_uuid(),'lifetime',19900,'creating');
set local role authenticated;
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000004',gen_random_uuid(),repeat('2',64))$$,'P0001','checkout unresolved','creating checkout blocks transfer');
reset role;
update checkout_intents set state='uncertain' where id='75000000-0000-4000-8000-000000000004';
set local role authenticated;
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000004',gen_random_uuid(),repeat('2',64))$$,'P0001','checkout unresolved','uncertain checkout blocks transfer');
select is(recover_checkout('72000000-0000-4000-8000-000000000004','73000000-0000-4000-8000-000000000004'),'{"found":false}'::jsonb,'uncertain checkout never exposed as ready');
reset role;
update checkout_intents set state='ready',provider_resource_id='transfer-lifetime',checkout_url='https://www.mercadopago.com.br/transfer-ready',actor_id='71000000-0000-4000-8000-000000000003' where id='75000000-0000-4000-8000-000000000004';
set local role authenticated;
insert into test_transfer_results values('lifetime',transfer_device('72000000-0000-4000-8000-000000000004','74000000-0000-4000-8000-000000000004',repeat('2',64)));
select is(recover_checkout('72000000-0000-4000-8000-000000000004',(select (result->>'device_id')::uuid from test_transfer_results where name='lifetime')),
 '{"found":true,"state":"ready","checkoutUrl":"https://www.mercadopago.com.br/transfer-ready"}'::jsonb,'owner recovers same ready URL originally created by another admin');
select throws_ok($$select recover_checkout('72000000-0000-4000-8000-000000000004','73000000-0000-4000-8000-000000000004')$$,'P0001','device revoked','old device cannot recover checkout');
select is((select plan::text from licenses where business_id='72000000-0000-4000-8000-000000000004'),'lifetime','lifetime plan preserved');
select ok((select valid_until is null from licenses where business_id='72000000-0000-4000-8000-000000000004'),'lifetime remains nonexpiring');
select is((select actor_id::text from checkout_intents where id='75000000-0000-4000-8000-000000000004'),'71000000-0000-4000-8000-000000000003','checkout actor is preserved');
reset role;
-- A real locally normalized monthly payment creates the contribution before transfer.
insert into checkout_intents(id,business_id,device_id,actor_id,request_key,plan,amount_cents,state,provider_resource_id,checkout_url)
 values('75000000-0000-4000-8000-000000000003','72000000-0000-4000-8000-000000000003','73000000-0000-4000-8000-000000000003','71000000-0000-4000-8000-000000000001',gen_random_uuid(),'monthly',1990,'closed','transfer-monthly','https://www.mercadopago.com.br/old-paid');
insert into payment_events(id,provider_event_id,event_type,resource_id,payload,payload_sha256) values
 ('76000000-0000-4000-8000-000000000001','transfer-approved','payment','transfer-payment',
 jsonb_build_object('checkout_id','75000000-0000-4000-8000-000000000003','payment_id','transfer-payment','invoice_id','transfer-invoice','status','approved','provider_updated_at',now()-interval '1 minute','amount_cents',1990,'refunded_cents',0,'currency','BRL','period_start',now()-interval '1 day','period_end',((now()-interval '1 day') at time zone 'UTC'+interval '1 month') at time zone 'UTC','provider_resource_id','transfer-monthly'),repeat('a',64));
select reconcile_payment(id,payload) from payment_events where id='76000000-0000-4000-8000-000000000001';
insert into test_transfer_results values('monthly_before',(select to_jsonb(l) from licenses l where business_id='72000000-0000-4000-8000-000000000003'));
set local role authenticated;
insert into test_transfer_results values('monthly',transfer_device('72000000-0000-4000-8000-000000000003','74000000-0000-4000-8000-000000000003',repeat('3',64)));
select is((select to_jsonb(l)-'device_id'-'updated_at' from licenses l where business_id='72000000-0000-4000-8000-000000000003'),(select result-'device_id'-'updated_at' from test_transfer_results where name='monthly_before'),'monthly status periods and subscription preserved');
select is((select device_id::text from checkout_intents where id='75000000-0000-4000-8000-000000000003'),(select result->>'device_id' from test_transfer_results where name='monthly'),'closed checkout moves too');
reset role;
insert into payment_events(id,provider_event_id,event_type,resource_id,payload,payload_sha256)
 select '76000000-0000-4000-8000-000000000002','transfer-refund','payment',resource_id,payload||jsonb_build_object('status','refunded','refunded_cents',1990,'provider_updated_at',now()),payload_sha256 from payment_events where id='76000000-0000-4000-8000-000000000001';
select lives_ok($$select reconcile_payment(id,payload) from payment_events where id='76000000-0000-4000-8000-000000000002'$$,'late refund of closed checkout succeeds after transfer');
select is((select status::text from licenses where business_id='72000000-0000-4000-8000-000000000003'),'expired','refund removes target entitlement');
select is((select count(*) from verified_payments where payment_id='transfer-payment'),1::bigint,'transfer preserves payment ledger identity');
-- Same active pair referenced by registration and transfer is not ambiguous.
set local role authenticated;
select transfer_device('72000000-0000-4000-8000-000000000001','74000000-0000-4000-8000-000000000005',repeat('a',64));
select lives_ok($$select recover_business(repeat('a',64))$$,'registration plus transfer to same pair deduplicates');
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000001','74000000-0000-4000-8000-000000000001',repeat('e',64))$$,'P0001','device revoked','old replay cannot undo later transfer');
reset role;
update businesses set name='Renamed business',timezone='UTC' where id='72000000-0000-4000-8000-000000000001';
set local role authenticated;
select is(recover_business(repeat('a',64))->>'name','Renamed business','recovery uses current business name');
select is(recover_business(repeat('a',64))->>'timezone','UTC','recovery uses current business timezone');
reset role;
-- Late failure must atomically preserve the previous device, license and ledger.
create function pg_temp.fail_transfer_audit() returns trigger language plpgsql as $$begin if new.action='device.transferred' then raise exception 'test audit failure';end if;return new;end$$;
create trigger fail_transfer_audit before insert on audit_events for each row execute function pg_temp.fail_transfer_audit();
set local role authenticated;
select throws_ok($$select transfer_device('72000000-0000-4000-8000-000000000001','74000000-0000-4000-8000-000000000006',repeat('4',64))$$,'P0001','test audit failure','late failure propagates');
select is((select count(*) from devices where business_id='72000000-0000-4000-8000-000000000001' and installation_hash=repeat('4',64)),0::bigint,'late failure rolls back new device');
select ok((select revoked_at is null from devices where id='73000000-0000-4000-8000-000000000001'),'late failure keeps old device active');
select is((select count(*) from device_transfer_requests where request_key='74000000-0000-4000-8000-000000000006'),0::bigint,'late failure rolls back ledger');
reset role;
select * from finish();
rollback;
