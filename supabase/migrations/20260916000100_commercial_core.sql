create extension if not exists pgcrypto;

create type public.license_plan as enum ('trial', 'monthly', 'lifetime');
create type public.license_status as enum ('trialing', 'active', 'past_due', 'expired', 'blocked', 'revoked');
create type public.member_role as enum ('owner', 'manager', 'staff');

create table public.profiles (
  id uuid primary key references auth.users(id) on delete cascade,
  display_name text check (char_length(display_name) between 1 and 120),
  trial_used_at timestamptz,
  created_at timestamptz not null default now(), updated_at timestamptz not null default now()
);
create table public.businesses (
  id uuid primary key default gen_random_uuid(), name text not null check (char_length(name) between 1 and 160),
  timezone text not null default 'America/Sao_Paulo', trial_started_at timestamptz,
  created_by uuid not null references public.profiles(id), created_at timestamptz not null default now(), updated_at timestamptz not null default now()
);
create table public.memberships (
  business_id uuid not null references public.businesses(id) on delete cascade,
  user_id uuid not null references public.profiles(id) on delete cascade, role public.member_role not null default 'staff',
  created_at timestamptz not null default now(), primary key (business_id, user_id)
);
create table public.devices (
  id uuid primary key default gen_random_uuid(), business_id uuid not null references public.businesses(id) on delete cascade,
  installation_hash text not null check (char_length(installation_hash) between 32 and 128), label text,
  revoked_at timestamptz, last_seen_at timestamptz, created_at timestamptz not null default now(),
  unique (business_id, installation_hash)
);
create table public.subscriptions (
  id uuid primary key default gen_random_uuid(), business_id uuid not null references public.businesses(id) on delete cascade,
  provider text not null default 'mercado_pago' check (provider = 'mercado_pago'), provider_subscription_id text unique,
  plan public.license_plan not null, status public.license_status not null,
  current_period_end timestamptz, provider_updated_at timestamptz, created_at timestamptz not null default now(), updated_at timestamptz not null default now()
);
create table public.licenses (
  id uuid primary key default gen_random_uuid(), business_id uuid not null references public.businesses(id) on delete cascade,
  device_id uuid references public.devices(id), subscription_id uuid references public.subscriptions(id),
  plan public.license_plan not null, status public.license_status not null,
  activated_at timestamptz not null default now(), valid_until timestamptz, offline_grace_until timestamptz, revoked_at timestamptz,
  created_at timestamptz not null default now(), updated_at timestamptz not null default now(),
  check (plan = 'lifetime' or valid_until is not null)
);
create unique index one_live_license_per_business on public.licenses(business_id) where status in ('trialing','active','past_due');
create unique index one_live_license_per_device on public.licenses(device_id) where device_id is not null and status in ('trialing','active','past_due');
create table public.trial_device_claims (
  installation_hash text primary key, business_id uuid not null references public.businesses(id), claimed_at timestamptz not null default now()
);
create table public.payment_events (
  id uuid primary key default gen_random_uuid(), provider text not null default 'mercado_pago', provider_event_id text not null,
  event_type text not null, resource_id text, business_id uuid references public.businesses(id),
  provider_created_at timestamptz, received_at timestamptz not null default now(), processed_at timestamptz,
  processing_error text, payload jsonb not null, payload_sha256 text not null,
  unique(provider, provider_event_id)
);
create table public.audit_events (
  id bigint generated always as identity primary key, business_id uuid references public.businesses(id) on delete cascade,
  actor_id uuid references auth.users(id) on delete set null, action text not null, target_type text, target_id text,
  metadata jsonb not null default '{}'::jsonb, created_at timestamptz not null default now()
);

create or replace function public.is_business_member(target uuid) returns boolean language sql stable security definer
set search_path = public, pg_temp as $$ select exists(select 1 from memberships where business_id=target and user_id=auth.uid()) $$;
create or replace function public.is_business_admin(target uuid) returns boolean language sql stable security definer
set search_path = public, pg_temp as $$ select exists(select 1 from memberships where business_id=target and user_id=auth.uid() and role in ('owner','manager')) $$;
revoke all on function public.is_business_member(uuid), public.is_business_admin(uuid) from public;
grant execute on function public.is_business_member(uuid), public.is_business_admin(uuid) to authenticated;

