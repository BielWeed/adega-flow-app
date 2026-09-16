-- No entitlement is granted by checkout creation or subscription authorization.
create table public.checkout_intents (
 id uuid primary key default gen_random_uuid(),
 business_id uuid not null references public.businesses(id),
 device_id uuid not null,
 actor_id uuid not null references public.profiles(id),
 request_key uuid not null,
 plan public.license_plan not null check(plan in ('monthly','lifetime')),
 amount_cents integer not null check(amount_cents between 1 and 99999999),
 currency text not null default 'BRL' check(currency='BRL'),
 state text not null default 'creating' check(state in ('creating','uncertain','ready','closed')),
 provider_resource_id text unique,
 checkout_url text,
 provider_validation text not null default 'pending' check(provider_validation in ('pending','verified')),
 created_at timestamptz not null default now(), updated_at timestamptz not null default now(),
 unique(actor_id,request_key),
 foreign key(device_id,business_id) references public.devices(id,business_id),
 check(state<>'ready' or (provider_resource_id is not null and checkout_url is not null))
);
create unique index one_open_checkout_per_business on public.checkout_intents(business_id) where state<>'closed';
alter table public.checkout_intents enable row level security;
revoke all on public.checkout_intents from anon,authenticated;
grant select on public.checkout_intents to authenticated;
grant all on public.checkout_intents to service_role;
create policy checkout_admin_read on public.checkout_intents for select to authenticated using(public.is_business_admin(business_id));

create function public.begin_checkout(p_actor uuid,p_business uuid,p_device uuid,p_key uuid,p_plan public.license_plan,p_amount integer)
returns jsonb language plpgsql security definer set search_path=public,pg_temp as $$
declare existing public.checkout_intents; trial_end timestamptz;
begin
 if p_actor is null or p_business is null or p_device is null or p_key is null or p_plan is null or p_plan not in ('monthly','lifetime') or p_amount is null or p_amount not between 1 and 99999999 then raise exception 'invalid input'; end if;
 if not exists(select 1 from memberships where business_id=p_business and user_id=p_actor and role in ('owner','manager')) then raise exception 'not authorized'; end if;
 -- Acquire the actor FK lock before business, matching activate_trial's order.
 -- Otherwise its profile FOR UPDATE can deadlock with the later intent INSERT.
 perform 1 from profiles where id=p_actor for key share;
 perform 1 from businesses where id=p_business for update;
 if not exists(select 1 from devices where id=p_device and business_id=p_business and revoked_at is null) then raise exception 'invalid device'; end if;
 select max(valid_until) into trial_end from licenses where business_id=p_business and plan='trial' and status='trialing' and revoked_at is null and valid_until>now();
 if trial_end is not null then return jsonb_build_object('state','trial_active','trial_until',trial_end,'should_create',false); end if;
 select * into existing from checkout_intents where actor_id=p_actor and request_key=p_key;
 if found then
   if existing.business_id<>p_business or existing.device_id<>p_device or existing.plan<>p_plan or existing.amount_cents<>p_amount then raise exception 'request conflict'; end if;
   return to_jsonb(existing)||jsonb_build_object('should_create',false);
 end if;
 if exists(select 1 from checkout_intents where business_id=p_business and state<>'closed') then raise exception 'checkout already open'; end if;
 insert into checkout_intents(business_id,device_id,actor_id,request_key,plan,amount_cents) values(p_business,p_device,p_actor,p_key,p_plan,p_amount) returning * into existing;
 return to_jsonb(existing)||jsonb_build_object('should_create',true);
end $$;
revoke all on function public.begin_checkout(uuid,uuid,uuid,uuid,public.license_plan,integer) from public,anon,authenticated;
grant execute on function public.begin_checkout(uuid,uuid,uuid,uuid,public.license_plan,integer) to service_role;

create function public.complete_checkout(p_id uuid,p_resource text,p_url text)
returns void language plpgsql security definer set search_path=public,pg_temp as $$
begin
 if p_resource is null or p_resource !~ '^[a-zA-Z0-9_-]{1,200}$' or p_url is null or length(p_url)>2048 or p_url !~ '^https://(www\.)?mercadopago\.com\.br/' then raise exception 'invalid provider result'; end if;
 update checkout_intents set state='ready',provider_resource_id=p_resource,checkout_url=p_url,updated_at=now() where id=p_id and state='creating';
 if not found then raise exception 'checkout claim unavailable'; end if;
end $$;
revoke all on function public.complete_checkout(uuid,text,text) from public,anon,authenticated;
grant execute on function public.complete_checkout(uuid,text,text) to service_role;

-- Both orderings serialize on businesses: a live trial blocks begin_checkout,
-- and an outstanding checkout blocks trial activation without consuming it.
-- Preserve profile -> business lock order from the original antifraud routine.
create or replace function public.activate_trial(p_business uuid, p_device uuid) returns public.licenses language plpgsql security definer set search_path=public,pg_temp as $$
declare result public.licenses; owner_id uuid;
begin
  if not is_business_admin(p_business) then raise exception 'not authorized'; end if;
  if not exists(select 1 from devices where id=p_device and business_id=p_business and revoked_at is null) then raise exception 'invalid device'; end if;
  select user_id into owner_id from memberships where business_id=p_business and role='owner' order by created_at limit 1;
  if owner_id is null then raise exception 'missing owner'; end if;
  perform 1 from profiles where id=owner_id for update;
  perform 1 from businesses where id=p_business for update;
  if exists(select 1 from checkout_intents where business_id=p_business and state<>'closed') then raise exception 'checkout already open'; end if;
  if exists(select 1 from profiles where id=owner_id and trial_used_at is not null)
    or exists(select 1 from businesses where id=p_business and trial_started_at is not null)
    or exists(select 1 from trial_device_claims c join devices d on d.installation_hash=c.installation_hash where d.id=p_device)
  then raise exception 'trial already used'; end if;
  insert into trial_device_claims(installation_hash,business_id) select installation_hash,p_business from devices where id=p_device;
  update profiles set trial_used_at=now() where id=owner_id; update businesses set trial_started_at=now() where id=p_business;
  insert into licenses(business_id,device_id,plan,status,valid_until,offline_grace_until) values(p_business,p_device,'trial','trialing',now()+interval '7 days',now()+interval '7 days') returning * into result;
  return result;
end $$;
revoke all on function public.activate_trial(uuid,uuid) from public;
grant execute on function public.activate_trial(uuid,uuid) to authenticated;
