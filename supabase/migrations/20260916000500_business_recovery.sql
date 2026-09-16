-- Recover this installation's identity after loss of its encrypted session.
-- Does not create businesses, devices, trials or entitlements.
create function public.recover_business(p_installation_hash text)
returns jsonb language plpgsql security definer set search_path=public,pg_temp as $$
declare actor uuid:=auth.uid(); normalized_hash text:=lower(p_installation_hash);
existing public.business_registration_requests; matches bigint;
begin
 if actor is null then raise exception 'not authenticated'; end if;
 if normalized_hash is null or normalized_hash !~ '^[0-9a-f]{64}$' then raise exception 'invalid input'; end if;
 perform 1 from profiles where id=actor for update;
 if not found then raise exception 'profile missing'; end if;
 select count(*) into matches from business_registration_requests where actor_id=actor and installation_hash=normalized_hash;
 if matches=0 then return jsonb_build_object('found',false); end if;
 if matches<>1 then raise exception 'ambiguous registration'; end if;
 select * into existing from business_registration_requests where actor_id=actor and installation_hash=normalized_hash;
 if not exists(select 1 from devices where id=existing.device_id and business_id=existing.business_id and revoked_at is null)
 then raise exception 'device revoked'; end if;
 if not exists(select 1 from memberships where business_id=existing.business_id and user_id=actor and role='owner')
 then raise exception 'membership missing'; end if;
 return jsonb_build_object('found',true,'business_id',existing.business_id,'device_id',existing.device_id,
   'request_key',existing.request_key,'name',existing.name,'timezone',existing.timezone);
end $$;
revoke all on function public.recover_business(text) from public,anon;
grant execute on function public.recover_business(text) to authenticated;
