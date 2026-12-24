-- =============================================================================
-- Migration 18: secretary accounts.
--
-- Plain-language summary
--   * A third kind of account: 'secretary'. No admin approval: a secretary sees
--     nothing at all until a doctor accepts their request, and only that
--     doctor's bookings. The doctor (or the secretary) can end it at any time
--     and access stops at once.
--   * For a doctor who accepted them, a secretary can: see the diary; book,
--     move and mark appointments; find and add patients (they belong to the
--     doctor); correct a patient's name or phone.
--   * They only ever see a patient's name, age, sex, phone and file number.
--     The tables stay closed to them: everything goes through the functions
--     below, which return those fields and nothing else.
--   * An account that has ever had patients can't become a secretary account.
--   * Everything a secretary does is in the activity log.
-- Run after migration 17.
-- =============================================================================

alter table public.doctors drop constraint doctors_account_type_check;
alter table public.doctors add constraint doctors_account_type_check
    check (account_type in ('doctor', 'staff', 'secretary'));

alter table public.notifications drop constraint notifications_kind_check;
alter table public.notifications add constraint notifications_kind_check check (kind in
    ('consult_request', 'consult_message', 'referral_request', 'referral_response', 'lab_request', 'account_review',
     'secretary_request', 'secretary_response'));

-- -----------------------------------------------------------------------------
-- Which secretary works for which doctor
-- -----------------------------------------------------------------------------
create table public.secretary_links (
    id           uuid primary key default gen_random_uuid(),
    secretary_id uuid not null references public.doctors (id) on delete cascade,
    doctor_id    uuid not null references public.doctors (id) on delete cascade,
    status       text not null default 'pending' check (status in ('pending', 'accepted', 'declined', 'cancelled', 'ended')),
    created_at   timestamptz not null default now(),
    responded_at timestamptz,
    ended_at     timestamptz,
    ended_by     uuid,
    check (secretary_id <> doctor_id)
);
create unique index secretary_links_one_open on public.secretary_links (secretary_id, doctor_id)
    where status in ('pending', 'accepted');
create index secretary_links_doctor_idx on public.secretary_links (doctor_id, status);

alter table public.secretary_links enable row level security; -- no policies: only through the functions below
revoke all on public.secretary_links from anon, authenticated;
create trigger secretary_links_audit after insert or update or delete on public.secretary_links
    for each row execute function public.audit_row_change();

-- -----------------------------------------------------------------------------
-- Account rules
-- -----------------------------------------------------------------------------
create or replace function public.doctors_require_reverification() returns trigger
language plpgsql
set search_path = ''
as $$
begin
    -- A doctor who still owns patients can't become a staff account (transfer them first).
    if new.account_type = 'staff' and old.account_type = 'doctor'
       and exists (select 1 from public.patients where owner_id = new.id) then
        raise exception 'Transfer your patients before switching to a staff account' using errcode = '42501';
    end if;
    -- Former doctors keep reading their old patients' history, so they can never be secretaries.
    if new.account_type = 'secretary' and old.account_type <> 'secretary'
       and (old.role = 'admin' or exists (select 1 from public.patient_ownership_history where doctor_id = new.id)) then
        raise exception 'An account that has had patients, or an administrator, cannot become a secretary account' using errcode = '42501';
    end if;
    -- Requesting the grade you already have is not a request.
    if new.requested_grade is not distinct from new.grade then
        new.requested_grade := null;
    end if;
    if (new.license_number is distinct from old.license_number
        or new.license_document_path is distinct from old.license_document_path
        or new.account_type is distinct from old.account_type
        or new.facility_id is distinct from old.facility_id)
       and old.verification_status in ('verified', 'rejected')
       and new.verification_status = old.verification_status then
        new.verification_status := 'pending';
        new.verified_at := null;
        new.verified_by := null;
    end if;
    -- Approving a new account also approves the grade it asked for.
    if new.verification_status = 'verified' and old.verification_status <> 'verified'
       and new.requested_grade is not null then
        new.grade := new.requested_grade;
        new.requested_grade := null;
    end if;
    return new;
end;
$$;

-- Changing the kind of account, or deleting it, ends every secretary link.
create function public.doctors_end_secretary_links() returns trigger
language plpgsql security definer
set search_path = ''
as $$
begin
    update public.secretary_links
       set status = case when status = 'pending' then 'cancelled' else 'ended' end, ended_at = now(), ended_by = new.id
     where (secretary_id = new.id or doctor_id = new.id) and status in ('pending', 'accepted');
    return new;
