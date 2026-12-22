-- =============================================================================
-- Tests for migration 13: written papers (prescriptions, history sheets).
-- Demo data only. Reuses the accounts and patients of the earlier tests.
-- =============================================================================
\set ON_ERROR_STOP 1
\set QUIET 1

\set owner      '''a0000000-0000-0000-0000-000000000002'''
\set colleague  '''a0000000-0000-0000-0000-000000000004'''
\set patient2   '''b0000000-0000-0000-0000-000000000002'''

-- Start clean: consults left open by earlier tests would also give access.
update public.consults set status = 'closed', closed_at = now()
 where patient_id = :patient2 and status <> 'closed';

set role authenticated;
set request.jwt.claim.sub = :owner;

insert into storage.objects (bucket_id, name)
values ('clinical-files', 'documents/b0000000-0000-0000-0000-000000000002/rx1.jpg');
insert into public.attachments (patient_id, section, storage_path, mime_type, doc_type, doc_date, caption)
values (:patient2, 'documents', 'documents/b0000000-0000-0000-0000-000000000002/rx1.jpg', 'image/jpeg',
        'prescription', '2026-12-01', 'Demo prescription');
select tests.ok((select count(*) from public.attachments where doc_type = 'prescription') = 1,
                'the main doctor can add a written prescription');
select tests.ok((select count(*) from jsonb_array_elements(public.sync_pull('attachments', null)) x
                  where x ->> 'doc_type' = 'prescription' and x ->> 'doc_date' = '2026-12-01') = 1,
                'documents reach the offline copy');

select tests.fails($$insert into public.attachments (patient_id, section, storage_path, mime_type)
                     values ('b0000000-0000-0000-0000-000000000002', 'documents',
                             'documents/b0000000-0000-0000-0000-000000000002/x1.jpg', 'image/jpeg')$$,
                   '23514', 'a document needs a type');
select tests.fails($$insert into public.attachments (patient_id, section, storage_path, mime_type, doc_type)
                     values ('b0000000-0000-0000-0000-000000000002', 'documents',
                             'documents/b0000000-0000-0000-0000-000000000002/x2.jpg', 'image/jpeg', 'selfie')$$,
                   '23514', 'only known document types are accepted');
select tests.fails($$insert into public.attachments (patient_id, section, storage_path, mime_type, doc_type)
                     values ('b0000000-0000-0000-0000-000000000002', 'surgical_care',
                             'surgical_care/b0000000-0000-0000-0000-000000000002/x3.jpg', 'image/jpeg', 'other')$$,
                   '23514', 'a wound photo cannot be labelled as a document');
select tests.fails($$insert into public.attachments (patient_id, section, storage_path, mime_type, doc_type)
                     values ('b0000000-0000-0000-0000-000000000002', 'documents',
                             'investigations/b0000000-0000-0000-0000-000000000002/x4.jpg', 'image/jpeg', 'other')$$,
                   '23514', 'a document must be stored in the documents folder');

-- Consults ------------------------------------------------------------------
select tests.fails($$select public.create_consult('b0000000-0000-0000-0000-000000000002', 'a0000000-0000-0000-0000-000000000004',
                     'q', array['allergies', 'documents']::public.record_section[], true, 7, true, current_date)$$,
                   '22023', 'documents cannot be shared while the name is hidden');

select public.create_consult(:patient2, :colleague, 'Demo: without papers',
                             array['allergies']::public.record_section[], false, 7, true, current_date) as without \gset
set request.jwt.claim.sub = :colleague;
select tests.ok((select count(*) from public.attachments where section = 'documents') = 0
                and (select count(*) from storage.objects where name like 'documents/%') = 0,
                'a consulted colleague does not see documents that were not ticked');
select tests.fails($$insert into storage.objects (bucket_id, name)
                     values ('clinical-files', 'documents/b0000000-0000-0000-0000-000000000002/evil.jpg')$$,
                   '42501', 'a consulted colleague cannot add documents');

set request.jwt.claim.sub = :owner;
select public.create_consult(:patient2, :colleague, 'Demo: with papers',
                             array['documents']::public.record_section[], false, 7, true, current_date) as withdocs \gset
set request.jwt.claim.sub = :colleague;
select tests.ok((select count(*) from public.attachments where section = 'documents') = 1
                and (select count(*) from storage.objects where name like 'documents/%') = 1,
                'ticking Documents shares the papers and their files');
select tests.ok((select count(*) from public.attachments where section <> 'documents') = 0,
                'but not the other files');

-- Even a row that slipped past create_consult must not leak.
reset role;
update public.consults set anonymized = true where id = :'withdocs';
set role authenticated;
select tests.ok((select count(*) from public.attachments where section = 'documents') = 0
                and (select count(*) from storage.objects where name like 'documents/%') = 0,
                'an anonymized consult never shows documents');
reset role;
update public.consults set anonymized = false where id = :'withdocs';
set role authenticated;

set request.jwt.claim.sub = :owner;
select public.revoke_consult(:'withdocs');
set request.jwt.claim.sub = :colleague;
select tests.ok((select count(*) from public.attachments where section = 'documents') = 0,
                'withdrawing the consult hides the documents at once');

-- Lab/radiology staff -------------------------------------------------------
reset role;
select id as staff from public.doctors where account_type = 'staff' limit 1 \gset
set role authenticated;
set request.jwt.claim.sub = :'staff';
select tests.ok((select count(*) from public.attachments) = 0
                and (select count(*) from storage.objects where name like 'documents/%') = 0,
                'lab staff never see documents');
reset role;
\echo 'ALL DOCUMENT TESTS PASSED'
