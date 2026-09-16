create table public.device_transfer_requests (
 actor_id uuid not null references public.profiles(id),
 request_key uuid not null,
 business_id uuid not null references public.businesses(id),
 installation_hash text not null check(installation_hash ~ '^[0-9a-f]{64}$'),
 device_id uuid not null,
 name text not null,
 timezone text not null,
 created_at timestamptz not null default now(),
 primary key(actor_id,request_key),
 foreign key(device_id,business_id) references public.devices(id,business_id)
);
create index device_transfer_recovery on public.device_transfer_requests(actor_id,installation_hash);
alter table public.device_transfer_requests enable row level security;
revoke all on public.device_transfer_requests from anon,authenticated;
grant select on public.device_transfer_requests to authenticated;
grant all on public.device_transfer_requests to service_role;
create policy transfer_actor_read on public.device_transfer_requests for select to authenticated using(actor_id=(select auth.uid()));

create function public.list_owned_businesses() returns jsonb
language plpgsql security definer set search_path=public,pg_temp as $$
declare actor uuid:=auth.uid(); result jsonb;
begin
 if actor is null then raise exception 'not authenticated'; end if;
 select coalesce(jsonb_agg(jsonb_build_object('business_id',b.id,'name',b.name,'timezone',b.timezone) order by b.name,b.id),'[]'::jsonb)
 into result from (
  select b.id,b.name,b.timezone from businesses b join memberships m on m.business_id=b.id
  where m.user_id=actor and m.role='owner' order by b.name,b.id limit 100
 ) b;
 return jsonb_build_object('businesses',result);
end $$;
revoke all on function public.list_owned_businesses() from public,anon;
grant execute on function public.list_owned_businesses() to authenticated;

create function public.transfer_device(p_business uuid,p_request_key uuid,p_installation_hash text) returns jsonb
language plpgsql security definer set search_path=public,pg_temp as $$
declare actor uuid:=auth.uid(); normalized_hash text:=lower(p_installation_hash);
 prior public.device_transfer_requests; business public.businesses; target uuid; claimed_by uuid;
begin
 if actor is null then raise exception 'not authenticated'; end if;
 if p_business is null or p_request_key is null or normalized_hash is null or normalized_hash !~ '^[0-9a-f]{64}$'
 then raise exception 'invalid input'; end if;
 -- Match trial, checkout and reconciliation: actor/profile first, then business.
 perform 1 from profiles where id=actor for update;
 if not found then raise exception 'profile missing'; end if;
 select * into business from businesses where id=p_business for update;
 if not found or not exists(select 1 from memberships where business_id=p_business and user_id=actor and role='owner')
 then raise exception 'not authorized'; end if;
 select * into prior from device_transfer_requests where actor_id=actor and request_key=p_request_key;
 if found then
  if prior.business_id<>p_business or prior.installation_hash<>normalized_hash then raise exception 'request conflict'; end if;
  if not exists(select 1 from devices where id=prior.device_id and business_id=p_business and revoked_at is null)
  then raise exception 'device revoked'; end if;
 end if;
 if exists(select 1 from licenses where business_id=p_business and (status in ('blocked','revoked') or revoked_at is not null))
  or exists(select 1 from subscriptions where business_id=p_business and status in ('blocked','revoked'))
 then raise exception 'administratively blocked'; end if;
 if exists(select 1 from checkout_intents where business_id=p_business and state in ('creating','uncertain'))
 then raise exception 'checkout unresolved'; end if;
 if prior.actor_id is not null then
  return jsonb_build_object('business_id',prior.business_id,'device_id',prior.device_id,'request_key',prior.request_key,'name',prior.name,'timezone',prior.timezone);
 end if;
 -- An installation becomes trial-used only after this establishment actually used its trial.
 -- Preserve all prior claims, including a different establishment's claim on a paid-plan destination.
 if business.trial_started_at is not null then
  insert into trial_device_claims(installation_hash,business_id) values(normalized_hash,p_business) on conflict(installation_hash) do nothing;
  select business_id into claimed_by from trial_device_claims where installation_hash=normalized_hash;
  if claimed_by<>p_business and exists(select 1 from licenses where business_id=p_business and plan='trial'
    and status='trialing' and revoked_at is null and valid_until>now()) then raise exception 'trial device already claimed'; end if;
 end if;
 insert into devices(business_id,installation_hash,label) values(p_business,normalized_hash,'Dispositivo transferido')
 on conflict(business_id,installation_hash) do update set revoked_at=null
 returning id into target;
 update devices set revoked_at=coalesce(revoked_at,now()) where business_id=p_business and id<>target;
 update licenses set device_id=target,updated_at=now() where business_id=p_business;
 -- Closed intents still receive refunds/chargebacks. Moving only open intents would strand those events.
 update checkout_intents set device_id=target,updated_at=now() where business_id=p_business;
 insert into device_transfer_requests(actor_id,request_key,business_id,installation_hash,device_id,name,timezone)
 values(actor,p_request_key,p_business,normalized_hash,target,business.name,business.timezone);
 insert into audit_events(business_id,actor_id,action,target_type,target_id)
 values(p_business,actor,'device.transferred','device',target::text);
 return jsonb_build_object('business_id',p_business,'device_id',target,'request_key',p_request_key,'name',business.name,'timezone',business.timezone);
