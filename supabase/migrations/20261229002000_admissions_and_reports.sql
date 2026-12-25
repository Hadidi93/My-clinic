-- =============================================================================
-- Migration 20: hospital admissions, operation reports, discharge summaries.
--
-- Plain-language summary
--   * Hospital admissions are a normal part of the record: hospital, date in,
--     date out (empty = still admitted) and reason. The patient's own doctors
--     edit them. A consulted colleague sees them only if "Surgery & follow-up"
--     was shared.
--   * Operation reports and discharge summaries work like prescriptions: once
--     issued they can't be changed or deleted, only cancelled (by the doctor
--     who wrote it or the main doctor). A corrected one points to the one it
--     replaces. Consulted colleagues, staff and secretaries never see them.
--   * Each doctor's list of hospital names and report templates is private,
--     kept with the prescription paper, and erased with the account.
-- Run after migration 19.
-- =============================================================================

create table public.hospital_admissions (
    id               uuid primary key default gen_random_uuid(),
    patient_id       uuid not null references public.patients (id) on delete cascade,
    hospital         text not null check (char_length(hospital) between 1 and 120),
    admitted_on      date not null,
    discharged_on    date,
    reason           text check (char_length(reason) <= 500),
    surgical_case_id uuid,
    created_by       uuid not null default auth.uid() references public.doctors (id),
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    deleted_at       timestamptz,
    unique (id, patient_id),
    constraint hospital_admissions_dates_check check (discharged_on >= admitted_on),
    foreign key (surgical_case_id, patient_id) references public.surgical_cases (id, patient_id)
);
create index hospital_admissions_patient_idx on public.hospital_admissions (patient_id);
create index hospital_admissions_sync_idx on public.hospital_admissions (updated_at, id);
alter table public.hospital_admissions enable row level security;
revoke all on public.hospital_admissions from anon, authenticated;
grant select, insert, update on public.hospital_admissions to authenticated;
create policy hospital_admissions_select on public.hospital_admissions for select to authenticated
    using (public.can_read_section(patient_id, 'surgical_care') or public.was_owner_at(patient_id, created_at));
create policy hospital_admissions_insert on public.hospital_admissions for insert to authenticated
    with check (public.can_edit_patient(patient_id) and created_by = auth.uid());
create policy hospital_admissions_update on public.hospital_admissions for update to authenticated
    using (public.can_edit_patient(patient_id)) with check (public.can_edit_patient(patient_id));
create trigger hospital_admissions_set_updated_at before update on public.hospital_admissions
    for each row execute function public.set_updated_at();
create trigger hospital_admissions_audit after insert or update or delete on public.hospital_admissions
    for each row execute function public.audit_row_change();

create table public.medical_reports (
    id               uuid primary key default gen_random_uuid(),
    patient_id       uuid not null references public.patients (id) on delete cascade,
    kind             text not null check (kind in ('operation', 'discharge')),
    issued_at        timestamptz not null default now(),
    language         text not null default 'en' check (language in ('ar', 'en')),
    patient_age      int check (patient_age between 0 and 130),
    surgical_case_id uuid,
    admission_id     uuid,
    replaces_id      uuid, -- the cancelled report this one corrects
    content          jsonb not null check (jsonb_typeof(content) = 'array'
                                           and jsonb_array_length(content) between 1 and 30
                                           and char_length(content::text) <= 100000),
    letterhead       jsonb not null default '{}'::jsonb check (jsonb_typeof(letterhead) = 'object'
                                                               and char_length(letterhead::text) <= 10000),
    signed           boolean not null default false,
    cancelled_at     timestamptz,
    cancelled_by     uuid references public.doctors (id),
    cancel_reason    text check (char_length(cancel_reason) <= 300),
    created_by       uuid not null default auth.uid() references public.doctors (id),
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    deleted_at       timestamptz check (deleted_at is null), -- never deleted; the app's sync expects the column
    unique (id, patient_id),
    foreign key (surgical_case_id, patient_id) references public.surgical_cases (id, patient_id),
    foreign key (admission_id, patient_id) references public.hospital_admissions (id, patient_id),
    foreign key (replaces_id, patient_id) references public.medical_reports (id, patient_id)
);
create index medical_reports_patient_idx on public.medical_reports (patient_id);
create index medical_reports_sync_idx on public.medical_reports (updated_at, id);
alter table public.medical_reports enable row level security;
revoke all on public.medical_reports from anon, authenticated;
grant select, insert, update on public.medical_reports to authenticated;
create policy medical_reports_select on public.medical_reports for select to authenticated
    using (public.can_edit_patient(patient_id) or public.was_owner_at(patient_id, created_at));
