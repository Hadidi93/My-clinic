-- Shows which My Clinic migrations are already in this database.
-- Safe to run any time: it only reads, it changes nothing.
select
    m.file,
    case when m.installed then '✅ already installed — skip it'
         else '❌ not installed — run this file next' end as status
from (values
    (1, '20260930000100_doctors_and_audit.sql',      to_regclass('public.doctors') is not null
                                                     and to_regprocedure('public.search_doctors(text,integer)') is not null),
    (2, '20260930000200_patient_records.sql',        to_regclass('public.postop_followups') is not null),
    (3, '20260930000300_consultations.sql',          to_regprocedure('public.get_consult_patient(uuid)') is not null),
    (4, '20260930000400_storage_profile_files.sql',  exists (select 1 from pg_policies where schemaname = 'storage' and policyname = 'licenses_admin_read')),
    (5, '20261001000500_referrals_and_sync.sql',     to_regprocedure('public.my_patient_ids()') is not null),
    (6, '20261003000600_investigations_and_files.sql', to_regprocedure('public.staff_submit_result(uuid,text,date,text,jsonb,jsonb)') is not null
                                                     and exists (select 1 from pg_policies where schemaname = 'storage' and policyname = 'clinical_files_insert')),
    (7, '20261004000700_notifications_and_consult_files.sql', to_regprocedure('public.my_referrals()') is not null
                                                     and exists (select 1 from pg_policies where schemaname = 'storage' and policyname = 'consult_files_insert')),
    (8, '20261005000800_doctor_grade_and_search.sql',  exists (select 1 from information_schema.columns
                                                              where table_schema = 'public' and table_name = 'doctors' and column_name = 'grade')),
    (9, '20261005000900_grade_change_requests.sql',    to_regprocedure('public.admin_review_grade(uuid,boolean)') is not null),
    (10, '20261006001000_access_logs_and_export.sql',  to_regprocedure('public.log_record_export(uuid)') is not null),
    (11, '20261007001100_consult_shares_name.sql',     exists (select 1 from pg_proc p join pg_namespace n on n.oid = p.pronamespace
                                                              where n.nspname = 'public' and p.proname = 'get_consult_patient'
                                                                and p.prosrc like '%name_shown%')),
    (12, '20261008001200_discharge_and_research_export.sql', to_regprocedure('public.log_research_export(uuid[])') is not null),
    (13, '20261222001300_documents.sql',               exists (select 1 from information_schema.columns
                                                              where table_schema = 'public' and table_name = 'attachments' and column_name = 'doc_type')),
    (14, '20261223001400_admin_review_notifications.sql', to_regprocedure('public.doctors_notify_admins()') is not null),
    (15, '20261224001500_delete_my_account.sql',       to_regprocedure('public.delete_my_account()') is not null),
    (16, '20261225001600_prescriptions.sql',           to_regclass('public.prescription_setup') is not null),
    (17, '20261226001700_appointments.sql',            to_regclass('public.appointments') is not null),
    (18, '20261227001800_secretaries.sql',             to_regclass('public.secretary_links') is not null),
    (19, '20261228001900_reminders.sql',               to_regprocedure('public.secretary_mark_reminded(uuid,uuid)') is not null),
    (20, '20261229002000_admissions_and_reports.sql',  to_regclass('public.medical_reports') is not null),
    (21, '20261230002100_payments.sql',                to_regclass('public.payments') is not null),
    (22, '20261231002200_review_fixes.sql',            to_regprocedure('public.entry_identity_guard()') is not null)
) as m (n, file, installed)
order by m.n;
