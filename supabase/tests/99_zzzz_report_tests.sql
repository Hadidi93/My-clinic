-- =============================================================================
-- Tests for migration 20: admissions, operation reports, discharge summaries.
-- Demo data only.
-- =============================================================================
\set ON_ERROR_STOP 1
\set QUIET 1
\set admin   '''a0000000-0000-0000-0000-000000000001'''
\set main    '''a0000000-0000-0000-0000-0000000020e1'''
\set helper  '''a0000000-0000-0000-0000-0000000020e2'''
\set consult '''a0000000-0000-0000-0000-0000000020e3'''
\set sec     '''a0000000-0000-0000-0000-0000000020e4'''
\set unproven '''a0000000-0000-0000-0000-0000000020e5'''
\set pat     '''b0000000-0000-0000-0000-0000000020e1'''
\set pat2    '''b0000000-0000-0000-0000-0000000020e2'''
\set opcase  '''c0000000-0000-0000-0000-0000000020e1'''
\set adm     '''c0000000-0000-0000-0000-0000000020e2'''
\set r1      '''c0000000-0000-0000-0000-0000000020e3'''
\set r2      '''c0000000-0000-0000-0000-0000000020e4'''
insert into auth.users (id, email, raw_user_meta_data) values
    (:main, 'rpmain@example.test', '{"full_name": "Dr Demo Main"}'),
    (:helper, 'rphelper@example.test', '{"full_name": "Dr Demo Helper"}'),
    (:consult, 'rpconsult@example.test', '{"full_name": "Dr Demo Consulted"}'),
    (:unproven, 'rpnew@example.test', '{"full_name": "Dr Demo Unapproved"}'),
    (:sec, 'rpsec@example.test', '{"full_name": "Demo Report Secretary"}');
update public.doctors set verification_status = 'verified', specialty = 'Surgery', hospital = 'Demo',
       license_number = 'DEMO-RP-' || right(id::text, 2), phone = '+201000000000' where id in (:main, :helper, :consult);
update public.doctors set account_type = 'secretary' where id = :sec;

set role authenticated;
set request.jwt.claim.sub = :sec;
select public.secretary_request_doctor(:main) as link \gset
set request.jwt.claim.sub = :main;
select public.respond_secretary(:'link', true);
insert into public.patients (id, full_name) values (:pat, 'Demo Patient Report'), (:pat2, 'Demo Patient Other');
insert into public.surgical_cases (id, patient_id, diagnosis) values (:opcase, :pat, 'Demo diagnosis');
select public.create_referral(:pat, :helper, 'comanagement', null, true, current_date) as co \gset
select public.create_consult(:pat, :consult, 'Demo question', array['medications']::public.record_section[], false, 7, true, current_date);

-- Admissions -------------------------------------------------------------------
insert into public.hospital_admissions (id, patient_id, hospital, admitted_on, reason, surgical_case_id)
values (:adm, :pat, 'Demo Hospital', '2030-01-01', 'Demo reason', :opcase);
select tests.ok(jsonb_array_length(public.sync_pull('hospital_admissions', null)) = 1, 'an admission reaches the offline copy');
select tests.fails($$update public.hospital_admissions set discharged_on = '2029-12-31' where id = 'c0000000-0000-0000-0000-0000000020e2'$$,
                   '23514', 'the date out cannot be before the date in');
update public.hospital_admissions set discharged_on = '2030-01-01' where id = :adm;
select tests.ok((select discharged_on = admitted_on from public.hospital_admissions where id = :adm), 'the same day is fine');
select tests.fails($$insert into public.hospital_admissions (patient_id, hospital, admitted_on, surgical_case_id)
                     values ('b0000000-0000-0000-0000-0000000020e2', 'x', '2030-01-01', 'c0000000-0000-0000-0000-0000000020e1')$$,
                   '23503', 'another patient''s operation cannot be linked');
select tests.fails($$delete from public.hospital_admissions$$, '42501', 'admissions are never really deleted');
set request.jwt.claim.sub = :consult;
select tests.ok((select count(*) from public.hospital_admissions) = 0, 'a consulted doctor does not see admissions that were not shared');
set request.jwt.claim.sub = :main;
select public.create_consult(:pat, :consult, 'Demo question 2', array['surgical_care']::public.record_section[], false, 7, true, current_date);

-- Reports ----------------------------------------------------------------------
insert into public.medical_reports (id, patient_id, kind, surgical_case_id, admission_id, content, letterhead)
values (:r1, :pat, 'operation', :opcase, :adm, '[{"key": "diagnosis", "text": "Demo"}]', '{"name_en": "Dr Demo Main"}');
select tests.ok(jsonb_array_length(public.sync_pull('medical_reports', null)) = 1, 'a report reaches the offline copy');
select tests.fails($$insert into public.medical_reports (patient_id, kind, content)
                     values ('b0000000-0000-0000-0000-0000000020e1', 'other', '[{}]')$$, '23514', 'only known kinds');
