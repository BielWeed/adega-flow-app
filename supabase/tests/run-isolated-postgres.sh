#!/usr/bin/env bash
# Real PostgreSQL + pgTAP, isolated cluster; no existing database is contacted.
set -euo pipefail
test_root="$(cd "$(dirname "$0")/.." && pwd)"
task_dir="$(mktemp -d /tmp/barber-flow-db-check.XXXXXX)"
pg_bin="${PG_BIN:-/usr/lib/postgresql/16/bin}"
echo "Isolated cluster: $task_dir"
cd "$task_dir"
apt-get download postgresql-16-pgtap
dpkg-deb -x ./*.deb extracted
"$pg_bin/initdb" -D "$task_dir/data" -A trust --no-locale > initdb.log
trap '"$pg_bin/pg_ctl" -D "$task_dir/data" -m fast stop > "$task_dir/stop.log" 2>&1 || true' EXIT
# Unix socket only, unique directory, no TCP listener; never uses a local live DB.
"$pg_bin/pg_ctl" -D "$task_dir/data" -l "$task_dir/server.log" -o "-k $task_dir -p 55439 -c listen_addresses=''" start
export PGHOST="$task_dir" PGPORT=55439 PGDATABASE=postgres
psql -v ON_ERROR_STOP=1 -q -f "$task_dir/extracted/usr/share/postgresql/16/extension/pgtap--1.3.2.sql"
psql -v ON_ERROR_STOP=1 -q <<'SQL'
create role anon;
create role authenticated;
create role service_role bypassrls;
create schema auth;
create table auth.users(id uuid primary key, raw_user_meta_data jsonb);
create function auth.uid() returns uuid language sql stable as $$
select nullif(current_setting('request.jwt.claim.sub',true),'')::uuid
$$;
grant usage on schema public,auth to authenticated,anon,service_role;
grant execute on function auth.uid() to authenticated,anon,service_role;
-- Do not emulate Supabase's optional automatic table exposure. Every permission
-- required by the application must be explicitly established by migrations.
-- Disabling hosted automatic exposure can retain non-CRUD default ACLs.
-- Reproduce the PostgreSQL 16 subset (MAINTAIN exists only on newer versions).
alter default privileges in schema public grant truncate,references,trigger on tables to anon,authenticated,service_role;
alter default privileges in schema public grant update on sequences to service_role;
SQL
for migration in "$test_root"/migrations/*.sql; do
  psql -v ON_ERROR_STOP=1 -q -f "$migration"
done
for suite in "$test_root/tests/service_role_grants.sql" "$test_root/tests/rls_and_trial.sql" "$test_root/tests/checkout.sql" "$test_root/tests/business_registration.sql" "$test_root/tests/business_recovery.sql" "$test_root/tests/payment_reconciliation.sql" "$test_root/tests/device_transfer.sql"; do
  psql -v ON_ERROR_STOP=1 -At -f "$suite"
done | tee "$test_root/tests/last-pgtap-result.txt"
if grep -Eq '^not ok|^# Looks like' "$test_root/tests/last-pgtap-result.txt"; then exit 1; fi
bash "$test_root/tests/checkout-concurrency.sh"
bash "$test_root/tests/payment-concurrency.sh"
bash "$test_root/tests/device-transfer-concurrency.sh"
