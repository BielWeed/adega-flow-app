create table public.verified_payments (
 payment_id text primary key check(payment_id ~ '^[a-zA-Z0-9_-]{1,200}$'),
 checkout_id uuid not null references public.checkout_intents(id),
 invoice_id text,
 status text not null check(status in ('approved','pending','rejected','cancelled','refunded','charged_back')),
 provider_updated_at timestamptz not null,
 amount_cents integer not null check(amount_cents>0),
 refunded_cents integer not null check(refunded_cents between 0 and amount_cents),
 currency text not null check(currency='BRL'),
 period_start timestamptz, period_end timestamptz,
 updated_at timestamptz not null default now(),
 check((period_start is null)=(period_end is null)),
 check(period_end is null or period_end>period_start)
);
create index verified_payments_checkout on public.verified_payments(checkout_id);
create index verified_payments_invoice on public.verified_payments(invoice_id) where invoice_id is not null;
alter table public.verified_payments enable row level security;
revoke all on public.verified_payments from anon,authenticated;
grant all on public.verified_payments to service_role;
alter table public.subscriptions add column checkout_intent_id uuid unique references public.checkout_intents(id);
alter table public.checkout_intents add column mandate_status text,
 add column mandate_updated_at timestamptz;

create function public.record_verified_mandate(p_event uuid,p_mandate jsonb) returns void
language plpgsql security definer set search_path=public,pg_temp as $$
declare ci public.checkout_intents; e public.payment_events;
 changed timestamptz:=(p_mandate->>'provider_updated_at')::timestamptz;
 mandate_status text:=p_mandate->>'status';
begin
 if changed is null or changed>now()+interval '5 minutes' or mandate_status is null
  or mandate_status not in ('pending','authorized','paused','cancelled') then raise exception 'invalid mandate'; end if;
 select * into ci from checkout_intents where id=(p_mandate->>'checkout_id')::uuid;
 if not found then raise exception 'unknown checkout'; end if;
 perform 1 from profiles where id=ci.actor_id for key share;
 perform 1 from businesses where id=ci.business_id for update;
 select * into ci from checkout_intents where id=ci.id for update;
 select * into e from payment_events where id=p_event for update;
 if not found then raise exception 'unknown event'; end if;
 if e.event_type<>'subscription_preapproval' or e.resource_id is distinct from p_mandate->>'provider_resource_id'
  or ci.provider_resource_id is distinct from e.resource_id or ci.plan<>'monthly' or ci.state not in ('ready','closed')
 then raise exception 'mandate mismatch'; end if;
 if e.processed_at is not null then return; end if;
 if ci.mandate_updated_at=changed and ci.mandate_status is distinct from mandate_status then raise exception 'conflicting resource version'; end if;
 if ci.mandate_updated_at is null or changed>ci.mandate_updated_at then
  update checkout_intents set mandate_status=p_mandate->>'status',mandate_updated_at=changed,updated_at=now() where id=ci.id;
 end if;
 -- Cancellation only stops future collection at the provider; paid periods stay.
 update payment_events set business_id=ci.business_id,processed_at=now(),processing_error=null where id=p_event;
end $$;
revoke all on function public.record_verified_mandate(uuid,jsonb) from public,anon,authenticated;
grant execute on function public.record_verified_mandate(uuid,jsonb) to service_role;

create function public.reconcile_payment(p_event uuid,p_payment jsonb) returns void
language plpgsql security definer set search_path=public,pg_temp as $$
declare ci public.checkout_intents; e public.payment_events; old public.verified_payments;
 pid text:=p_payment->>'payment_id'; invoice text:=p_payment->>'invoice_id'; payment_status text:=p_payment->>'status';
 changed timestamptz; amount integer; refunded integer; starts timestamptz; ends timestamptz;
 sid uuid; lid uuid; paid_end timestamptz; entitled boolean; target_status public.license_status;