end;
$$;
create trigger doctors_end_secretary_links after update on public.doctors
    for each row when (new.account_type is distinct from old.account_type or new.deleted_at is distinct from old.deleted_at)
    execute function public.doctors_end_secretary_links();

-- Secretaries are not for the admin to approve.
create or replace function public.doctors_notify_admins() returns trigger
language plpgsql security definer
set search_path = ''
as $$
declare
    v_ready_before boolean := old.verification_status = 'pending' and coalesce(trim(old.license_number), '') <> ''
                              and old.account_type <> 'secretary';
    v_ready_now    boolean := new.verification_status = 'pending' and coalesce(trim(new.license_number), '') <> ''
                              and new.account_type <> 'secretary';
    v_new_grade    boolean := new.verification_status = 'verified' and new.requested_grade is not null
                              and new.requested_grade is distinct from old.requested_grade;
begin
    if (v_ready_now and not v_ready_before) or v_new_grade then
        perform public.notify(a.id, 'account_review', new.id)
           from public.doctors a
          where a.role = 'admin' and a.verification_status = 'verified'
            and not exists (select 1 from public.notifications n
                             where n.recipient_id = a.id and n.kind = 'account_review'
                               and n.ref_id = new.id and n.read_at is null);
    elsif new.account_type = 'secretary'
          or (new.verification_status <> 'pending' and new.requested_grade is null
              and (old.verification_status = 'pending' or old.requested_grade is not null)) then
        update public.notifications set read_at = now()
         where kind = 'account_review' and ref_id = new.id and read_at is null;
    end if;
    return new;
end;
$$;

create or replace function public.admin_review_queue() returns jsonb
language sql stable security definer
set search_path = ''
as $$
    select coalesce(jsonb_agg(to_jsonb(d) - 'verified_by' order by d.created_at), '[]'::jsonb)
      from public.doctors d
     where public.is_admin()
       and d.account_type <> 'secretary'
       and (d.verification_status = 'pending' or d.requested_grade is not null);
$$;

-- The activity log says when something was done by a secretary (otherwise unchanged).
create or replace function public.audit_entry_json(a public.audit_log) returns jsonb
language sql stable security definer
set search_path = ''
as $$
    select jsonb_build_object(
        'id', a.id,
        'occurred_at', a.occurred_at,
        'action', a.action,
        'table_name', a.table_name,
        'record_id', a.record_id,
        'patient_id', a.patient_id,
        'actor_id', a.actor_id,
        'actor_name', d.full_name,
        'actor_grade', d.grade,
        'actor_is_staff', coalesce(d.account_type = 'staff', false),
        'actor_is_me', a.actor_id = auth.uid(),
        'via', case
                   when a.details ? 'via_consult' then 'consult'
                   when a.details ->> 'via' = 'staff' then 'staff'
                   when d.account_type = 'secretary' then 'secretary'
               end,
        'section', a.details ->> 'section',
        'details', a.details
    )
      from (select 1) x
      left join public.doctors d on d.id = a.actor_id;
$$;

-- -----------------------------------------------------------------------------
-- Internal checks (not callable from the app)
-- -----------------------------------------------------------------------------
create function public.is_active_secretary() returns boolean
language sql stable security definer
set search_path = ''
as $$
    select exists (select 1 from public.doctors
                    where id = auth.uid() and account_type = 'secretary'
                      and verification_status <> 'suspended' and deleted_at is null
                      and trim(full_name) <> '');
$$;

-- Stops the request unless the current user is this doctor's accepted secretary.
create function public.require_secretary_of(p_doctor_id uuid) returns void
language plpgsql stable security definer
set search_path = ''
as $$
begin
    if not (public.is_active_secretary() and public.is_verified_doctor(p_doctor_id)
            and exists (select 1 from public.secretary_links
                         where secretary_id = auth.uid() and doctor_id = p_doctor_id and status = 'accepted')) then
        raise exception 'This doctor has not accepted you as a secretary' using errcode = '42501';
    end if;
end;
$$;

-- Does this doctor manage this patient right now (own, or accepted co-management)?
create function public.doctor_manages_patient(p_doctor_id uuid, p_patient_id uuid) returns boolean
language sql stable security definer
set search_path = ''
as $$
    select exists (
        select 1 from public.patients p
         where p.id = p_patient_id and p.deleted_at is null and not public.patient_locked(p.id)
           and (p.owner_id = p_doctor_id
                or exists (select 1 from public.referrals r
                            where r.patient_id = p.id and r.to_doctor_id = p_doctor_id
                              and r.kind = 'comanagement' and r.status = 'accepted')));
