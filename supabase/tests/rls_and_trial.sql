begin;
select plan(24);

select has_table('public', 'licenses', 'licenses exists');
select has_table('public', 'payment_events', 'payment events exists');
select ok((select relrowsecurity from pg_class where oid='public.licenses'::regclass), 'licenses RLS enabled');
select ok((select relrowsecurity from pg_class where oid='public.payment_events'::regclass), 'payments RLS enabled');
select col_is_unique('public', 'payment_events', array['provider','provider_event_id'], 'webhook events idempotent');
select ok(exists(select 1 from pg_indexes where indexname='one_live_license_per_device'), 'one active license per device');
select ok(not exists(
  select 1 from pg_policies where schemaname='public' and tablename in ('subscriptions','licenses','payment_events')
  and cmd in ('INSERT','UPDATE','DELETE') and roles @> array['authenticated']::name[]
), 'clients cannot mutate commercial state');

select ok(not has_column_privilege('authenticated','public.profiles','trial_used_at','UPDATE'), 'cannot reset user trial');
select ok(not has_column_privilege('authenticated','public.businesses','trial_started_at','UPDATE'), 'cannot reset business trial');
select ok(not has_column_privilege('authenticated','public.devices','installation_hash','UPDATE'), 'cannot replace device fingerprint');
select ok(not has_table_privilege('authenticated','public.memberships','INSERT'), 'cannot promote membership');
select ok(not has_table_privilege('authenticated','public.payment_events','SELECT'), 'raw payment payload private');
select ok(not has_function_privilege('authenticated','public.apply_payment_event(uuid,text,text,public.license_status,timestamptz,timestamptz)','EXECUTE'), 'payment mutation backend only');

insert into auth.users(id,raw_user_meta_data) values
('11111111-1111-4111-8111-111111111111','{"name":"A"}'),
('22222222-2222-4222-8222-222222222222','{"name":"B"}');
insert into public.businesses(id,name,created_by) values
('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','A','11111111-1111-4111-8111-111111111111'),
('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb','B','22222222-2222-4222-8222-222222222222');
insert into public.memberships(business_id,user_id,role) values
('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','11111111-1111-4111-8111-111111111111','owner'),
('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb','22222222-2222-4222-8222-222222222222','owner');
insert into public.devices(id,business_id,installation_hash) values
('dddddddd-dddd-4ddd-8ddd-dddddddddddd','aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',repeat('a',64));
set local role authenticated;
select set_config('request.jwt.claim.sub','11111111-1111-4111-8111-111111111111',true);
select is((select count(*) from public.businesses),1::bigint,'RLS limits business visibility');
select throws_ok($$update public.profiles set trial_used_at=null where id='11111111-1111-4111-8111-111111111111'$$,'42501',null,'trial marker cannot be reset');
select lives_ok($$select public.activate_trial('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','dddddddd-dddd-4ddd-8ddd-dddddddddddd')$$,'first trial activation succeeds');
select is((select valid_until-activated_at from public.licenses where business_id='aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'),interval '7 days','trial lasts exactly seven days');
select throws_ok($$select public.activate_trial('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','dddddddd-dddd-4ddd-8ddd-dddddddddddd')$$,'P0001','trial already used','trial cannot be repeated');
select set_config('request.jwt.claim.sub','22222222-2222-4222-8222-222222222222',true);
select is((select count(*) from public.licenses),0::bigint,'other user cannot read trial license');
reset role;
insert into public.subscriptions(id,business_id,plan,status) values
('cccccccc-cccc-4ccc-8ccc-cccccccccccc','aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','monthly','past_due');
update public.licenses set subscription_id='cccccccc-cccc-4ccc-8ccc-cccccccccccc' where business_id='aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
insert into public.payment_resource_bindings(resource_id,event_type,subscription_id) values
('pay1','payment','cccccccc-cccc-4ccc-8ccc-cccccccccccc');
insert into public.payment_events(id,provider_event_id,event_type,resource_id,payload,payload_sha256) values
('eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee','event1','payment','pay1','{}','test'),
('eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeef','event2','payment','pay1','{}','test'),
('eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeed','event3','payment','unknown','{}','test');
select lives_ok($$select public.apply_payment_event('eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee','pay1','payment','active',now(),null)$$,'bound payment processed');
select is((select status::text from public.licenses where business_id='aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'),'active','payment updates linked license');
select lives_ok($$select public.apply_payment_event('eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee','pay1','payment','revoked',now(),null)$$,'duplicate event is no-op');
select public.apply_payment_event('eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeef','pay1','payment','revoked',now()-interval '1 minute',null);
select is((select status::text from public.licenses where business_id='aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'),'active','out of order event cannot overwrite newer state');
select throws_ok($$select public.apply_payment_event('eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeed','unknown','payment','active',now(),null)$$,'P0001','unbound payment resource','unbound payment cannot grant license');
select * from finish();
rollback;