end $$;
revoke all on function public.transfer_device(uuid,uuid,text) from public,anon;
grant execute on function public.transfer_device(uuid,uuid,text) to authenticated;

create or replace function public.recover_business(p_installation_hash text) returns jsonb
language plpgsql security definer set search_path=public,pg_temp as $$
declare actor uuid:=auth.uid(); normalized_hash text:=lower(p_installation_hash);
 history_count bigint; active_pairs jsonb; chosen jsonb;
begin
 if actor is null then raise exception 'not authenticated'; end if;
 if normalized_hash is null or normalized_hash !~ '^[0-9a-f]{64}$' then raise exception 'invalid input'; end if;
 perform 1 from profiles where id=actor for update;
 if not found then raise exception 'profile missing'; end if;
 with history as (
  select business_id,device_id,request_key,created_at from business_registration_requests where actor_id=actor and installation_hash=normalized_hash
  union all
  select business_id,device_id,request_key,created_at from device_transfer_requests where actor_id=actor and installation_hash=normalized_hash
 ), active as (
  select distinct on (h.business_id,h.device_id) h.* from history h join devices d on d.id=h.device_id and d.business_id=h.business_id
  where d.revoked_at is null order by h.business_id,h.device_id,h.created_at desc,h.request_key
 )
 select (select count(*) from history),coalesce(jsonb_agg(jsonb_build_object('found',true,'business_id',a.business_id,'device_id',a.device_id,
  'request_key',a.request_key,'name',b.name,'timezone',b.timezone,
  'is_owner',exists(select 1 from memberships m where m.business_id=a.business_id and m.user_id=actor and m.role='owner'))),'[]'::jsonb)
 into history_count,active_pairs from active a join businesses b on b.id=a.business_id;
 if history_count=0 then return jsonb_build_object('found',false); end if;
 if jsonb_array_length(active_pairs)=0 then raise exception 'device revoked'; end if;
 if jsonb_array_length(active_pairs)<>1 then raise exception 'ambiguous registration'; end if;
 chosen:=active_pairs->0;
 if not (chosen->>'is_owner')::boolean then raise exception 'membership missing'; end if;
 return chosen-'is_owner';
end $$;
revoke all on function public.recover_business(text) from public,anon;
grant execute on function public.recover_business(text) to authenticated;

create function public.recover_checkout(p_business uuid,p_device uuid) returns jsonb
language plpgsql security definer set search_path=public,pg_temp as $$
declare actor uuid:=auth.uid(); ready public.checkout_intents;
begin
 if actor is null then raise exception 'not authenticated'; end if;
 if p_business is null or p_device is null then raise exception 'invalid input'; end if;
 perform 1 from profiles where id=actor for key share;
 perform 1 from businesses where id=p_business for key share;
 if not exists(select 1 from memberships where business_id=p_business and user_id=actor and role='owner') then raise exception 'not authorized'; end if;
 if not exists(select 1 from devices where id=p_device and business_id=p_business and revoked_at is null) then raise exception 'device revoked'; end if;
 select * into ready from checkout_intents where business_id=p_business and device_id=p_device and state='ready';
 if not found then return jsonb_build_object('found',false); end if;
 return jsonb_build_object('found',true,'state','ready','checkoutUrl',ready.checkout_url);
end $$;
revoke all on function public.recover_checkout(uuid,uuid) from public,anon;
grant execute on function public.recover_checkout(uuid,uuid) to authenticated;

-- Revalidate the device AFTER waiting for the shared business lock. A transfer can
-- otherwise revoke the source between activate_trial's old precheck and its lock.
create or replace function public.activate_trial(p_business uuid,p_device uuid) returns public.licenses
language plpgsql security definer set search_path=public,pg_temp as $$
declare result public.licenses; owner_id uuid;
begin
 if not is_business_admin(p_business) then raise exception 'not authorized'; end if;
 select user_id into owner_id from memberships where business_id=p_business and role='owner' order by created_at limit 1;
 if owner_id is null then raise exception 'missing owner'; end if;
 perform 1 from profiles where id=owner_id for update;
 perform 1 from businesses where id=p_business for update;
 if not exists(select 1 from devices where id=p_device and business_id=p_business and revoked_at is null) then raise exception 'invalid device'; end if;
 if exists(select 1 from checkout_intents where business_id=p_business and state<>'closed') then raise exception 'checkout already open'; end if;
 if exists(select 1 from profiles where id=owner_id and trial_used_at is not null)
  or exists(select 1 from businesses where id=p_business and trial_started_at is not null)
  or exists(select 1 from trial_device_claims c join devices d on d.installation_hash=c.installation_hash where d.id=p_device)
 then raise exception 'trial already used'; end if;
 insert into trial_device_claims(installation_hash,business_id) select installation_hash,p_business from devices where id=p_device;
 update profiles set trial_used_at=now() where id=owner_id;
 update businesses set trial_started_at=now() where id=p_business;
 insert into licenses(business_id,device_id,plan,status,valid_until,offline_grace_until)
 values(p_business,p_device,'trial','trialing',now()+interval '7 days',now()+interval '7 days') returning * into result;
 return result;
end $$;
revoke all on function public.activate_trial(uuid,uuid) from public,anon;
grant execute on function public.activate_trial(uuid,uuid) to authenticated;
