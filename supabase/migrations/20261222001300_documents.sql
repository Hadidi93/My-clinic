-- =============================================================================
-- Migration 13: written papers (prescriptions, history sheets, patient data
-- sheets) kept as photos or PDFs in the patient's record.
--
-- Plain-language summary
--   * A new part of the record called "documents". Each paper has a type, the
--     date on the paper and an optional note. Files use the same private,
--     encrypted storage as lab photos and are never replaced or deleted.
--   * The main doctor and co-managers see and add them. A consulted colleague
--     sees them only if "Documents" was ticked for that consult.
--   * Papers usually show the patient's name, so they can never be part of a
--     consult that hides the name. The server refuses it, not only the app.
--   * Lab/radiology staff never see them.
-- Run after migration 12.
--
-- Technical note: the new section name is compared as text in this file,
-- because PostgreSQL doesn't allow a new enum value to be used in the same
-- transaction that adds it (the Supabase SQL editor runs a file as one).
-- =============================================================================

alter type public.record_section add value if not exists 'documents';

alter table public.attachments
    add column doc_type text check (doc_type in ('prescription', 'history_sheet', 'patient_data_sheet', 'other')),
    add column doc_date date;

alter table public.attachments drop constraint attachments_section_check;
alter table public.attachments
    add constraint attachments_section_check
        check (section::text in ('investigations', 'surgical_care', 'documents')),
    -- A document has a type and stands alone; other files belong to a result or a follow-up.
    add constraint attachments_document_check
        check (case when section::text = 'documents'
                    then doc_type is not null and result_id is null and followup_id is null
                    else doc_type is null and doc_date is null end);

-- Central read rule: documents are treated like personal data in anonymized consults.
-- Keep in sync with AccessPolicy.canReadSection in core/domain.
create or replace function public.can_read_section(p_patient_id uuid, p_section public.record_section) returns boolean
language sql stable security definer
set search_path = ''
as $$
    select public.can_edit_patient(p_patient_id)
        or (
            public.is_verified_doctor()
            and exists (
                select 1
                  from public.consults c
                  join public.consult_sections s on s.consult_id = c.id
                  join public.patients p on p.id = c.patient_id
                 where c.patient_id = p_patient_id
                   and c.consultant_id = auth.uid()
                   and s.section = p_section
                   and not (p_section::text in ('identifiers', 'documents') and c.anonymized)
                   and c.revoked_at is null
                   and c.status <> 'closed'
                   and c.expires_at > now()
                   and p.deleted_at is null
                   and p.owner_id = c.requester_id
            )
        );
$$;

-- Same checks as before, plus: no documents in an anonymized consult.
create or replace function public.create_consult(
    p_patient_id        uuid,
    p_consultant_id     uuid,
    p_question          text,
    p_sections          public.record_section[],
    p_anonymize         boolean,
    p_duration_days     int,
    p_consent_confirmed boolean,
    p_consent_date      date,
    p_urgency           public.consult_urgency default 'routine'
) returns uuid
language plpgsql security definer
set search_path = ''
as $$
declare
    v_uid uuid := auth.uid();
    v_id  uuid;
    v_sections public.record_section[];
begin
    if v_uid is null then
        raise exception 'Not signed in' using errcode = '42501';
    end if;
    if not public.is_verified_doctor(v_uid) then
        raise exception 'Your account must be verified before you can share patient data' using errcode = '42501';
    end if;
    if not exists (select 1 from public.patients
                    where id = p_patient_id and owner_id = v_uid and deleted_at is null) then
        raise exception 'Patient not found' using errcode = '42501';
    end if;
    if p_consultant_id is null or p_consultant_id = v_uid then
        raise exception 'Choose another doctor to consult' using errcode = '22023';
    end if;
    if not public.is_verified_doctor(p_consultant_id) then
        raise exception 'The selected doctor is not verified' using errcode = '42501';
    end if;
    if p_consent_confirmed is not true or p_consent_date is null then
        raise exception 'Patient consent and consent date are required' using errcode = '22023';
    end if;
    if p_consent_date > current_date then
        raise exception 'Consent date cannot be in the future' using errcode = '22023';
    end if;
    if coalesce(char_length(trim(p_question)), 0) = 0 then
        raise exception 'Question is required' using errcode = '22023';
    end if;

    select coalesce(array_agg(distinct s), '{}') into v_sections
      from unnest(p_sections) as s where s is not null;
    if cardinality(v_sections) = 0 then
        raise exception 'Choose at least one section to share' using errcode = '22023';
    end if;
    if p_anonymize is null then
        raise exception 'Choose whether to anonymize the patient' using errcode = '22023';
    end if;
    if p_anonymize and 'identifiers' = any (v_sections) then
        raise exception 'An anonymized consult cannot include personal identifiers' using errcode = '22023';
    end if;
    -- Written papers usually show the patient's name.
    if p_anonymize and 'documents' = any (v_sections) then
        raise exception 'An anonymized consult cannot include written documents' using errcode = '22023';
    end if;
    if p_duration_days is null or p_duration_days not between 1 and 90 then
        raise exception 'Access duration must be between 1 and 90 days' using errcode = '22023';
    end if;

    insert into public.consults (patient_id, requester_id, consultant_id, question, urgency,
                                 anonymized, consent_confirmed, consent_date, expires_at)
    values (p_patient_id, v_uid, p_consultant_id, trim(p_question), coalesce(p_urgency, 'routine'),
            p_anonymize, true, p_consent_date, now() + make_interval(days => p_duration_days))
    returning id into v_id;

    insert into public.consult_sections (consult_id, section)
    select v_id, s from unnest(v_sections) as s;

    perform public.write_audit('share', 'consults', v_id, p_patient_id,
        jsonb_build_object('consultant_id', p_consultant_id,
                           'sections', to_jsonb(v_sections),
                           'anonymized', p_anonymize,
                           'duration_days', p_duration_days,
                           'consent_date', p_consent_date));
    return v_id;
end;
$$;

-- Files: the same rules as for the other clinical files, for the new folder too.
drop policy clinical_files_read on storage.objects;
create policy clinical_files_read on storage.objects for select to authenticated
    using (bucket_id = 'clinical-files'
           and (storage.foldername(name))[1] in ('investigations', 'surgical_care', 'documents')
           and (public.can_read_section(public.try_uuid((storage.foldername(name))[2]),
                                        ((storage.foldername(name))[1])::public.record_section)
                or ((storage.foldername(name))[1] = 'investigations'
                    and public.staff_can_access_patient(public.try_uuid((storage.foldername(name))[2])))
                -- Files of entries you may see (e.g. history kept after a transfer).
                or exists (select 1 from public.attachments a where a.storage_path = objects.name)));

drop policy clinical_files_insert on storage.objects;
create policy clinical_files_insert on storage.objects for insert to authenticated
    with check (bucket_id = 'clinical-files'
                and (storage.foldername(name))[1] in ('investigations', 'surgical_care', 'documents')
                and (public.can_edit_patient(public.try_uuid((storage.foldername(name))[2]))
                     or ((storage.foldername(name))[1] = 'investigations'
                         and public.staff_can_access_patient(public.try_uuid((storage.foldername(name))[2])))));