$$;

-- The only patient details a secretary ever receives.
create function public.secretary_patient_json(p public.patients, p_doctor_id uuid) returns jsonb
language sql stable security definer
set search_path = ''
as $$
    select jsonb_build_object(
        'id', p.id, 'full_name', p.full_name, 'sex', p.sex,
        'age_years', coalesce(extract(year from age(current_date, p.date_of_birth))::int, p.age_years),
        'phone', p.phone, 'file_number', p.file_number,
        'can_edit', p.owner_id = p_doctor_id);
$$;

-- Same idea as the app's search: ignores case, Arabic spelling variants and digit style.
create function public.search_text(p_text text) returns text
language sql immutable
set search_path = ''
as $$
    select trim(translate(lower(coalesce(p_text, '')),
        'أإآٱىةؤئ٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹ـًٌٍَُِّْٰ',
        'اااايهوي01234567890123456789'));
$$;

-- -----------------------------------------------------------------------------
-- Connecting a secretary and a doctor
-- -----------------------------------------------------------------------------
create function public.secretary_find_doctors(p_query text) returns jsonb
language sql stable security definer
set search_path = ''
as $$
    select coalesce(jsonb_agg(jsonb_build_object('id', x.id, 'full_name', x.full_name, 'specialty', x.specialty,
                                                 'hospital', x.hospital, 'grade', x.grade) order by x.full_name), '[]'::jsonb)
      from (select d.* from public.doctors d
             where public.is_active_secretary()
               and char_length(public.search_text(p_query)) >= 3
               and d.verification_status = 'verified' and d.account_type = 'doctor' and d.deleted_at is null
               and not exists (select 1 from regexp_split_to_table(public.search_text(p_query), '\s+') w
                                where strpos(public.search_text(concat_ws(' ', d.full_name, d.specialty, d.hospital)), w) = 0)
             order by d.full_name limit 10) x;
$$;

create function public.secretary_request_doctor(p_doctor_id uuid) returns uuid
language plpgsql security definer
set search_path = ''
as $$
declare
    v_id uuid;
begin
    -- One request at a time per secretary, so the limits below hold.
    perform 1 from public.doctors where id = auth.uid() for update;
    if not public.is_active_secretary() then
        raise exception 'Only secretary accounts can ask to work for a doctor' using errcode = '42501';
    end if;
    if not public.is_verified_doctor(p_doctor_id) then
        raise exception 'Doctor not found' using errcode = '42501';
    end if;
    select id into v_id from public.secretary_links
     where secretary_id = auth.uid() and doctor_id = p_doctor_id and status in ('pending', 'accepted');
    if found then
        return v_id;
    end if;
    -- No pestering: a few requests a day.
    if (select count(*) from public.secretary_links
         where secretary_id = auth.uid() and created_at > now() - interval '1 day') >= 10
       or (select count(*) from public.secretary_links
            where secretary_id = auth.uid() and doctor_id = p_doctor_id and created_at > now() - interval '1 day') >= 3 then
        raise exception 'Too many requests today' using errcode = '42501';
    end if;
    insert into public.secretary_links (secretary_id, doctor_id) values (auth.uid(), p_doctor_id) returning id into v_id;
    perform public.notify(p_doctor_id, 'secretary_request', v_id);
    return v_id;
end;
$$;

-- The doctor's answer.
create function public.respond_secretary(p_link_id uuid, p_accept boolean) returns void
language plpgsql security definer
set search_path = ''
as $$
declare
    v public.secretary_links;
begin
    select * into v from public.secretary_links
     where id = p_link_id and doctor_id = auth.uid() and status = 'pending' for update;
    if not found or not public.is_verified_doctor() then
        raise exception 'This request is no longer waiting' using errcode = '42501';
    end if;
    update public.secretary_links
       set status = case when p_accept is true then 'accepted' else 'declined' end, responded_at = now()
     where id = v.id;
    update public.notifications set read_at = now()
     where recipient_id = auth.uid() and kind = 'secretary_request' and ref_id = v.id and read_at is null;
    perform public.notify(v.secretary_id, 'secretary_response', v.id);
end;
$$;

-- Either side can end it; access stops at once.
create function public.end_secretary(p_link_id uuid) returns void
language plpgsql security definer
set search_path = ''
as $$
begin
    update public.secretary_links
       set status = case when status = 'pending' then 'cancelled' else 'ended' end, ended_at = now(), ended_by = auth.uid()
     where id = p_link_id and auth.uid() in (doctor_id, secretary_id) and status in ('pending', 'accepted');
    if not found then
        raise exception 'This has already ended' using errcode = '42501';
    end if;
    update public.notifications set read_at = now()
     where kind = 'secretary_request' and ref_id = p_link_id and read_at is null;
