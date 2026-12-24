-- =============================================================================
-- Migration 15: "Delete my profile".
--
-- Plain-language summary
--   * A doctor (or lab staff member) can delete their own account from the app.
--     They must have typed their password in the last 10 minutes.
--   * Refused while the doctor still has active patients (transfer or discharge
--     them first), and for the only administrator.
--   * The login, name, email, phone, photo, licence and other personal details
--     are removed. The profile row stays as "Deleted account" so that medical
--     records and the activity log still fit together.
--   * The doctor's discharged patients are LOCKED: they stay stored, but nobody
--     can open them through the app: not co-managers, earlier doctors,
--     consultants, lab staff or the admin.
-- Run after migration 14.
-- =============================================================================

alter table public.doctors add column deleted_at timestamptz;

-- A separate table, not a column on patients: installed app versions send whole
-- patient rows back, and an unknown column would make those updates fail.
create table public.locked_patients (
    patient_id uuid primary key references public.patients (id) on delete cascade,
    locked_at  timestamptz not null default now(),
    locked_by  uuid not null references public.doctors (id)
);
alter table public.locked_patients enable row level security; -- no policies: nobody reads it through the API
revoke all on public.locked_patients from anon, authenticated;

create function public.patient_locked(p_patient_id uuid) returns boolean
language sql stable security definer
set search_path = ''
as $$
    select exists (select 1 from public.locked_patients where patient_id = p_patient_id);
$$;
revoke execute on function public.patient_locked(uuid) from public, anon;
grant execute on function public.patient_locked(uuid) to authenticated;

-- -----------------------------------------------------------------------------
-- Every way to reach a patient now also checks the lock. The functions are the
-- same as before apart from "not public.patient_locked(...)".
-- -----------------------------------------------------------------------------
create or replace function public.is_patient_owner(p_patient_id uuid)
 returns boolean
 language sql
 stable security definer
 set search_path = ''
AS $$
    select exists (
        select 1 from public.patients
        where id = p_patient_id and owner_id = auth.uid() and not public.patient_locked(id)
    );
$$;

create or replace function public.is_comanager(p_patient_id uuid)
 returns boolean
 language sql
 stable security definer
 set search_path = ''
AS $$
    select public.is_verified_doctor()
       and exists (
           select 1
             from public.referrals r
             join public.patients p on p.id = r.patient_id
            where r.patient_id = p_patient_id
              and r.to_doctor_id = auth.uid()
              and r.kind = 'comanagement'
              and r.status = 'accepted'
              and p.deleted_at is null
              and not public.patient_locked(p.id)
       );
$$;

create or replace function public.was_owner_at(p_patient_id uuid, p_at timestamp with time zone)
 returns boolean
 language sql
 stable security definer
 set search_path = ''
AS $$
    select exists (
        select 1 from public.patient_ownership_history h
         where h.patient_id = p_patient_id
           and h.doctor_id = auth.uid()
           and h.owned_until is not null
           and p_at <= h.owned_until
           and not public.patient_locked(p_patient_id)
    );
$$;

create or replace function public.my_patient_ids()
 returns uuid[]
 language sql
 stable security definer
 set search_path = ''
AS $$
    select coalesce(array_agg(id), '{}') from (
        select id from public.patients where owner_id = auth.uid() and not public.patient_locked(id)
        union
        select r.patient_id from public.referrals r
          join public.patients p on p.id = r.patient_id
         where r.to_doctor_id = auth.uid() and r.kind = 'comanagement' and r.status = 'accepted'
           and p.deleted_at is null and not public.patient_locked(p.id) and public.is_verified_doctor()
    ) ids;
$$;

create or replace function public.staff_request_open(p_request_id uuid)
 returns investigation_requests
 language sql
 stable security definer
 set search_path = ''
AS $$
    select r.*
      from public.investigation_requests r
      join public.patients p on p.id = r.patient_id
     where r.id = p_request_id
       and public.is_verified_staff()
       and r.facility_id = public.my_facility_id()
       and r.status in ('requested', 'sample_taken', 'result_uploaded')
       and r.deleted_at is null
       and p.deleted_at is null
           and not public.patient_locked(p.id);
$$;

create or replace function public.staff_can_access_patient(p_patient_id uuid)
 returns boolean
 language sql
 stable security definer
 set search_path = ''
