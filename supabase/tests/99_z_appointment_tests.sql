-- =============================================================================
-- Tests for migration 17: appointments. Demo data only.
-- =============================================================================
\set ON_ERROR_STOP 1
\set QUIET 1
\set main    '''a0000000-0000-0000-0000-0000000008e1'''
\set helper  '''a0000000-0000-0000-0000-0000000008e2'''
\set consult '''a0000000-0000-0000-0000-0000000008e3'''
\set pat     '''b0000000-0000-0000-0000-0000000008e1'''
\set pat2    '''b0000000-0000-0000-0000-0000000008e2'''
\set ap      '''c0000000-0000-0000-0000-0000000008e1'''
insert into auth.users (id, email, raw_user_meta_data) values
    (:main,    'apmain@example.test',    '{"full_name": "Dr Demo Main"}'),
    (:helper,  'aphelper@example.test',  '{"full_name": "Dr Demo Helper"}'),
    (:consult, 'apconsult@example.test', '{"full_name": "Dr Demo Consulted"}');
update public.doctors set verification_status = 'verified', specialty = 'Surgery', hospital = 'Demo',
       license_number = 'DEMO-AP-' || right(id::text, 2), phone = '+201000000000' where id in (:main, :helper, :consult);

set role authenticated;
set request.jwt.claim.sub = :main;
insert into public.patients (id, full_name) values (:pat, 'Demo Patient Ap'), (:pat2, 'Demo Patient Ap 2');
select public.create_referral(:pat, :helper, 'comanagement', null, true, current_date) as co \gset
select public.create_consult(:pat, :consult, 'Demo question', array['identifiers', 'medications']::public.record_section[],
                             false, 7, true, current_date) as c \gset
insert into public.appointments (id, patient_id, starts_at) values (:ap, :pat, now() + interval '1 day');
select tests.ok((select status = 'booked' and duration_minutes = 20 and doctor_id = :main from public.appointments where id = :ap),
                'a doctor can book for their own patient');
select tests.ok(jsonb_array_length(public.sync_pull('appointments', null)) = 1, 'appointments reach the offline copy');
select tests.fails($$insert into public.appointments (patient_id, starts_at, doctor_id)
    values ('b0000000-0000-0000-0000-0000000008e1', now(), 'a0000000-0000-0000-0000-0000000008e2')$$, '42501', 'not in another doctor''s diary');
select tests.fails($$insert into public.appointments (patient_id, starts_at, duration_minutes)
    values ('b0000000-0000-0000-0000-0000000008e1', now(), 0)$$, '23514', 'a length of zero is refused');
update public.appointments set starts_at = now() + interval '2 days', status = 'arrived' where id = :ap;
select tests.ok((select status = 'arrived' from public.appointments where id = :ap), 'it can be moved and its status changed');
select tests.fails($$update public.appointments set patient_id = 'b0000000-0000-0000-0000-0000000008e2'
    where id = 'c0000000-0000-0000-0000-0000000008e1'$$, '42501', 'it cannot be moved to another patient');
select tests.fails($$update public.appointments set deleted_at = now()$$, '23514', 'it cannot be marked as deleted');
select tests.fails($$delete from public.appointments$$, '42501', 'or deleted');
update public.doctors set appointment_minutes = 30 where id = :main;
select tests.ok((select appointment_minutes = 30 and verification_status = 'verified' from public.doctors where id = :main),
                'the usual length can be changed without a new licence check');
select tests.fails($$update public.doctors set appointment_minutes = 1 where id = 'a0000000-0000-0000-0000-0000000008e1'$$, '23514', 'within limits');

set request.jwt.claim.sub = :helper;
select tests.ok((select count(*) from public.appointments) = 0, 'nothing is visible before co-management is accepted');
select public.respond_referral(:'co', true);
select tests.ok((select count(*) from public.appointments) = 1, 'a co-manager sees the patient''s appointment');
select tests.ok(tests.affected($$update public.appointments set status = 'cancelled'$$) = 0, 'but cannot change the other doctor''s');
insert into public.appointments (patient_id, starts_at) values (:pat, now() + interval '3 days');
select tests.fails($$insert into public.appointments (patient_id, starts_at) values ('b0000000-0000-0000-0000-0000000008e2', now())$$,
                   '42501', 'nobody can book for a patient they do not manage');
set request.jwt.claim.sub = :consult;
select tests.ok((select count(*) from public.appointments) = 0, 'a consulted doctor sees no appointments');
set request.jwt.claim.sub = 'a0000000-0000-0000-0000-000000000001';
select tests.ok((select count(*) from public.appointments) = 0, 'nor does the admin');
reset role;
select tests.ok((select count(*) from public.audit_log where table_name = 'appointments' and record_id = :ap) = 2,
                'booking and changing are in the activity log');
set role anon;
select tests.fails($$select * from public.appointments$$, '42501', 'signed-out visitors cannot read appointments');
reset role;
\echo 'ALL APPOINTMENT TESTS PASSED'
