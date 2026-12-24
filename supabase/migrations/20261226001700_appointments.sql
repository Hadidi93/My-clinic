-- =============================================================================
-- Migration 17: appointments.
--
-- Plain-language summary
--   * A doctor books appointments, in their own diary, for patients they manage.
--   * The patient's other managing doctors can see an appointment but only the
--     doctor it is with can change it.
--   * An appointment holds a time, length, kind of visit and status. There is
--     no free text on purpose: secretaries will see appointments later, and
--     they must never see medical details.
--   * Consulted colleagues and lab/radiology staff see none of it.
-- Run after migration 16.
-- =============================================================================

-- Each doctor's usual appointment length.
alter table public.doctors add column appointment_minutes int not null default 20
    check (appointment_minutes between 5 and 240);
grant update (appointment_minutes) on public.doctors to authenticated;

create table public.appointments (
    id               uuid primary key default gen_random_uuid(),
    patient_id       uuid not null references public.patients (id) on delete cascade,
    doctor_id        uuid not null default auth.uid() references public.doctors (id),
    starts_at        timestamptz not null,
    duration_minutes int not null default 20 check (duration_minutes between 5 and 480),
    visit_type       text not null default 'new' check (visit_type in ('new', 'follow_up', 'procedure', 'other')),
    status           text not null default 'booked' check (status in ('booked', 'arrived', 'done', 'cancelled', 'no_show')),
    created_by       uuid not null default auth.uid() references public.doctors (id),
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    deleted_at       timestamptz check (deleted_at is null) -- cancelled, never deleted; the app's sync expects the column
);
create index appointments_patient_idx on public.appointments (patient_id);
create index appointments_doctor_idx on public.appointments (doctor_id, starts_at);
create index appointments_sync_idx on public.appointments (updated_at, id);

alter table public.appointments enable row level security;
revoke all on public.appointments from anon, authenticated;
grant select, insert, update on public.appointments to authenticated;

create policy appointments_select on public.appointments for select to authenticated
    using (public.can_edit_patient(patient_id));
create policy appointments_insert on public.appointments for insert to authenticated
    with check (public.can_edit_patient(patient_id) and doctor_id = auth.uid() and created_by = auth.uid());
create policy appointments_update on public.appointments for update to authenticated
    using (public.can_edit_patient(patient_id) and doctor_id = auth.uid())
    with check (public.can_edit_patient(patient_id) and doctor_id = auth.uid());

-- An appointment can be moved or cancelled, but not handed to another patient or author.
create function public.appointments_guard() returns trigger
language plpgsql security definer
set search_path = ''
as $$
begin
    if new.id <> old.id or new.patient_id <> old.patient_id or new.doctor_id <> old.doctor_id or new.created_by <> old.created_by then
        raise exception 'The patient, doctor and author of an appointment cannot be changed' using errcode = '42501';
    end if;
    return new;
end;
$$;
revoke execute on function public.appointments_guard() from public, anon, authenticated;
create trigger appointments_guard before update on public.appointments
    for each row execute function public.appointments_guard();
create trigger appointments_set_updated_at before update on public.appointments
    for each row execute function public.set_updated_at();
create trigger appointments_audit after insert or update or delete on public.appointments
    for each row execute function public.audit_row_change();

-- Offline sync now includes appointments (otherwise unchanged).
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
                       'investigation_requests', 'investigation_results', 'attachments', 'prescriptions', 'appointments') then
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
