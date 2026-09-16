#!/usr/bin/env bash
# Disposable PostgreSQL only. Exit 0 proves: both transactions committed without
# deadlock; newer approved snapshot wins over older pending; one ledger row,
# subscription and active license exist; both deliveries are marked processed;
# the license expiry remains exactly the shared invoice period end.
set -euo pipefail
if [[ "${PGHOST:-}" != /tmp/barber-flow-db-check.* || "${PGPORT:-}" != 55439 || "${PGDATABASE:-}" != postgres || ! -S "${PGHOST:-}/.s.PGSQL.${PGPORT:-}" ]]; then
  echo 'Refusing payment fixtures outside the disposable Barber Flow cluster' >&2
  exit 1
fi

test_dir="$(mktemp -d /tmp/barber-flow-payment-race.XXXXXX)"
newer_pid=''; older_pid=''
cleanup() {
  exec 3>&- || true
  if [[ -n "$newer_pid" ]]; then kill "$newer_pid" 2>/dev/null || true; fi
  if [[ -n "$older_pid" ]]; then kill "$older_pid" 2>/dev/null || true; fi
}
trap cleanup EXIT

psql -v ON_ERROR_STOP=1 -q <<'SQL'
insert into auth.users(id,raw_user_meta_data) values('44444444-4444-4444-8444-444444444440','{}');
insert into businesses(id,name,created_by) values('44444444-4444-4444-8444-444444444441','Payment concurrency','44444444-4444-4444-8444-444444444440');
insert into memberships(business_id,user_id,role) values('44444444-4444-4444-8444-444444444441','44444444-4444-4444-8444-444444444440','owner');
insert into devices(id,business_id,installation_hash) values('44444444-4444-4444-8444-444444444442','44444444-4444-4444-8444-444444444441',repeat('d',64));
insert into checkout_intents(id,business_id,device_id,actor_id,request_key,plan,amount_cents,state,provider_resource_id,checkout_url)
values('44444444-4444-4444-8444-444444444443','44444444-4444-4444-8444-444444444441','44444444-4444-4444-8444-444444444442','44444444-4444-4444-8444-444444444440',gen_random_uuid(),'monthly',1990,'ready','race-preapproval-1','https://www.mercadopago.com.br/x');
-- Store the two normalized fixture snapshots in their event payloads to keep
-- identical period boundaries across independently started transactions.
with base as (
 select jsonb_build_object('checkout_id','44444444-4444-4444-8444-444444444443',
  'payment_id','race-payment-1','invoice_id','race-invoice-1','amount_cents',1990,
  'refunded_cents',0,'currency','BRL','period_start',now()-interval '1 day',
  'period_end',((now()-interval '1 day') at time zone 'UTC'+interval '1 month') at time zone 'UTC',
  'provider_resource_id','race-preapproval-1') as doc
)
insert into payment_events(id,provider_event_id,event_type,resource_id,payload,payload_sha256)
select '44444444-4444-4444-8444-444444444444'::uuid,'race-newer-approved','payment','race-payment-1',
 doc||jsonb_build_object('status','approved','provider_updated_at',now()-interval '1 minute'),repeat('d',64) from base
union all
select '44444444-4444-4444-8444-444444444445'::uuid,'race-older-pending','payment','race-payment-1',
 doc||jsonb_build_object('status','pending','provider_updated_at',now()-interval '2 minutes'),repeat('d',64) from base;
SQL

wait_state() {
  local predicate="$1"
  for _ in $(seq 1 100); do
    if [[ "$(psql -Atc "select count(*) from pg_stat_activity where $predicate")" == '1' ]]; then return; fi
    sleep 0.05
  done
  echo "Payment concurrency barrier timed out; logs: $test_dir" >&2
  return 1
}

mkfifo "$test_dir/newer-input"
PGAPPNAME=barber_payment_newer psql -v ON_ERROR_STOP=1 -At < "$test_dir/newer-input" > "$test_dir/newer.log" 2>&1 &
newer_pid=$!
exec 3> "$test_dir/newer-input"
cat >&3 <<'SQL'
begin;
set statement_timeout='10s';
set local role service_role;
select reconcile_payment(id,payload) from payment_events where id='44444444-4444-4444-8444-444444444444';
SQL
wait_state "application_name='barber_payment_newer' and state='idle in transaction' and query like 'select reconcile_payment%'"

# The old version is delivered while the new version still owns the row locks.
PGAPPNAME=barber_payment_older psql -v ON_ERROR_STOP=1 -At > "$test_dir/older.log" 2>&1 <<'SQL' &
begin;
set statement_timeout='10s';
set local role service_role;
select reconcile_payment(id,payload) from payment_events where id='44444444-4444-4444-8444-444444444445';
commit;
SQL
older_pid=$!
wait_state "application_name='barber_payment_older' and wait_event_type='Lock'"
printf 'commit;\n' >&3
exec 3>&-

newer_result=0; wait "$newer_pid" || newer_result=$?; newer_pid=''
older_result=0; wait "$older_pid" || older_result=$?; older_pid=''
if [[ "$newer_result" != 0 || "$older_result" != 0 ]]; then
  cat "$test_dir/newer.log" "$test_dir/older.log"
  exit 1
fi

# Assertions deliberately use the persisted ledger/entitlement, not worker logs.
psql -v ON_ERROR_STOP=1 -q <<'SQL'
do $$
declare expected_end timestamptz; expected_version timestamptz;
begin
 select (payload->>'period_end')::timestamptz,(payload->>'provider_updated_at')::timestamptz
 into expected_end,expected_version from payment_events where id='44444444-4444-4444-8444-444444444444';
 if (select count(*) from verified_payments where checkout_id='44444444-4444-4444-8444-444444444443')<>1
   or not exists(select 1 from verified_payments where payment_id='race-payment-1' and status='approved' and provider_updated_at=expected_version)
 then raise exception 'concurrent snapshot did not preserve newer approved payment'; end if;
 if (select count(*) from subscriptions where checkout_intent_id='44444444-4444-4444-8444-444444444443')<>1
   or (select count(*) from licenses where business_id='44444444-4444-4444-8444-444444444441')<>1
   or not exists(select 1 from licenses where business_id='44444444-4444-4444-8444-444444444441' and status='active' and valid_until=expected_end and offline_grace_until=expected_end)
 then raise exception 'concurrent snapshot duplicated or changed paid entitlement'; end if;
 if (select count(*) from payment_events where id in ('44444444-4444-4444-8444-444444444444','44444444-4444-4444-8444-444444444445') and processed_at is not null)<>2
 then raise exception 'concurrent deliveries not both processed'; end if;
end $$;
SQL
echo 'PASS concurrent payment reconciliation: newer approved wins, one license, both events processed'
