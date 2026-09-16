-- Store the normalized request, not just the result, so keys cannot be reused
-- for changed account data. No commercial entitlement is created here.
create table public.business_registration_requests (
 actor_id uuid not null references public.profiles(id),
 request_key uuid not null,
 name text not null check(char_length(name) between 1 and 160),
 timezone text not null,
 installation_hash text not null check(installation_hash ~ '^[0-9a-f]{64}$'),
 business_id uuid not null references public.businesses(id),
 device_id uuid not null,
 created_at timestamptz not null default now(),
 primary key(actor_id,request_key),
 foreign key(device_id,business_id) references public.devices(id,business_id)
);
alter table public.business_registration_requests enable row level security;
revoke all on public.business_registration_requests from anon,authenticated;
grant select on public.business_registration_requests to authenticated;
grant all on public.business_registration_requests to service_role;
create policy registration_actor_read on public.business_registration_requests for select to authenticated using(actor_id=auth.uid());

create function public.register_business(p_request_key uuid,p_name text,p_timezone text,p_installation_hash text)
returns jsonb language plpgsql security definer set search_path=public,pg_temp as $$
declare actor uuid:=auth.uid(); normalized_name text:=btrim(p_name); normalized_hash text:=lower(p_installation_hash);
existing public.business_registration_requests; new_business uuid; new_device uuid;
begin
 if actor is null then raise exception 'not authenticated'; end if;
 if p_request_key is null or normalized_name is null or char_length(normalized_name) not between 1 and 160
   or p_timezone is null or not exists(select 1 from pg_catalog.pg_timezone_names where name=p_timezone)
   or normalized_hash is null or normalized_hash !~ '^[0-9a-f]{64}$'
 then raise exception 'invalid input'; end if;
 -- Serializes both different requests and replay by this actor before any FK
 -- inserts; follows the profile-first order used by trial and checkout.
 perform 1 from profiles where id=actor for update;
 if not found then raise exception 'profile missing'; end if;
 select * into existing from business_registration_requests where actor_id=actor and request_key=p_request_key;
 if found then
   if existing.name<>normalized_name or existing.timezone<>p_timezone or existing.installation_hash<>normalized_hash then raise exception 'request conflict'; end if;
   if not exists(select 1 from devices where id=existing.device_id and business_id=existing.business_id and revoked_at is null) then raise exception 'device revoked'; end if;
   return jsonb_build_object('business_id',existing.business_id,'device_id',existing.device_id);
 end if;
 insert into businesses(name,timezone,created_by) values(normalized_name,p_timezone,actor) returning id into new_business;
 insert into memberships(business_id,user_id,role) values(new_business,actor,'owner');
 insert into devices(business_id,installation_hash,label) values(new_business,normalized_hash,'Dispositivo principal') returning id into new_device;
 insert into business_registration_requests(actor_id,request_key,name,timezone,installation_hash,business_id,device_id)
 values(actor,p_request_key,normalized_name,p_timezone,normalized_hash,new_business,new_device);
 return jsonb_build_object('business_id',new_business,'device_id',new_device);
end $$;
revoke all on function public.register_business(uuid,text,text,text) from public,anon;
grant execute on function public.register_business(uuid,text,text,text) to authenticated;
