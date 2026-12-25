-- =============================================================================
-- Migration 22: fixes from the security and quality review.
--   1. sync_pull looks only at the caller's own patients. Before, it checked
--      every doctor's rows one by one, which got too slow as the app grew.
--      It can also fetch the whole record of particular patients: those just
--      shared with, or transferred to, this doctor.
--   2. An entry can never be moved to another patient, or given another author
--      or date of writing.
--   3. Ids are handed out by the server only.
-- Safe with the previous app version.
-- =============================================================================

drop function public.sync_pull(text, timestamptz, uuid, int);

-- Runs with the CALLER's rights, so Row-Level Security still applies on top.
create function public.sync_pull(
    p_table    text,
    p_since    timestamptz,
    p_after_id uuid default '00000000-0000-0000-0000-000000000000',
    p_limit    int default 500,
    p_patients uuid[] default null
) returns jsonb
language plpgsql stable
set search_path = ''
as $$
declare
    v_result jsonb;
    v_ids    uuid[] := public.my_patient_ids();
begin
    if p_table not in ('patients', 'presenting_complaints', 'medical_conditions', 'surgical_history',
                       'medications', 'allergies', 'family_history', 'social_history',
                       'examinations', 'surgical_cases', 'postop_followups',
                       'investigation_requests', 'investigation_results', 'attachments', 'prescriptions', 'appointments',
                       'hospital_admissions', 'medical_reports') then
        raise exception 'Unknown table %', p_table using errcode = '22023';
    end if;
    if p_patients is not null then
        select coalesce(array_agg(i), '{}') into v_ids from unnest(v_ids) i where i = any (p_patients);
    end if;
    execute format(
        'select coalesce(jsonb_agg(to_jsonb(t) order by t.updated_at, t.id), ''[]''::jsonb)
           from (select * from public.%I
                  where %I = any ($4)
                    and (updated_at, id) > ($1, $2)
                  order by updated_at, id
                  limit $3) t',
        p_table, case when p_table = 'patients' then 'id' else 'patient_id' end)
    into v_result
    using coalesce(p_since, '-infinity'::timestamptz),
          coalesce(p_after_id, '00000000-0000-0000-0000-000000000000'::uuid),
          least(greatest(coalesce(p_limit, 500), 1), 1000),
          v_ids;
    return v_result;
end;
$$;
revoke execute on function public.sync_pull(text, timestamptz, uuid, int, uuid[]) from public, anon;
grant execute on function public.sync_pull(text, timestamptz, uuid, int, uuid[]) to authenticated;

create function public.entry_identity_guard() returns trigger
language plpgsql
set search_path = ''
as $$
begin
    if (new.id, new.patient_id, new.created_by, new.created_at)
       is distinct from (old.id, old.patient_id, old.created_by, old.created_at) then
        raise exception 'The patient, author and date of an entry cannot be changed' using errcode = '42501';
    end if;
    return new;
end;
$$;
revoke execute on function public.entry_identity_guard() from public, anon, authenticated;

do $$
declare t text;
begin
    foreach t in array array['presenting_complaints', 'medical_conditions', 'surgical_history', 'medications', 'allergies',
                             'family_history', 'social_history', 'examinations', 'surgical_cases', 'postop_followups',
                             'investigation_requests', 'investigation_results', 'attachments', 'prescriptions', 'appointments',
                             'hospital_admissions', 'medical_reports'] loop
        execute format('create trigger %I before update on public.%I for each row execute function public.entry_identity_guard()',
                       t || '_identity', t);
    end loop;
end;
$$;

revoke all on all sequences in schema public from anon, authenticated;