begin
 if jsonb_typeof(p_payment)<>'object' or pid is null or pid !~ '^[a-zA-Z0-9_-]{1,200}$'
  or payment_status is null or payment_status not in ('approved','pending','rejected','cancelled','refunded','charged_back')
 then raise exception 'invalid payment'; end if;
 changed:=(p_payment->>'provider_updated_at')::timestamptz;
 amount:=(p_payment->>'amount_cents')::integer; refunded:=(p_payment->>'refunded_cents')::integer;
 starts:=(p_payment->>'period_start')::timestamptz; ends:=(p_payment->>'period_end')::timestamptz;
 if changed is null or changed>now()+interval '5 minutes' or amount is null or refunded is null
  or refunded<0 or refunded>amount then raise exception 'invalid payment'; end if;
 select * into ci from checkout_intents where id=(p_payment->>'checkout_id')::uuid;
 if not found then raise exception 'unknown checkout'; end if;
 -- Shared profile -> business order matches activation and checkout creation.
 perform 1 from profiles where id=ci.actor_id for key share;
 perform 1 from businesses where id=ci.business_id for update;
 select * into ci from checkout_intents where id=ci.id for update;
 select * into e from payment_events where id=p_event for update;
 if not found then raise exception 'unknown event'; end if;
 if e.resource_id is distinct from (case when e.event_type='payment' then pid when e.event_type='subscription_authorized_payment' then invoice else null end)
  or e.event_type not in ('payment','subscription_authorized_payment') then raise exception 'event mismatch'; end if;
 if e.processed_at is not null then return; end if;
 if ci.state not in ('ready','closed') or ci.provider_resource_id is distinct from p_payment->>'provider_resource_id'
  or ci.amount_cents<>amount or ci.currency is distinct from p_payment->>'currency' then raise exception 'payment mismatch'; end if;
 if ci.plan='monthly' then
  if invoice is null or invoice !~ '^[a-zA-Z0-9_-]{1,200}$' or starts is null or ends is null
   or starts>now() or ends is distinct from ((starts at time zone 'UTC')+interval '1 month') at time zone 'UTC'
  then raise exception 'invalid billing period'; end if;
 else
  if invoice is not null or starts is not null or ends is not null then raise exception 'invalid billing period'; end if;
 end if;
 if not exists(select 1 from devices where id=ci.device_id and business_id=ci.business_id and revoked_at is null)
 then raise exception 'device revoked'; end if;
 select * into old from verified_payments where payment_id=pid for update;
 if found then
  if old.checkout_id<>ci.id or old.invoice_id is distinct from invoice or old.amount_cents<>amount or old.currency<>ci.currency
   or old.period_start is distinct from starts or old.period_end is distinct from ends then raise exception 'immutable payment binding'; end if;
  if changed=old.provider_updated_at and (old.status<>payment_status or old.refunded_cents<>refunded) then raise exception 'conflicting resource version'; end if;
  if changed<=old.provider_updated_at then
   update payment_events set business_id=ci.business_id,processed_at=now(),processing_error=null where id=p_event;
   return;
  end if;
  update verified_payments set status=payment_status,refunded_cents=refunded,provider_updated_at=changed,updated_at=now() where payment_id=pid;
 else
  insert into verified_payments(payment_id,checkout_id,invoice_id,status,provider_updated_at,amount_cents,refunded_cents,currency,period_start,period_end)
   values(pid,ci.id,invoice,payment_status,changed,amount,refunded,ci.currency,starts,ends);
 end if;
 select id into sid from subscriptions where checkout_intent_id=ci.id for update;
 if sid is null then
  insert into subscriptions(business_id,provider_subscription_id,plan,status,checkout_intent_id)
   values(ci.business_id,ci.provider_resource_id,ci.plan,'expired',ci.id) returning id into sid;
 end if;
 select max(period_end) into paid_end from verified_payments where checkout_id=ci.id and status='approved' and refunded_cents=0 and period_start<=now() and period_end>now();
 entitled:=case when ci.plan='lifetime' then exists(select 1 from verified_payments where checkout_id=ci.id and status='approved' and refunded_cents=0) else paid_end is not null end;
 target_status:=case when entitled then 'active'::license_status else 'expired'::license_status end;
 update subscriptions set status=case when status in ('blocked','revoked') then status else target_status end,
  current_period_end=paid_end,updated_at=now() where id=sid;
 -- Administrative holds never get undone by a provider notification.
 if not exists(select 1 from licenses where business_id=ci.business_id and (status in ('blocked','revoked') or revoked_at is not null))
  and not exists(select 1 from subscriptions where id=sid and status in ('blocked','revoked')) then
  select id into lid from licenses where subscription_id=sid order by created_at limit 1 for update;
  if entitled then
   update licenses set status='expired',updated_at=now() where business_id=ci.business_id and plan<>'lifetime'
    and valid_until<=now() and status in ('trialing','active','past_due') and revoked_at is null and id is distinct from lid;
   if exists(select 1 from licenses where business_id=ci.business_id and status in ('trialing','active','past_due') and id is distinct from lid)
   then raise exception 'license conflict'; end if;
  end if;
  if lid is null then
   insert into licenses(business_id,device_id,subscription_id,plan,status,valid_until,offline_grace_until)
    values(ci.business_id,ci.device_id,sid,ci.plan,target_status,case when ci.plan='monthly' then coalesce(paid_end,now()) end,paid_end);
  else
   update licenses set status=target_status,valid_until=case when ci.plan='monthly' then coalesce(paid_end,now()) end,
    offline_grace_until=paid_end,updated_at=now() where id=lid;
  end if;
 end if;
 update checkout_intents set provider_validation='verified',updated_at=now() where id=ci.id;
 update payment_events set business_id=ci.business_id,processed_at=now(),processing_error=null where id=p_event;
end $$;
revoke all on function public.reconcile_payment(uuid,jsonb) from public,anon,authenticated;
grant execute on function public.reconcile_payment(uuid,jsonb) to service_role;
-- Only the resource ledger can be reached by an Edge Function going forward.
revoke execute on function public.apply_payment_event(uuid,text,text,public.license_status,timestamptz,timestamptz) from service_role;