AS $$
    select public.is_verified_staff() and exists (
        select 1
          from public.investigation_requests r
          join public.patients p on p.id = r.patient_id
         where r.patient_id = p_patient_id
           and r.facility_id = public.my_facility_id()
           and r.status in ('requested', 'sample_taken', 'result_uploaded')
           and r.deleted_at is null
           and p.deleted_at is null
           and not public.patient_locked(p.id)
    );
$$;

create or replace function public.staff_worklist()
 returns jsonb
 language sql
 stable security definer
 set search_path = ''
AS $$
    select coalesce(jsonb_agg(item order by urgency_rank, requested_at), '[]'::jsonb)
      from (
        select jsonb_build_object(
                   'id', r.id, 'patient_id', r.patient_id, 'kind', r.kind, 'tests', to_jsonb(r.tests),
                   'urgency', r.urgency, 'status', r.status, 'requested_at', r.requested_at,
                   'patient_name', p.full_name, 'patient_sex', p.sex, 'file_number', p.file_number,
                   'age_years', coalesce(extract(year from age(current_date, p.date_of_birth))::int, p.age_years),
                   'requested_by', d.full_name
               ) as item,
               case r.urgency when 'stat' then 0 when 'urgent' then 1 else 2 end as urgency_rank,
               r.requested_at
          from public.investigation_requests r
          join public.patients p on p.id = r.patient_id
          join public.doctors d on d.id = r.created_by
         where public.is_verified_staff()
           and r.facility_id = public.my_facility_id()
           and r.status in ('requested', 'sample_taken', 'result_uploaded')
           and r.deleted_at is null
           and p.deleted_at is null
           and not public.patient_locked(p.id)
      ) x;
$$;

create or replace function public.my_referrals()
 returns jsonb
 language sql
 stable security definer
 set search_path = ''
AS $$
    select coalesce(jsonb_agg(x order by (x ->> 'created_at') desc), '[]'::jsonb)
      from (
        select jsonb_build_object(
                   'id', r.id,
                   'patient_id', r.patient_id,
                   'direction', case when r.from_doctor_id = auth.uid() then 'sent' else 'received' end,
                   'kind', r.kind,
                   'status', r.status,
                   'note', r.note,
                   'created_at', r.created_at,
                   'responded_at', r.responded_at,
                   'ended_at', r.ended_at,
                   'other_doctor', jsonb_build_object('id', o.id, 'full_name', o.full_name, 'specialty', o.specialty,
                                                      'hospital', o.hospital, 'grade', o.grade),
                   'patient_name', p.full_name,
                   'patient_sex', p.sex,
                   'patient_age', coalesce(extract(year from age(current_date, p.date_of_birth))::int, p.age_years),
                   'primary_diagnosis', case when not public.patient_locked(p.id) then p.primary_diagnosis end
               ) as x
          from public.referrals r
          join public.patients p on p.id = r.patient_id
          join public.doctors o on o.id = case when r.from_doctor_id = auth.uid() then r.to_doctor_id else r.from_doctor_id end
         where r.from_doctor_id = auth.uid()
            or (r.to_doctor_id = auth.uid() and public.is_verified_doctor())
      ) t;
$$;

drop policy patients_select on public.patients;
create policy patients_select on public.patients for select to authenticated
    using ((owner_id = auth.uid() or public.is_comanager(id) or public.was_owner_at(id, created_at))
           and not public.patient_locked(id));

-- -----------------------------------------------------------------------------
-- The profile row must outlive the login, so it can't depend on it any more.
-- Deleting a user in the Supabase dashboard still behaves as before: the
-- profile goes too, and it is refused if medical records depend on it.
-- -----------------------------------------------------------------------------
alter table public.doctors drop constraint doctors_id_fkey;

create function public.handle_user_deleted() returns trigger
language plpgsql security definer
set search_path = ''
as $$
begin
    delete from public.doctors where id = old.id and deleted_at is null;
    return old;
end;
$$;
revoke execute on function public.handle_user_deleted() from public, anon, authenticated;
create trigger on_auth_user_deleted before delete on auth.users
    for each row execute function public.handle_user_deleted();

