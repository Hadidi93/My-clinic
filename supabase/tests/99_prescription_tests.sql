-- =============================================================================
-- Tests for migration 16: prescriptions. Demo data only.
-- =============================================================================
\set ON_ERROR_STOP 1
\set QUIET 1

\set admin    '''a0000000-0000-0000-0000-000000000001'''
\set main     '''a0000000-0000-0000-0000-0000000009e1'''
\set helper   '''a0000000-0000-0000-0000-0000000009e2'''
\set consult  '''a0000000-0000-0000-0000-0000000009e3'''
\set unproven '''a0000000-0000-0000-0000-0000000009e4'''
\set pat      '''b0000000-0000-0000-0000-0000000009e1'''
\set rx1      '''c0000000-0000-0000-0000-0000000009e1'''
\set rx2      '''c0000000-0000-0000-0000-0000000009e2'''

insert into auth.users (id, email, raw_user_meta_data) values
    (:main,     'rxmain@example.test',    '{"full_name": "Dr Demo Main"}'),
    (:helper,   'rxhelper@example.test',  '{"full_name": "Dr Demo Helper"}'),
    (:consult,  'rxconsult@example.test', '{"full_name": "Dr Demo Consulted"}'),
    (:unproven, 'rxnew@example.test',     '{"full_name": "Dr Demo Unapproved"}');
update public.doctors set verification_status = 'verified', specialty = 'Surgery', hospital = 'Demo',
       license_number = 'DEMO-RX-' || right(id::text, 2), phone = '+201000000000'
 where id in (:main, :helper, :consult);

set role authenticated;
set request.jwt.claim.sub = :main;
insert into public.patients (id, full_name) values (:pat, 'Demo Patient Rx');
insert into public.medications (patient_id, name) values (:pat, 'Demo medicine');
select public.create_referral(:pat, :helper, 'comanagement', null, true, current_date) as co \gset
select public.create_consult(:pat, :consult, 'Demo question', array['medications', 'identifiers']::public.record_section[],
                             false, 7, true, current_date) as c \gset

-- Writing ----------------------------------------------------------------------
insert into public.prescriptions (id, patient_id, items, diagnosis, letterhead)
values (:rx1, :pat, '[{"name": "Demo medicine", "instructions": "x"}]', 'Demo diagnosis', '{"name_en": "Dr Demo Main"}');
select tests.ok((select count(*) from public.prescriptions where id = :rx1) = 1, 'the main doctor can write a prescription');
select tests.ok(jsonb_array_length(public.sync_pull('prescriptions', null)) = 1, 'prescriptions reach the offline copy');
select tests.fails($$insert into public.prescriptions (patient_id, items) values ('b0000000-0000-0000-0000-0000000009e1', '[]')$$,
                   '23514', 'an empty prescription is refused');
select tests.fails($$insert into public.prescriptions (patient_id, items, created_by)
                     values ('b0000000-0000-0000-0000-0000000009e1', '[{"name": "x"}]', 'a0000000-0000-0000-0000-0000000009e2')$$,
                   '42501', 'nobody can prescribe in another doctor''s name');

set request.jwt.claim.sub = :helper;
select public.respond_referral(:'co', true);
insert into public.prescriptions (id, patient_id, items, letterhead)
values (:rx2, :pat, '[{"name": "Demo medicine 2"}]', '{"name_en": "Dr Demo Helper", "phone": "0100"}');
select tests.ok((select count(*) from public.prescriptions) = 2, 'a co-manager can write one and sees both');

set request.jwt.claim.sub = :unproven;
insert into public.patients (id, full_name) values ('b0000000-0000-0000-0000-0000000009e2', 'Demo Patient Unapproved');
select tests.fails($$insert into public.prescriptions (patient_id, items) values ('b0000000-0000-0000-0000-0000000009e2', '[{"name": "x"}]')$$,
                   '42501', 'a doctor who is not verified yet cannot prescribe');

-- Who sees them ----------------------------------------------------------------
set request.jwt.claim.sub = :consult;
select tests.ok((select count(*) from public.medications where patient_id = :pat) = 1
                and (select count(*) from public.prescriptions) = 0,
                'a consulted doctor sees the shared drug history but not the prescription (it can show the diagnosis)');
select tests.fails($$insert into public.prescriptions (patient_id, items) values ('b0000000-0000-0000-0000-0000000009e1', '[{"name": "x"}]')$$,
                   '42501', 'a consulted doctor cannot prescribe in this record');
set request.jwt.claim.sub = :admin;
select tests.ok((select count(*) from public.prescriptions) = 0, 'the admin cannot read prescriptions');

