-- =============================================================================
-- Migration 16: prescriptions.
--
-- Plain-language summary
--   * A verified doctor writes prescriptions for patients they manage. The
--     main doctor and co-managers see them.
--   * A prescription can't be changed or deleted once issued, only cancelled
--     (by the doctor who wrote it or the main doctor). The server enforces it.
--   * Consulted colleagues don't see the paper, because it can show the
--     diagnosis. They still see the drug history if it was shared with them.
--     Lab/radiology staff see nothing.
--   * Each doctor's paper details, templates, own medicine list and signature
--     are private: nobody else can read them, not even an administrator.
--     Deleting the account erases them.
-- Run after migration 15.
-- =============================================================================

create table public.prescriptions (
    id            uuid primary key default gen_random_uuid(),
    patient_id    uuid not null references public.patients (id) on delete cascade,
    issued_at     timestamptz not null default now(),
    language      text not null default 'ar' check (language in ('ar', 'en')),
    patient_age   int check (patient_age between 0 and 130), -- on the day it was written
    diagnosis     text check (char_length(diagnosis) <= 200), -- only if the doctor chose to print it
    items         jsonb not null check (jsonb_typeof(items) = 'array'
                                        and jsonb_array_length(items) between 1 and 20
                                        and char_length(items::text) <= 40000),
    notes         text check (char_length(notes) <= 1000),
    follow_up_on  date,
    letterhead    jsonb not null default '{}'::jsonb check (jsonb_typeof(letterhead) = 'object'
                                                            and char_length(letterhead::text) <= 10000),
    signed        boolean not null default false, -- the printed signature was switched on
    cancelled_at  timestamptz,
    cancelled_by  uuid references public.doctors (id),
    cancel_reason text check (char_length(cancel_reason) <= 300),
    created_by    uuid not null default auth.uid() references public.doctors (id),
    created_at    timestamptz not null default now(),
    updated_at    timestamptz not null default now(),
    deleted_at    timestamptz check (deleted_at is null) -- never deleted; the app's sync expects the column
);
create index prescriptions_patient_idx on public.prescriptions (patient_id);
create index prescriptions_sync_idx on public.prescriptions (updated_at, id);

alter table public.prescriptions enable row level security;
revoke all on public.prescriptions from anon, authenticated;
grant select, insert, update on public.prescriptions to authenticated;

create policy prescriptions_select on public.prescriptions for select to authenticated
    using (public.can_edit_patient(patient_id) or public.was_owner_at(patient_id, created_at));
create policy prescriptions_insert on public.prescriptions for insert to authenticated
    with check (public.can_edit_patient(patient_id) and created_by = auth.uid()
                and public.is_verified_doctor() and cancelled_at is null);
create policy prescriptions_update on public.prescriptions for update to authenticated
    using (public.can_edit_patient(patient_id)) with check (public.can_edit_patient(patient_id));

-- Issued = locked. The only change allowed is cancelling, once.
create function public.prescriptions_guard() returns trigger
language plpgsql security definer
set search_path = ''
as $$
begin
    -- The writer deleted their account: their details stay erased, whatever an older copy sends.
    if exists (select 1 from public.doctors where id = old.created_by and deleted_at is not null) then
        new.letterhead := '{}'::jsonb;
    elsif new.letterhead is distinct from old.letterhead then
        raise exception 'An issued prescription cannot be changed' using errcode = '42501';
    end if;
    if (to_jsonb(new) - array['letterhead', 'cancelled_at', 'cancelled_by', 'cancel_reason', 'updated_at'])
       is distinct from
       (to_jsonb(old) - array['letterhead', 'cancelled_at', 'cancelled_by', 'cancel_reason', 'updated_at']) then
        raise exception 'An issued prescription cannot be changed' using errcode = '42501';
    end if;
    if old.cancelled_at is not null then
        -- Already cancelled: it stays exactly as it was.
        new.cancelled_at := old.cancelled_at;
        new.cancelled_by := old.cancelled_by;
        new.cancel_reason := old.cancel_reason;
    elsif new.cancelled_at is not null then
        if auth.uid() is distinct from old.created_by and not public.is_patient_owner(old.patient_id) then
            raise exception 'Only the doctor who wrote it or the main doctor can cancel a prescription' using errcode = '42501';
        end if;
        new.cancelled_by := auth.uid();
    else
        new.cancelled_by := null;
        new.cancel_reason := null;
    end if;
    return new;
end;
$$;
revoke execute on function public.prescriptions_guard() from public, anon, authenticated;
create trigger prescriptions_guard before update on public.prescriptions
    for each row execute function public.prescriptions_guard();
create trigger prescriptions_set_updated_at before update on public.prescriptions
    for each row execute function public.set_updated_at();
create trigger prescriptions_audit after insert or update or delete on public.prescriptions
    for each row execute function public.audit_row_change();

-- One private row per doctor.
create table public.prescription_setup (
    doctor_id         uuid primary key default auth.uid() references public.doctors (id) on delete cascade,
    letterhead        jsonb not null default '{}'::jsonb check (jsonb_typeof(letterhead) = 'object' and char_length(letterhead::text) <= 10000),
    templates         jsonb not null default '[]'::jsonb check (jsonb_typeof(templates) = 'array' and char_length(templates::text) <= 300000),
    medicines         jsonb not null default '[]'::jsonb check (jsonb_typeof(medicines) = 'array' and char_length(medicines::text) <= 300000),
    signature_drawing jsonb not null default '[]'::jsonb check (jsonb_typeof(signature_drawing) = 'array' and char_length(signature_drawing::text) <= 200000),
    signature_photo   text check (char_length(signature_photo) <= 700000),
    logo_photo        text check (char_length(logo_photo) <= 700000),
    updated_at        timestamptz not null default now()
);
alter table public.prescription_setup enable row level security;
revoke all on public.prescription_setup from anon, authenticated;
grant select, insert, update on public.prescription_setup to authenticated;
create policy prescription_setup_own on public.prescription_setup for all to authenticated
    using (doctor_id = auth.uid()) with check (doctor_id = auth.uid());
create trigger prescription_setup_set_updated_at before update on public.prescription_setup
    for each row execute function public.set_updated_at();

-- "Delete my profile" (migration 15) also erases the signature, logo, templates
-- and the name, address and phone printed on issued prescriptions.
create function public.doctors_erase_prescription_details() returns trigger
language plpgsql security definer
set search_path = ''
as $$
begin
    delete from public.prescription_setup where doctor_id = new.id;
    update public.prescriptions set letterhead = '{}'::jsonb where created_by = new.id;
    return new;
end;
$$;
revoke execute on function public.doctors_erase_prescription_details() from public, anon, authenticated;
create trigger doctors_erase_prescription_details after update of deleted_at on public.doctors
    for each row when (old.deleted_at is null and new.deleted_at is not null)
    execute function public.doctors_erase_prescription_details();

-- Offline sync now includes prescriptions (otherwise unchanged).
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
                       'investigation_requests', 'investigation_results', 'attachments', 'prescriptions') then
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
