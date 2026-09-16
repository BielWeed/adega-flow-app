#!/usr/bin/env bash
# Disposable-cluster test only. Proves serialization with trial, checkout,
# another transfer and paid reconciliation using actual overlapping connections.
set -euo pipefail
if [[ "${PGHOST:-}" != /tmp/barber-flow-db-check.* || "${PGPORT:-}" != 55439 || "${PGDATABASE:-}" != postgres || ! -S "${PGHOST:-}/.s.PGSQL.${PGPORT:-}" ]]; then
  echo 'Refusing device transfer fixtures outside the disposable Barber Flow cluster' >&2
  exit 1
fi
task_dir="$(mktemp -d /tmp/barber-flow-device-race.XXXXXX)"
worker_pids=()
cleanup() {
  exec 3>&- || true
  for worker in "${worker_pids[@]}"; do kill "$worker" 2>/dev/null || true; done
}
trap cleanup EXIT
wait_state() {
  local predicate="$1"
  for _ in $(seq 1 100); do
    if [[ "$(psql -Atc "select count(*) from pg_stat_activity where $predicate")" == '1' ]]; then return; fi
    sleep 0.05
  done
  echo "Device concurrency barrier timed out; logs: $task_dir" >&2
  return 1
}
join_workers() {
  local failed=0
  for worker in "${worker_pids[@]}"; do wait "$worker" || failed=1; done
  worker_pids=()
  if [[ "$failed" != 0 ]]; then cat "$task_dir"/*.log; return 1; fi
}

psql -v ON_ERROR_STOP=1 -q <<'SQL'
insert into auth.users(id,raw_user_meta_data) values('81000000-0000-4000-8000-000000000001','{}');
insert into businesses(id,name,created_by) values
('82000000-0000-4000-8000-000000000001','Concurrent before trial','81000000-0000-4000-8000-000000000001'),
('82000000-0000-4000-8000-000000000002','Concurrent paid','81000000-0000-4000-8000-000000000001');
insert into memberships(business_id,user_id,role) values
('82000000-0000-4000-8000-000000000001','81000000-0000-4000-8000-000000000001','owner'),
('82000000-0000-4000-8000-000000000002','81000000-0000-4000-8000-000000000001','owner');
insert into devices(id,business_id,installation_hash) values
('83000000-0000-4000-8000-000000000001','82000000-0000-4000-8000-000000000001',repeat('8',64)),
('83000000-0000-4000-8000-000000000002','82000000-0000-4000-8000-000000000002',repeat('9',64));
insert into checkout_intents(id,business_id,device_id,actor_id,request_key,plan,amount_cents,state,provider_resource_id,checkout_url)
values('85000000-0000-4000-8000-000000000002','82000000-0000-4000-8000-000000000002','83000000-0000-4000-8000-000000000002','81000000-0000-4000-8000-000000000001',gen_random_uuid(),'monthly',1990,'ready','transfer-race-preapproval','https://www.mercadopago.com.br/transfer-race');
insert into payment_events(id,provider_event_id,event_type,resource_id,payload,payload_sha256)
values('86000000-0000-4000-8000-000000000002','transfer-race-payment-event','payment','transfer-race-payment',
jsonb_build_object('checkout_id','85000000-0000-4000-8000-000000000002','payment_id','transfer-race-payment','invoice_id','transfer-race-invoice','status','approved','provider_updated_at',now(),
'amount_cents',1990,'refunded_cents',0,'currency','BRL','period_start',now()-interval '1 day','period_end',((now()-interval '1 day') at time zone 'UTC'+interval '1 month') at time zone 'UTC','provider_resource_id','transfer-race-preapproval'),repeat('e',64));
SQL

mkfifo "$task_dir/first-input"
PGAPPNAME=barber_transfer_first psql -v ON_ERROR_STOP=1 -At < "$task_dir/first-input" > "$task_dir/first.log" 2>&1 &
worker_pids+=("$!")
exec 3> "$task_dir/first-input"
cat >&3 <<'SQL'
begin;
set statement_timeout='15s';
set local role authenticated;
select set_config('request.jwt.claim.sub','81000000-0000-4000-8000-000000000001',true);
select transfer_device('82000000-0000-4000-8000-000000000001','84000000-0000-4000-8000-000000000001',repeat('5',64));
SQL
wait_state "application_name='barber_transfer_first' and state='idle in transaction' and query like 'select transfer_device%'"

# The old implementation validated the source before blocking on profile. It
# could activate on the now-revoked source after this transaction committed.
PGAPPNAME=barber_transfer_trial psql -v ON_ERROR_STOP=1 -At > "$task_dir/trial.log" 2>&1 <<'SQL' &
begin;
set statement_timeout='15s';
set local role authenticated;
select set_config('request.jwt.claim.sub','81000000-0000-4000-8000-000000000001',true);
do $$begin
 perform activate_trial('82000000-0000-4000-8000-000000000001','83000000-0000-4000-8000-000000000001');
 raise exception 'unexpected trial success';
exception when others then if sqlerrm<>'invalid device' then raise;end if;end$$;
commit;
SQL
worker_pids+=("$!")
wait_state "application_name='barber_transfer_trial' and wait_event_type='Lock'"

PGAPPNAME=barber_transfer_second psql -v ON_ERROR_STOP=1 -At > "$task_dir/second.log" 2>&1 <<'SQL' &
begin;
set statement_timeout='15s';
set local role authenticated;
select set_config('request.jwt.claim.sub','81000000-0000-4000-8000-000000000001',true);
select transfer_device('82000000-0000-4000-8000-000000000001','84000000-0000-4000-8000-000000000003',repeat('6',64));
commit;
SQL
worker_pids+=("$!")
wait_state "application_name='barber_transfer_second' and wait_event_type='Lock'"

PGAPPNAME=barber_transfer_checkout psql -v ON_ERROR_STOP=1 -At > "$task_dir/checkout.log" 2>&1 <<'SQL' &
begin;
set statement_timeout='15s';
set local role service_role;
do $$begin
 perform begin_checkout('81000000-0000-4000-8000-000000000001','82000000-0000-4000-8000-000000000001','83000000-0000-4000-8000-000000000001','84000000-0000-4000-8000-000000000004','monthly',1990);
 raise exception 'unexpected checkout success';
exception when others then if sqlerrm<>'invalid device' then raise;end if;end$$;
commit;
SQL
worker_pids+=("$!")
wait_state "application_name='barber_transfer_checkout' and wait_event_type='Lock'"
printf 'commit;\n' >&3
exec 3>&-
join_workers

psql -v ON_ERROR_STOP=1 -q <<'SQL'
do $$begin
 if (select count(*) from devices where business_id='82000000-0000-4000-8000-000000000001' and revoked_at is null)<>1
  or not exists(select 1 from devices where business_id='82000000-0000-4000-8000-000000000001' and installation_hash=repeat('6',64) and revoked_at is null)
  or (select count(*) from device_transfer_requests where business_id='82000000-0000-4000-8000-000000000001')<>2
 then raise exception 'concurrent transfers did not leave one final destination';end if;
 if exists(select 1 from licenses where business_id='82000000-0000-4000-8000-000000000001')
  or exists(select 1 from checkout_intents where business_id='82000000-0000-4000-8000-000000000001')
  or exists(select 1 from businesses where id='82000000-0000-4000-8000-000000000001' and trial_started_at is not null)
  or exists(select 1 from profiles where id='81000000-0000-4000-8000-000000000001' and trial_used_at is not null)
 then raise exception 'revoked source consumed a trial or created a checkout';end if;
end$$;
SQL

# Reconciliation may read the old intent before blocking; its post-lock reread
# must issue the license on the newly transferred device.
mkfifo "$task_dir/paid-input"
PGAPPNAME=barber_transfer_paid psql -v ON_ERROR_STOP=1 -At < "$task_dir/paid-input" > "$task_dir/paid.log" 2>&1 &
worker_pids+=("$!")
exec 3> "$task_dir/paid-input"
cat >&3 <<'SQL'
begin;
set statement_timeout='15s';
set local role authenticated;
select set_config('request.jwt.claim.sub','81000000-0000-4000-8000-000000000001',true);
select transfer_device('82000000-0000-4000-8000-000000000002','84000000-0000-4000-8000-000000000002',repeat('7',64));
SQL
wait_state "application_name='barber_transfer_paid' and state='idle in transaction' and query like 'select transfer_device%'"
PGAPPNAME=barber_transfer_reconcile psql -v ON_ERROR_STOP=1 -At > "$task_dir/reconcile.log" 2>&1 <<'SQL' &
begin;
set statement_timeout='15s';
set local role service_role;
select reconcile_payment(id,payload) from payment_events where id='86000000-0000-4000-8000-000000000002';
commit;
SQL
worker_pids+=("$!")
wait_state "application_name='barber_transfer_reconcile' and wait_event_type='Lock'"
printf 'commit;\n' >&3
exec 3>&-
join_workers
psql -v ON_ERROR_STOP=1 -q <<'SQL'
do $$begin
 if (select count(*) from licenses where business_id='82000000-0000-4000-8000-000000000002')<>1
  or not exists(select 1 from licenses l join devices d on d.id=l.device_id where l.business_id='82000000-0000-4000-8000-000000000002' and l.status='active' and d.revoked_at is null and d.installation_hash=repeat('7',64))
  or not exists(select 1 from payment_events where id='86000000-0000-4000-8000-000000000002' and processed_at is not null)
 then raise exception 'concurrent reconciliation failed to use transferred destination';end if;
end$$;
SQL
echo 'PASS device transfer concurrency: old trial/checkout refused, two transfers serialized, payment targets new device'
