#!/usr/bin/env bash
# Called only by the disposable-cluster runner, after migrations and pgTAP.
set -euo pipefail
if [[ "${PGHOST:-}" != /tmp/barber-flow-db-check.* || "${PGPORT:-}" != 55439 || "${PGDATABASE:-}" != postgres || ! -S "${PGHOST:-}/.s.PGSQL.${PGPORT:-}" ]]; then
  echo 'Refusing concurrency fixtures outside the disposable Barber Flow cluster' >&2
  exit 1
fi
test_dir="$(mktemp -d /tmp/barber-flow-checkout-race.XXXXXX)"
trial_pid=''; checkout_pid=''
cleanup() {
  exec 3>&- || true
  if [[ -n "$trial_pid" ]]; then kill "$trial_pid" 2>/dev/null || true; fi
  if [[ -n "$checkout_pid" ]]; then kill "$checkout_pid" 2>/dev/null || true; fi
}
trap cleanup EXIT
psql -v ON_ERROR_STOP=1 -q <<'SQL'
insert into auth.users(id,raw_user_meta_data) values('33333333-3333-4333-8333-333333333333','{}');
insert into businesses(id,name,created_by) values('cccccccc-cccc-4ccc-8ccc-cccccccccccc','Concurrency','33333333-3333-4333-8333-333333333333');
insert into memberships(business_id,user_id,role) values('cccccccc-cccc-4ccc-8ccc-cccccccccccc','33333333-3333-4333-8333-333333333333','owner');
insert into devices(id,business_id,installation_hash) values('ffffffff-ffff-4fff-8fff-ffffffffffff','cccccccc-cccc-4ccc-8ccc-cccccccccccc',repeat('c',64));
SQL
mkfifo "$test_dir/trial-input"
PGAPPNAME=barber_trial_lock psql -v ON_ERROR_STOP=1 -At < "$test_dir/trial-input" > "$test_dir/trial.log" 2>&1 &
trial_pid=$!
exec 3> "$test_dir/trial-input"
cat >&3 <<'SQL'
begin;
set statement_timeout='10s';
select set_config('request.jwt.claim.sub','33333333-3333-4333-8333-333333333333',true);
select id from profiles where id='33333333-3333-4333-8333-333333333333' for update;
SQL
wait_state() {
  local predicate="$1"
  for _ in $(seq 1 100); do
    if [[ "$(psql -Atc "select count(*) from pg_stat_activity where $predicate")" == '1' ]]; then return; fi
    sleep 0.05
  done
  echo 'Concurrency barrier timed out' >&2
  return 1
}
wait_state "application_name='barber_trial_lock' and state='idle in transaction'"
PGAPPNAME=barber_checkout_lock psql -v ON_ERROR_STOP=1 -At > "$test_dir/checkout.log" 2>&1 <<'SQL' &
set statement_timeout='10s';
select begin_checkout('33333333-3333-4333-8333-333333333333','cccccccc-cccc-4ccc-8ccc-cccccccccccc','ffffffff-ffff-4fff-8fff-ffffffffffff','99999999-9999-4999-8999-999999999999','monthly',1990)->>'state';
SQL
checkout_pid=$!
wait_state "application_name='barber_checkout_lock' and wait_event_type='Lock'"
cat >&3 <<'SQL'
select (activate_trial('cccccccc-cccc-4ccc-8ccc-cccccccccccc','ffffffff-ffff-4fff-8fff-ffffffffffff')).status;
commit;
SQL
exec 3>&-
trial_result=0; wait "$trial_pid" || trial_result=$?; trial_pid=''
checkout_result=0; wait "$checkout_pid" || checkout_result=$?; checkout_pid=''
if [[ "$trial_result" != 0 || "$checkout_result" != 0 ]]; then
  cat "$test_dir/trial.log" "$test_dir/checkout.log"
  exit 1
fi
grep -qx 'trialing' "$test_dir/trial.log"
grep -qx 'trial_active' "$test_dir/checkout.log"
[[ "$(psql -Atc "select count(*) from checkout_intents where business_id='cccccccc-cccc-4ccc-8ccc-cccccccccccc'")" == '0' ]]
echo 'PASS concurrent trial and checkout: no deadlock, trial active, no provider claim'