-- Locked once issued -------------------------------------------------------------
set request.jwt.claim.sub = :main;
select tests.fails($$update public.prescriptions set items = '[{"name": "other"}]' where id = 'c0000000-0000-0000-0000-0000000009e1'$$,
                   '42501', 'the medicines cannot be changed');
select tests.fails($$update public.prescriptions set diagnosis = null where id = 'c0000000-0000-0000-0000-0000000009e1'$$,
                   '42501', 'the diagnosis cannot be changed');
select tests.fails($$update public.prescriptions set letterhead = '{}' where id = 'c0000000-0000-0000-0000-0000000009e1'$$,
                   '42501', 'the printed heading cannot be changed');
select tests.fails($$update public.prescriptions set created_by = 'a0000000-0000-0000-0000-0000000009e2' where id = 'c0000000-0000-0000-0000-0000000009e1'$$,
                   '42501', 'the writer cannot be changed');
select tests.fails($$update public.prescriptions set deleted_at = now() where id = 'c0000000-0000-0000-0000-0000000009e1'$$,
                   '42501', 'it cannot be marked as deleted');
select tests.fails($$delete from public.prescriptions$$, '42501', 'it cannot be deleted');

-- Cancelling ---------------------------------------------------------------------
set request.jwt.claim.sub = :helper;
select tests.fails($$update public.prescriptions set cancelled_at = now() where id = 'c0000000-0000-0000-0000-0000000009e1'$$,
                   '42501', 'a co-manager cannot cancel the main doctor''s prescription');
set request.jwt.claim.sub = :main;
update public.prescriptions set cancelled_at = now(), cancel_reason = 'Demo mistake', cancelled_by = :helper where id = :rx1;
select tests.ok((select cancelled_at is not null and cancelled_by = :main and cancel_reason = 'Demo mistake'
                   from public.prescriptions where id = :rx1), 'the writer can cancel; the server records who did it');
update public.prescriptions set cancelled_at = null, cancel_reason = null where id = :rx1;
select tests.ok((select cancelled_at is not null and cancel_reason = 'Demo mistake' from public.prescriptions where id = :rx1),
                'a cancelled prescription stays cancelled');
update public.prescriptions set cancelled_at = now() where id = :rx2;
select tests.ok((select cancelled_by = :main from public.prescriptions where id = :rx2), 'the main doctor can cancel a co-manager''s');
select tests.ok((select count(*) from public.audit_log where table_name = 'prescriptions' and record_id = :rx1) = 2,
                'writing and cancelling are in the activity log');

-- Private setup --------------------------------------------------------------------
set request.jwt.claim.sub = :helper;
insert into public.prescription_setup (signature_photo, templates) values ('demo-signature', '[{"name": "Demo"}]');
insert into public.prescription_setup (doctor_id, medicines) values (:helper, '[{"name": "Demo"}]')
    on conflict (doctor_id) do update set doctor_id = excluded.doctor_id, medicines = excluded.medicines;
select tests.ok((select signature_photo = 'demo-signature' and medicines <> '[]' from public.prescription_setup),
                'a doctor keeps their own signature, templates and medicines');
set request.jwt.claim.sub = :main;
select tests.ok((select count(*) from public.prescription_setup) = 0, 'another doctor cannot read them');
select tests.fails($$insert into public.prescription_setup (doctor_id) values ('a0000000-0000-0000-0000-0000000009e3')$$,
                   '42501', 'or create them for someone else');
select tests.ok(tests.affected($$update public.prescription_setup set signature_photo = 'forged'$$) = 0, 'or change them');
set request.jwt.claim.sub = :admin;
select tests.ok((select count(*) from public.prescription_setup) = 0, 'not even the admin can read a signature');

-- Deleting the account ---------------------------------------------------------------
select tests.jwt(:helper, 1);
select public.delete_my_account();
select set_config('request.jwt.claims', '', false);
set request.jwt.claim.sub = :main;
select tests.ok((select letterhead = '{}' and items <> '[]' from public.prescriptions where id = :rx2),
                'the prescription stays in the record without the deleted doctor''s details');
update public.prescriptions set letterhead = '{"phone": "0100"}' where id = :rx2;
select tests.ok((select letterhead = '{}' from public.prescriptions where id = :rx2), 'an older copy cannot bring them back');
reset role;
select tests.ok(not exists (select 1 from public.prescription_setup where doctor_id = :helper), 'signature and templates are erased');
set role anon;
select tests.fails($$select * from public.prescriptions$$, '42501', 'signed-out visitors cannot read prescriptions');
reset role;
\echo 'ALL PRESCRIPTION TESTS PASSED'
