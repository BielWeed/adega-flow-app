-- Do not let clients reset antifraud markers, switch device identity or promote roles.
revoke all on public.profiles, public.businesses, public.memberships, public.devices,
  public.subscriptions, public.licenses, public.payment_events, public.audit_events,
  public.trial_device_claims from anon, authenticated;
grant select on public.profiles, public.businesses, public.memberships, public.devices,
  public.subscriptions, public.licenses, public.audit_events to authenticated;
grant update(display_name) on public.profiles to authenticated;
grant update(name, timezone) on public.businesses to authenticated;
grant update(label) on public.devices to authenticated;
drop policy memberships_owner_write on public.memberships;
drop policy devices_admin_write on public.devices;
create policy devices_admin_label on public.devices for update to authenticated
using (is_business_admin(business_id)) with check (is_business_admin(business_id));
-- Raw provider payloads are backend-only; they can contain payment personal data.
drop policy payments_admin_read on public.payment_events;
alter table public.devices add constraint device_business_key unique(id,business_id);
alter table public.licenses add constraint license_device_business_fk
foreign key(device_id,business_id) references public.devices(id,business_id);

create or replace function public.activate_trial(p_business uuid, p_device uuid) returns public.licenses language plpgsql security definer set search_path=public,pg_temp as $$
declare result public.licenses; owner_id uuid;
begin
  if not is_business_admin(p_business) then raise exception 'not authorized'; end if;
  if not exists(select 1 from devices where id=p_device and business_id=p_business and revoked_at is null) then raise exception 'invalid device'; end if;
  select user_id into owner_id from memberships where business_id=p_business and role='owner' order by created_at limit 1;
  if owner_id is null then raise exception 'missing owner'; end if;
  -- Serialize activations across all establishments owned by this user.
  perform 1 from profiles where id=owner_id for update;
  perform 1 from businesses where id=p_business for update;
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

-- Created only by trusted checkout code after price/currency/ownership verification.
-- Missing binding deliberately fails closed; webhooks cannot invent entitlements.
create table public.payment_resource_bindings (
  resource_id text not null,
  event_type text not null check(event_type in ('payment','subscription_preapproval')),
  subscription_id uuid not null references public.subscriptions(id),
  primary key(resource_id,event_type)
);
alter table public.payment_resource_bindings enable row level security;
revoke all on public.payment_resource_bindings from anon, authenticated;
grant all on public.payment_resource_bindings to service_role;

create or replace function public.apply_payment_event(
  p_event uuid, p_resource text, p_type text, p_status public.license_status,
  p_updated timestamptz, p_period_end timestamptz
) returns void language plpgsql security definer set search_path=public,pg_temp as $$
declare e public.payment_events; s public.subscriptions; target uuid;
begin
  select * into e from payment_events where id=p_event for update;
  if not found then raise exception 'unknown event'; end if;
  if e.processed_at is not null then return; end if;
  if e.resource_id is distinct from p_resource or e.event_type is distinct from p_type then raise exception 'event mismatch'; end if;
  select subscription_id into target from payment_resource_bindings where resource_id=p_resource and event_type=p_type;
  if target is null then raise exception 'unbound payment resource'; end if;
  select * into s from subscriptions where id=target for update;
  if p_updated is null or p_updated > now()+interval '5 minutes' then raise exception 'invalid timestamp'; end if;
  if s.provider_updated_at is null or p_updated > s.provider_updated_at then
    -- Subscription authorization is not proof of a paid monthly period. Payment
    -- checkout/reconciliation must establish current_period_end independently.
    update subscriptions set status=p_status, provider_updated_at=p_updated, updated_at=now() where id=s.id;
    update licenses set status=case
      when p_status='active' and plan<>'lifetime' and valid_until<=now() then 'expired'::license_status
      else p_status end,
      revoked_at=case when p_status='revoked' then now() else revoked_at end,
      updated_at=now()
    where subscription_id=s.id and revoked_at is null;
  end if;
  update payment_events set business_id=s.business_id, processed_at=now(),processing_error=null where id=p_event;
end $$;
revoke all on function public.apply_payment_event(uuid,text,text,public.license_status,timestamptz,timestamptz) from public, anon, authenticated;
grant execute on function public.apply_payment_event(uuid,text,text,public.license_status,timestamptz,timestamptz) to service_role;