alter table profiles enable row level security; alter table businesses enable row level security;
alter table memberships enable row level security; alter table devices enable row level security;
alter table subscriptions enable row level security; alter table licenses enable row level security;
alter table payment_events enable row level security; alter table audit_events enable row level security;
alter table trial_device_claims enable row level security;
create policy profile_self_read on profiles for select using (id=auth.uid());
create policy profile_self_update on profiles for update using (id=auth.uid()) with check (id=auth.uid());
create policy business_member_read on businesses for select using (is_business_member(id));
create policy business_admin_update on businesses for update using (is_business_admin(id)) with check (is_business_admin(id));
create policy memberships_member_read on memberships for select using (is_business_member(business_id));
create policy memberships_owner_write on memberships for all using (is_business_admin(business_id)) with check (is_business_admin(business_id));
create policy devices_member_read on devices for select using (is_business_member(business_id));
create policy devices_admin_write on devices for all using (is_business_admin(business_id)) with check (is_business_admin(business_id));
create policy subscriptions_member_read on subscriptions for select using (is_business_member(business_id));
create policy licenses_member_read on licenses for select using (is_business_member(business_id));
create policy payments_admin_read on payment_events for select using (business_id is not null and is_business_admin(business_id));
create policy audits_member_read on audit_events for select using (is_business_member(business_id));

-- Signup and privileged commercial writes happen only through trusted functions/service role.
create or replace function public.handle_new_user() returns trigger language plpgsql security definer set search_path=public,pg_temp as $$
begin insert into profiles(id,display_name) values(new.id,coalesce(new.raw_user_meta_data->>'name','Usuário')); return new; end $$;
create trigger on_auth_user_created after insert on auth.users for each row execute function public.handle_new_user();

create or replace function public.create_business(p_name text, p_timezone text, p_installation_hash text)
returns table(business_id uuid, device_id uuid) language plpgsql security definer set search_path=public,pg_temp as $$
declare b uuid; d uuid;
begin
  if auth.uid() is null then raise exception 'not authenticated'; end if;
  if char_length(trim(p_name)) not between 1 and 160 or char_length(p_installation_hash) not between 32 and 128 then raise exception 'invalid input'; end if;
  insert into businesses(name,timezone,created_by) values(trim(p_name),coalesce(nullif(p_timezone,''),'America/Sao_Paulo'),auth.uid()) returning id into b;
  insert into memberships(business_id,user_id,role) values(b,auth.uid(),'owner');
  insert into devices(business_id,installation_hash,label) values(b,p_installation_hash,'Dispositivo principal') returning id into d;
  return query select b,d;
end $$;
revoke all on function public.create_business(text,text,text) from public; grant execute on function public.create_business(text,text,text) to authenticated;

create or replace function public.activate_trial(p_business uuid, p_device uuid) returns public.licenses language plpgsql security definer set search_path=public,pg_temp as $$
declare result public.licenses; owner_id uuid;
begin
  if not is_business_admin(p_business) then raise exception 'not authorized'; end if;
  if not exists(select 1 from devices where id=p_device and business_id=p_business and revoked_at is null) then raise exception 'invalid device'; end if;
  select user_id into owner_id from memberships where business_id=p_business and role='owner' order by created_at limit 1;
  if exists(select 1 from profiles where id=owner_id and trial_used_at is not null)
    or exists(select 1 from businesses where id=p_business and trial_started_at is not null)
    or exists(select 1 from trial_device_claims c join devices d on d.installation_hash=c.installation_hash where d.id=p_device)
  then raise exception 'trial already used'; end if;
  insert into trial_device_claims(installation_hash,business_id) select installation_hash,p_business from devices where id=p_device;
  update profiles set trial_used_at=now() where id=owner_id; update businesses set trial_started_at=now() where id=p_business;
  insert into licenses(business_id,device_id,plan,status,valid_until,offline_grace_until) values(p_business,p_device,'trial','trialing',now()+interval '7 days',now()+interval '7 days') returning * into result;
  return result;
end $$;
revoke all on function public.activate_trial(uuid,uuid) from public; grant execute on function public.activate_trial(uuid,uuid) to authenticated;