create policy medical_reports_insert on public.medical_reports for insert to authenticated
    with check (public.can_edit_patient(patient_id) and created_by = auth.uid()
                and public.is_verified_doctor() and cancelled_at is null);
create policy medical_reports_update on public.medical_reports for update to authenticated
    using (public.can_edit_patient(patient_id)) with check (public.can_edit_patient(patient_id));

-- Issued = locked, exactly like prescriptions. The only change allowed is cancelling, once.
create function public.medical_reports_guard() returns trigger
language plpgsql security definer
set search_path = ''
as $$
begin
    -- The writer deleted their account: their details stay erased, whatever an older copy sends.
    if exists (select 1 from public.doctors where id = old.created_by and deleted_at is not null) then
        new.letterhead := '{}'::jsonb;
    elsif new.letterhead is distinct from old.letterhead then
        raise exception 'An issued report cannot be changed' using errcode = '42501';
    end if;
    if (to_jsonb(new) - array['letterhead', 'cancelled_at', 'cancelled_by', 'cancel_reason', 'updated_at'])
       is distinct from
       (to_jsonb(old) - array['letterhead', 'cancelled_at', 'cancelled_by', 'cancel_reason', 'updated_at']) then
        raise exception 'An issued report cannot be changed' using errcode = '42501';
    end if;
    if old.cancelled_at is not null then
        new.cancelled_at := old.cancelled_at;
        new.cancelled_by := old.cancelled_by;
        new.cancel_reason := old.cancel_reason;
    elsif new.cancelled_at is not null then
        if auth.uid() is distinct from old.created_by and not public.is_patient_owner(old.patient_id) then
            raise exception 'Only the doctor who wrote it or the main doctor can cancel a report' using errcode = '42501';
        end if;
        new.cancelled_by := auth.uid();
    else
        new.cancelled_by := null;
        new.cancel_reason := null;
    end if;
    return new;
end;
$$;
revoke execute on function public.medical_reports_guard() from public, anon, authenticated;
create trigger medical_reports_guard before update on public.medical_reports
    for each row execute function public.medical_reports_guard();
create trigger medical_reports_set_updated_at before update on public.medical_reports
    for each row execute function public.set_updated_at();
create trigger medical_reports_audit after insert or update or delete on public.medical_reports
    for each row execute function public.audit_row_change();

alter table public.prescription_setup
    add column hospitals jsonb not null default '[]'::jsonb
        check (jsonb_typeof(hospitals) = 'array' and char_length(hospitals::text) <= 50000),
    add column report_templates jsonb not null default '[]'::jsonb
        check (jsonb_typeof(report_templates) = 'array' and char_length(report_templates::text) <= 500000);

-- "Delete my profile" also clears the printed heading of issued reports (otherwise unchanged).
create or replace function public.doctors_erase_prescription_details() returns trigger
language plpgsql security definer
set search_path = ''
as $$
begin
    delete from public.prescription_setup where doctor_id = new.id;
    update public.prescriptions set letterhead = '{}'::jsonb where created_by = new.id;
    update public.medical_reports set letterhead = '{}'::jsonb where created_by = new.id;
    return new;
end;
$$;

-- Offline sync now includes both (otherwise unchanged).
create or replace function public.sync_pull(
    p_table    text,
    p_since    timestamptz,
    p_after_id uuid default '00000000-0000-0000-0000-000000000000',
    p_limit    int default 500
) returns jsonb
language plpgsql stable security invoker
set search_path = ''
as $$
declare
    v_result jsonb;
    v_patient_col text;
begin
    if p_table not in ('patients', 'presenting_complaints', 'medical_conditions', 'surgical_history',
                       'medications', 'allergies', 'family_history', 'social_history',
                       'examinations', 'surgical_cases', 'postop_followups',
                       'investigation_requests', 'investigation_results', 'attachments', 'prescriptions', 'appointments',
                       'hospital_admissions', 'medical_reports') then
        raise exception 'Unknown table %', p_table using errcode = '22023';
    end if;
    v_patient_col := case when p_table = 'patients' then 'id' else 'patient_id' end;

    execute format(
        'select coalesce(jsonb_agg(to_jsonb(t) order by t.updated_at, t.id), ''[]''::jsonb)
           from (select * from public.%I
                  where (updated_at, id) > ($1, $2)
                    and public.can_edit_patient(%I)
                  order by updated_at, id
                  limit $3) t',
        p_table, v_patient_col)
    into v_result
    using coalesce(p_since, '-infinity'::timestamptz),
          coalesce(p_after_id, '00000000-0000-0000-0000-000000000000'::uuid),
          least(greatest(coalesce(p_limit, 500), 1), 1000);
    return v_result;
end;
$$;