-- What still stands in the way of deleting my account (shown by the app).
create function public.my_deletion_status() returns jsonb
language sql stable security definer
set search_path = ''
as $$
    select jsonb_build_object(
        'active_patients', (select count(*) from public.patients
                             where owner_id = auth.uid() and deleted_at is null and discharged_at is null),
        'locked_patients', (select count(*) from public.patients
                             where owner_id = auth.uid() and deleted_at is null and discharged_at is not null),
        'only_admin', public.is_admin() and not exists (
                          select 1 from public.doctors
                           where role = 'admin' and verification_status = 'verified' and id <> auth.uid()));
$$;
revoke execute on function public.my_deletion_status() from public, anon;
grant execute on function public.my_deletion_status() to authenticated;

create function public.delete_my_account() returns void
language plpgsql security definer
set search_path = ''
as $$
declare
    v_uid uuid := auth.uid();
    v_now timestamptz := now();
    c     record;
begin
    -- Admins one after the other, so that two can't leave at the same moment.
    perform 1 from public.doctors where role = 'admin' order by id for update;
    perform 1 from public.doctors where id = v_uid and deleted_at is null for update;
    if v_uid is null or not found then
        raise exception 'Account not found' using errcode = '42501';
    end if;
    -- The password must have been typed just now, not only at some earlier sign-in.
    if not exists (
        select 1 from jsonb_array_elements(coalesce(auth.jwt() -> 'amr', '[]'::jsonb)) m
         where m ->> 'method' = 'password'
           and (m ->> 'timestamp')::numeric > extract(epoch from v_now - interval '10 minutes')) then
        raise exception 'Enter your password again' using errcode = '42501';
    end if;
    if (public.my_deletion_status() ->> 'only_admin')::boolean then
        raise exception 'The only administrator cannot delete their account' using errcode = '22023';
    end if;
    perform 1 from public.patients where owner_id = v_uid for update;
    if exists (select 1 from public.patients
                where owner_id = v_uid and deleted_at is null and discharged_at is null) then
        raise exception 'Transfer or discharge your active patients first' using errcode = '22023';
    end if;

    -- 1. Sharing ends, in both directions.
    update public.referrals set status = 'declined', responded_at = v_now
     where to_doctor_id = v_uid and status = 'pending';
    update public.referrals r
       set status = case when r.status = 'pending' then 'cancelled'::public.referral_status
                         else 'ended'::public.referral_status end,
           ended_at = v_now, ended_by = v_uid
     where r.status in ('pending', 'accepted') and r.kind = 'comanagement'
       and (r.from_doctor_id = v_uid or r.to_doctor_id = v_uid
            or exists (select 1 from public.patients p where p.id = r.patient_id and p.owner_id = v_uid));
    update public.referrals set status = 'cancelled', ended_at = v_now, ended_by = v_uid
     where from_doctor_id = v_uid and status = 'pending';
    for c in update public.consults set status = 'closed', closed_at = v_now
              where (requester_id = v_uid or consultant_id = v_uid) and status <> 'closed'
          returning id, patient_id loop
        perform public.write_audit('close', 'consults', c.id, c.patient_id, '{}'::jsonb);
    end loop;

    -- 2. The remaining patients are locked (also entries marked as deleted).
    insert into public.locked_patients (patient_id, locked_at, locked_by)
    select id, v_now, v_uid from public.patients where owner_id = v_uid
    on conflict do nothing;

    -- 3. Personal details go; the empty profile stays for the records.
    delete from public.device_tokens where user_id = v_uid;
    delete from public.notifications where recipient_id = v_uid;
    update public.doctors
       set full_name = 'Deleted account / حساب محذوف', email = '', specialty = null, hospital = null,
           license_number = null, phone = null, photo_path = null, license_document_path = null,
           facility_id = null, grade = null, requested_grade = null, role = 'doctor',
           verification_status = 'suspended', verification_note = null, verified_at = null, verified_by = null,
           deleted_at = v_now
     where id = v_uid;
    perform public.write_audit('delete', 'doctors', v_uid, null, '{}'::jsonb);

    -- 4. The login itself (Supabase removes its sessions with it).
    delete from auth.users where id = v_uid;
end;
$$;
revoke execute on function public.delete_my_account() from public, anon;
grant execute on function public.delete_my_account() to authenticated;