end;
$$;

-- My secretaries (doctor), or the doctors I work for (secretary).
create function public.my_secretary_links() returns jsonb
language sql stable security definer
set search_path = ''
as $$
    select coalesce(jsonb_agg(jsonb_build_object(
               'id', l.id, 'status', l.status, 'created_at', l.created_at,
               'doctor', jsonb_build_object('id', d.id, 'full_name', d.full_name, 'specialty', d.specialty,
                                            'hospital', d.hospital, 'grade', d.grade),
               'appointment_minutes', d.appointment_minutes,
               'doctor_active', public.is_verified_doctor(d.id),
               'secretary_name', s.full_name, 'secretary_phone', s.phone, 'secretary_email', s.email)
               order by l.created_at), '[]'::jsonb)
      from public.secretary_links l
      join public.doctors d on d.id = l.doctor_id
      join public.doctors s on s.id = l.secretary_id
     where auth.uid() in (l.doctor_id, l.secretary_id) and l.status in ('pending', 'accepted');
$$;

-- -----------------------------------------------------------------------------
-- The secretary's work
-- -----------------------------------------------------------------------------
create function public.secretary_diary(p_doctor_id uuid, p_from timestamptz, p_to timestamptz) returns jsonb
language plpgsql stable security definer
set search_path = ''
as $$
begin
    perform public.require_secretary_of(p_doctor_id);
    if p_from is null or p_to is null or p_to <= p_from or p_to - p_from > interval '8 days' then
        raise exception 'Ask for at most a week' using errcode = '22023';
    end if;
    return (
        select coalesce(jsonb_agg(jsonb_build_object(
                   'id', a.id, 'patient_id', a.patient_id, 'doctor_id', a.doctor_id, 'starts_at', a.starts_at,
                   'duration_minutes', a.duration_minutes, 'visit_type', a.visit_type, 'status', a.status,
                   'patient', public.secretary_patient_json(p, p_doctor_id)) order by a.starts_at, a.id), '[]'::jsonb)
          from public.appointments a
          join public.patients p on p.id = a.patient_id
         where a.doctor_id = p_doctor_id and a.starts_at >= p_from and a.starts_at < p_to
           and public.doctor_manages_patient(p_doctor_id, a.patient_id));
end;
$$;

-- The doctor's own patients, by name, phone or file number.
create function public.secretary_find_patients(p_doctor_id uuid, p_query text) returns jsonb
language plpgsql stable security definer
set search_path = ''
as $$
declare
    v_q text := public.search_text(p_query);
begin
    perform public.require_secretary_of(p_doctor_id);
    if char_length(v_q) < 2 then
        return '[]'::jsonb;
    end if;
    return (
        select coalesce(jsonb_agg(public.secretary_patient_json(x, p_doctor_id) order by x.full_name), '[]'::jsonb)
          from (select p.* from public.patients p
                 where p.owner_id = p_doctor_id and p.deleted_at is null and not public.patient_locked(p.id)
                   and (not exists (select 1 from regexp_split_to_table(v_q, '\s+') w
                                     where strpos(public.search_text(p.full_name), w) = 0)
                        or strpos(public.search_text(p.phone), v_q) > 0
                        or public.search_text(p.file_number) = v_q)
                 order by p.full_name limit 30) x);
end;
$$;

-- A new patient belongs to the doctor. The app chooses the id, so trying again can't add them twice.
create function public.secretary_add_patient(
    p_doctor_id uuid, p_id uuid, p_full_name text, p_sex text, p_age_years int, p_phone text, p_file_number text
) returns jsonb
language plpgsql security definer
set search_path = ''
as $$
declare
    v public.patients;
begin
    perform public.require_secretary_of(p_doctor_id);
    insert into public.patients (id, owner_id, full_name, sex, age_years, phone, file_number)
    values (p_id, p_doctor_id, trim(p_full_name), coalesce(p_sex, 'unknown')::public.patient_sex, p_age_years,
            nullif(trim(p_phone), ''), nullif(trim(p_file_number), ''))
    on conflict (id) do nothing;
    select * into v from public.patients where id = p_id and owner_id = p_doctor_id
       and deleted_at is null and not public.patient_locked(id);
    if not found then
        raise exception 'This patient cannot be added' using errcode = '42501';
    end if;
    return public.secretary_patient_json(v, p_doctor_id);