select tests.fails($$insert into public.medical_reports (patient_id, kind, content)
                     values ('b0000000-0000-0000-0000-0000000020e1', 'discharge', '[]')$$, '23514', 'an empty report is refused');
select tests.fails($$insert into public.medical_reports (patient_id, kind, content, admission_id)
                     values ('b0000000-0000-0000-0000-0000000020e2', 'discharge', '[{}]', 'c0000000-0000-0000-0000-0000000020e2')$$,
                   '23503', 'another patient''s stay cannot be linked');
select tests.fails($$update public.medical_reports set content = '[{"key": "x"}]' where id = 'c0000000-0000-0000-0000-0000000020e3'$$,
                   '42501', 'an issued report cannot be changed');
select tests.fails($$update public.medical_reports set admission_id = null where id = 'c0000000-0000-0000-0000-0000000020e3'$$,
                   '42501', 'nor linked elsewhere');
select tests.fails($$update public.medical_reports set letterhead = '{}' where id = 'c0000000-0000-0000-0000-0000000020e3'$$,
                   '42501', 'nor its heading');
select tests.fails($$update public.medical_reports set deleted_at = now() where id = 'c0000000-0000-0000-0000-0000000020e3'$$,
                   '42501', 'nor marked as deleted');
select tests.fails($$delete from public.medical_reports$$, '42501', 'nor deleted');

set request.jwt.claim.sub = :consult;
select tests.ok((select count(*) from public.hospital_admissions) = 1 and (select count(*) from public.medical_reports) = 0,
                'with surgery shared, a consulted doctor sees the stay but no report');
set request.jwt.claim.sub = :sec;
select tests.ok((select count(*) from public.hospital_admissions) = 0 and (select count(*) from public.medical_reports) = 0
                and public.secretary_find_patients(:main, 'Demo Patient')::text not like '%Demo Hospital%', 'a secretary sees neither');
select tests.fails($$insert into public.medical_reports (patient_id, kind, content)
                     values ('b0000000-0000-0000-0000-0000000020e1', 'discharge', '[{}]')$$, '42501', 'a secretary cannot write one');
set request.jwt.claim.sub = :admin;
select tests.ok((select count(*) from public.medical_reports) = 0 and (select count(*) from public.hospital_admissions) = 0,
                'the admin cannot read them');
set request.jwt.claim.sub = :unproven;
insert into public.patients (id, full_name) values ('b0000000-0000-0000-0000-0000000020e5', 'Demo Patient Unapproved');
select tests.fails($$insert into public.medical_reports (patient_id, kind, content)
                     values ('b0000000-0000-0000-0000-0000000020e5', 'discharge', '[{}]')$$, '42501', 'a doctor who is not approved yet cannot issue one');

set request.jwt.claim.sub = :helper;
select public.respond_referral(:'co', true);
select tests.ok((select count(*) from public.medical_reports) = 1, 'a co-manager sees it');
select tests.fails($$update public.medical_reports set cancelled_at = now() where id = 'c0000000-0000-0000-0000-0000000020e3'$$,
                   '42501', 'but cannot cancel the main doctor''s report');
set request.jwt.claim.sub = :main;
insert into public.medical_reports (id, patient_id, kind, content, replaces_id, letterhead)
values (:r2, :pat, 'operation', '[{"key": "diagnosis", "text": "Demo corrected"}]', :r1, '{"name_en": "Dr Demo Main"}');
update public.medical_reports set cancelled_at = now(), cancel_reason = 'Replaced', cancelled_by = :helper where id = :r1;
update public.medical_reports set cancelled_at = null where id = :r1;
select tests.ok((select cancelled_at is not null and cancelled_by = :main from public.medical_reports where id = :r1),
                'the writer cancels and replaces it; it stays cancelled');

-- Private lists, and deleting the account --------------------------------------
insert into public.prescription_setup (hospitals, report_templates) values ('["Demo Hospital"]', '[{"name": "Demo"}]');
set request.jwt.claim.sub = :helper;
select tests.ok((select count(*) from public.prescription_setup) = 0, 'hospital names and templates are private');
reset role;
update public.doctors set deleted_at = now() where id = :main;
select tests.ok((select bool_and(letterhead = '{}') from public.medical_reports where created_by = :main)
                and not exists (select 1 from public.prescription_setup where doctor_id = :main),
                'deleting the account clears the headings and lists');
\echo 'ALL REPORT TESTS PASSED'