end;
$$;

create function public.secretary_update_patient(p_doctor_id uuid, p_patient_id uuid, p_full_name text, p_phone text) returns jsonb
language plpgsql security definer
set search_path = ''
as $$
declare
    v public.patients;
begin
    perform public.require_secretary_of(p_doctor_id);
    update public.patients set full_name = trim(p_full_name), phone = nullif(trim(p_phone), '')
     where id = p_patient_id and owner_id = p_doctor_id and deleted_at is null and not public.patient_locked(id)
    returning * into v;
    if not found then
        raise exception 'Only the doctor''s own patients can be corrected' using errcode = '42501';
    end if;
    return public.secretary_patient_json(v, p_doctor_id);
end;
$$;

-- Books a visit (the app chooses the id, as above), for the doctor's own
-- patients or someone who is already in this doctor's diary.
create function public.secretary_book(
    p_doctor_id uuid, p_id uuid, p_patient_id uuid, p_starts_at timestamptz, p_minutes int, p_visit_type text
) returns void
language plpgsql security definer
set search_path = ''
as $$
begin
    perform public.require_secretary_of(p_doctor_id);
    if not public.doctor_manages_patient(p_doctor_id, p_patient_id)
       or not (exists (select 1 from public.patients where id = p_patient_id and owner_id = p_doctor_id)
               or exists (select 1 from public.appointments where patient_id = p_patient_id and doctor_id = p_doctor_id)) then
        raise exception 'This is not a patient of this doctor' using errcode = '42501';
    end if;
    insert into public.appointments (id, patient_id, doctor_id, starts_at, duration_minutes, visit_type, created_by)
    values (p_id, p_patient_id, p_doctor_id, p_starts_at, p_minutes, p_visit_type, auth.uid())
    on conflict (id) do nothing;
    if not exists (select 1 from public.appointments
                    where id = p_id and patient_id = p_patient_id and doctor_id = p_doctor_id) then
        raise exception 'This appointment cannot be booked' using errcode = '42501';
    end if;
end;
$$;

-- Moves a visit or changes its status. What is left out (null) stays as it is.
create function public.secretary_change_appointment(
    p_doctor_id uuid, p_id uuid, p_starts_at timestamptz default null, p_minutes int default null,
    p_visit_type text default null, p_status text default null
) returns void
language plpgsql security definer
set search_path = ''
as $$
begin
    perform public.require_secretary_of(p_doctor_id);
    update public.appointments
       set starts_at = coalesce(p_starts_at, starts_at), duration_minutes = coalesce(p_minutes, duration_minutes),
           visit_type = coalesce(p_visit_type, visit_type), status = coalesce(p_status, status)
     where id = p_id and doctor_id = p_doctor_id and public.doctor_manages_patient(p_doctor_id, patient_id);
    if not found then
        raise exception 'Appointment not found' using errcode = '42501';
    end if;
end;
$$;

-- -----------------------------------------------------------------------------
-- Who may call what
-- -----------------------------------------------------------------------------
revoke execute on function
    public.doctors_end_secretary_links(), public.is_active_secretary(), public.require_secretary_of(uuid),
    public.doctor_manages_patient(uuid, uuid), public.secretary_patient_json(public.patients, uuid), public.search_text(text)
    from public, anon, authenticated;
revoke execute on function
    public.secretary_find_doctors(text), public.secretary_request_doctor(uuid), public.respond_secretary(uuid, boolean),
    public.end_secretary(uuid), public.my_secretary_links(), public.secretary_diary(uuid, timestamptz, timestamptz),
    public.secretary_find_patients(uuid, text), public.secretary_add_patient(uuid, uuid, text, text, int, text, text),
    public.secretary_update_patient(uuid, uuid, text, text),
    public.secretary_book(uuid, uuid, uuid, timestamptz, int, text),
    public.secretary_change_appointment(uuid, uuid, timestamptz, int, text, text)
    from public, anon;
grant execute on function
    public.secretary_find_doctors(text), public.secretary_request_doctor(uuid), public.respond_secretary(uuid, boolean),
    public.end_secretary(uuid), public.my_secretary_links(), public.secretary_diary(uuid, timestamptz, timestamptz),
    public.secretary_find_patients(uuid, text), public.secretary_add_patient(uuid, uuid, text, text, int, text, text),
    public.secretary_update_patient(uuid, uuid, text, text),
    public.secretary_book(uuid, uuid, uuid, timestamptz, int, text),
    public.secretary_change_appointment(uuid, uuid, timestamptz, int, text, text)
    to authenticated;
