-- =============================================================================
-- Tests for migration 18: secretary accounts. Demo data only.
-- =============================================================================
\set ON_ERROR_STOP 1
\set QUIET 1
\set doc   '''a0000000-0000-0000-0000-0000000018e1'''
\set other '''a0000000-0000-0000-0000-0000000018e2'''
\set sec   '''a0000000-0000-0000-0000-0000000018e3'''
\set sec2  '''a0000000-0000-0000-0000-0000000018e4'''
\set pat   '''b0000000-0000-0000-0000-0000000018e1'''
\set opat  '''b0000000-0000-0000-0000-0000000018e2'''
\set npat  '''b0000000-0000-0000-0000-0000000018e3'''
\set ap    '''c0000000-0000-0000-0000-0000000018e1'''
\set ap2   '''c0000000-0000-0000-0000-0000000018e2'''
insert into auth.users (id, email, raw_user_meta_data) values
    (:doc,   'sdoc@example.test',   '{"full_name": "Dr Demo Employer"}'),
    (:other, 'sother@example.test', '{"full_name": "Dr Demo Other"}'),
    (:sec,   'ssec@example.test',   '{"full_name": "Demo Secretary"}'),
    (:sec2,  'ssec2@example.test',  '{"full_name": "Demo Secretary Two"}');
update public.doctors set verification_status = 'verified', specialty = 'Surgery', hospital = 'Demo Clinic',
       license_number = 'DEMO-SE-' || right(id::text, 2), phone = '+201000000000' where id in (:doc, :other);

set role authenticated;
set request.jwt.claim.sub = :doc;
insert into public.patients (id, full_name, sex, age_years, phone, file_number, national_id, address, primary_diagnosis, tags)
values (:pat, 'أحمد Demo Patient', 'male', 40, '01000000091', 'F91', 'SECRET-NID', 'SECRET-ADDRESS', 'SECRET-DIAGNOSIS', '{SECRET-TAG}');
insert into public.medications (patient_id, name) values (:pat, 'SECRET-DRUG');
insert into public.appointments (id, patient_id, starts_at) values (:ap, :pat, '2030-01-10 10:00+00');
set request.jwt.claim.sub = :other;
insert into public.patients (id, full_name) values (:opat, 'Demo Other Patient');

-- Becoming a secretary -------------------------------------------------------
set request.jwt.claim.sub = :doc;
select tests.fails($$update public.doctors set account_type = 'secretary' where id = 'a0000000-0000-0000-0000-0000000018e1'$$,
                   '42501', 'a doctor who has had patients cannot become a secretary');
select tests.fails($$select public.secretary_request_doctor('a0000000-0000-0000-0000-0000000018e2')$$, '42501', 'a doctor cannot ask to be a secretary');
set request.jwt.claim.sub = :sec;
select tests.ok(jsonb_array_length(public.secretary_find_doctors('demo')) = 0, 'before choosing the secretary account nothing can be searched');
update public.doctors set account_type = 'secretary', phone = '+201000000092', license_number = 'X' where id = :sec;
select tests.fails($$update public.doctors set verification_status = 'verified'$$, '42501', 'a secretary cannot verify themselves');
set request.jwt.claim.sub = :sec2;
update public.doctors set account_type = 'secretary' where id = :sec2;
reset role;
select tests.ok((select count(*) from public.notifications where kind = 'account_review' and ref_id = :sec) = 0, 'the admin is not asked');
set role authenticated;
set request.jwt.claim.sub = 'a0000000-0000-0000-0000-000000000001';
select tests.ok(public.admin_review_queue()::text not like '%ssec%', 'and does not see them in the approval list');

-- Nothing before the doctor accepts --------------------------------------------
set request.jwt.claim.sub = :sec;
select tests.ok(jsonb_array_length(public.secretary_find_doctors('demo employer clinic')) = 1, 'a secretary finds a doctor by name and hospital');
select tests.ok(jsonb_array_length(public.secretary_find_doctors('de')) = 0, 'not with two letters');
select tests.ok(public.secretary_find_doctors('employer')::text not like '%example.test%', 'without the doctor''s email');
select tests.fails($$select public.secretary_diary('a0000000-0000-0000-0000-0000000018e1', '2030-01-10', '2030-01-11')$$, '42501', 'no diary without a request');
select public.secretary_request_doctor(:doc) as link \gset
select tests.ok(public.secretary_request_doctor(:doc) = :'link', 'asking twice is one request');
select tests.fails($$select public.secretary_request_doctor('a0000000-0000-0000-0000-0000000018e4')$$, '42501', 'a secretary cannot work for a secretary');
select tests.fails($$select public.secretary_diary('a0000000-0000-0000-0000-0000000018e1', '2030-01-10', '2030-01-11')$$, '42501', 'nor while the request waits');
select tests.fails($$select public.secretary_find_patients('a0000000-0000-0000-0000-0000000018e1', 'demo')$$, '42501', 'no patients either');
select tests.fails(format('select public.respond_secretary(%L, true)', :'link'), '42501', 'a secretary cannot accept their own request');
set request.jwt.claim.sub = :other;
select tests.fails(format('select public.respond_secretary(%L, true)', :'link'), '42501', 'nor can another doctor');
select tests.fails(format('select public.end_secretary(%L)', :'link'), '42501', 'or end it');
set request.jwt.claim.sub = :doc;
select tests.ok((select count(*) from public.notifications where kind = 'secretary_request' and ref_id = :'link' and read_at is null) = 1, 'the doctor is told');
select tests.ok(public.my_secretary_links() -> 0 ->> 'secretary_email' = 'ssec@example.test', 'and sees who is asking');
select public.respond_secretary(:'link', true);
select tests.ok((select count(*) from public.notifications where kind = 'secretary_request' and read_at is null) = 0, 'answering clears the alert');

-- What an accepted secretary can do ----------------------------------------------
set request.jwt.claim.sub = :sec;
select tests.ok((select count(*) from public.notifications where kind = 'secretary_response') = 1, 'the secretary is told');
select tests.ok(jsonb_array_length(public.secretary_diary(:doc, '2030-01-10', '2030-01-11')) = 1, 'the diary is visible');
select tests.ok((select array_agg(k order by k) from jsonb_object_keys(public.secretary_diary(:doc, '2030-01-10', '2030-01-11') -> 0 -> 'patient') k)
                = array['age_years', 'can_edit', 'file_number', 'full_name', 'id', 'phone', 'sex'], 'with exactly the agreed patient details');
select tests.ok(jsonb_array_length(public.secretary_find_patients(:doc, 'احمد')) = 1, 'Arabic spelling variants match');
select tests.ok(jsonb_array_length(public.secretary_find_patients(:doc, '٠١٠٠٠٠٠٠٠٩١')) = 1, 'and Arabic digits');
select tests.ok(jsonb_array_length(public.secretary_find_patients(:doc, 'f91')) = 1, 'and the file number');
select tests.ok(public.secretary_find_patients(:doc, 'demo')::text not like '%SECRET%', 'no medical or identity data');
select tests.ok(jsonb_array_length(public.secretary_find_patients(:doc, 'other')) = 0, 'and no other doctor''s patients');
select tests.fails($$select public.secretary_find_patients('a0000000-0000-0000-0000-0000000018e2', 'demo')$$, '42501', 'another doctor''s list is refused');
select tests.fails($$select public.secretary_diary('a0000000-0000-0000-0000-0000000018e1', '2030-01-01', '2031-01-01')$$, '22023', 'a whole year at once is refused');
select tests.ok(public.secretary_add_patient(:doc, :npat, ' Demo New ', 'female', 30, '01000000093', '') ->> 'full_name' = 'Demo New', 'a patient can be added');
select public.secretary_add_patient(:doc, :npat, 'Demo New', 'female', 30, '01000000093', '');
select tests.fails($$select public.secretary_add_patient('a0000000-0000-0000-0000-0000000018e1', 'b0000000-0000-0000-0000-0000000018e2', 'Demo', 'male', 1, '', '')$$,
                   '42501', 'another doctor''s patient cannot be reached by its id');
select tests.fails($$select public.secretary_add_patient('a0000000-0000-0000-0000-0000000018e1', gen_random_uuid(), 'Demo', 'male', 1, '', 'F91')$$,
                   '23505', 'a file number is used once');
select public.secretary_book(:doc, :ap2, :npat, '2030-01-10 11:00+00', 30, 'new');
select public.secretary_book(:doc, :ap2, :npat, '2030-01-10 11:00+00', 30, 'new');
select tests.ok(jsonb_array_length(public.secretary_diary(:doc, '2030-01-10', '2030-01-11')) = 2, 'a visit is booked once, even when sent twice');
select tests.fails($$select public.secretary_book('a0000000-0000-0000-0000-0000000018e1', gen_random_uuid(), 'b0000000-0000-0000-0000-0000000018e2', now(), 20, 'new')$$,
                   '42501', 'not for another doctor''s patient');
select public.secretary_change_appointment(:doc, :ap, p_status => 'arrived');
select tests.ok(public.secretary_diary(:doc, '2030-01-10', '2030-01-11') -> 0 ->> 'status' = 'arrived', 'its status can be changed');
select tests.fails($$select public.secretary_change_appointment('a0000000-0000-0000-0000-0000000018e1', 'c0000000-0000-0000-0000-0000000018e1', p_status => 'x')$$,
                   '23514', 'only to a known status');
select tests.ok(public.secretary_update_patient(:doc, :pat, 'أحمد Demo Corrected', '01000000094') ->> 'phone' = '01000000094', 'name and phone can be corrected');
select tests.fails($$select public.secretary_update_patient('a0000000-0000-0000-0000-0000000018e1', 'b0000000-0000-0000-0000-0000000018e2', 'X', '')$$,
                   '42501', 'not for another doctor''s patient');

-- The tables themselves stay closed ------------------------------------------------
select tests.ok((select count(*) from public.patients) = 0, 'the patient table is empty for a secretary');
select tests.ok((select count(*) from public.medications) + (select count(*) from public.appointments) + (select count(*) from public.attachments)
                + (select count(*) from public.prescriptions) = 0, 'and so are the medical tables');
select tests.ok((select count(*) from public.doctors) = 1, 'a secretary reads only their own profile row');
select tests.ok(jsonb_array_length(public.sync_pull('patients', null)) = 0 and cardinality(public.my_patient_ids()) = 0, 'no offline copy');
select tests.ok(tests.affected($$update public.patients set full_name = 'X'$$) = 0, 'no direct changes');
select tests.fails($$insert into public.patients (full_name) values ('Demo')$$, '42501', 'no patients of their own');
select tests.fails($$insert into public.appointments (patient_id, starts_at, doctor_id) values
    ('b0000000-0000-0000-0000-0000000018e1', now(), 'a0000000-0000-0000-0000-0000000018e1')$$, '42501', 'no direct booking');
select tests.fails($$select * from public.secretary_links$$, '42501', 'the link table is closed');
select tests.fails($$select public.require_secretary_of('a0000000-0000-0000-0000-0000000018e1')$$, '42501', 'the inner checks cannot be called');
select tests.ok((select count(*) from public.search_doctors('demo')) = 0, 'no doctor directory');
select tests.fails($$select public.patient_access_log('b0000000-0000-0000-0000-0000000018e1')$$, '42501', 'no access log');
set request.jwt.claim.sub = :sec2;
select tests.fails($$select public.secretary_diary('a0000000-0000-0000-0000-0000000018e1', '2030-01-10', '2030-01-11')$$, '42501', 'another secretary sees nothing');

-- The doctor's side ------------------------------------------------------------------
set request.jwt.claim.sub = :doc;
select tests.ok((select owner_id = :doc from public.patients where id = :npat), 'the new patient belongs to the doctor');
select tests.ok(jsonb_array_length(public.sync_pull('appointments', null)) = 2, 'the booking reaches the doctor''s phone');
select tests.ok(tests.affected($$update public.appointments set status = 'done' where id = 'c0000000-0000-0000-0000-0000000018e2'$$) = 1,
                'the doctor can change what the secretary booked');
select tests.ok((select count(*) from jsonb_array_elements(public.patient_access_log(:pat)) e
                  where e ->> 'via' = 'secretary' and e ->> 'actor_name' = 'Demo Secretary') = 2, 'the log names the secretary');

-- A deleted patient disappears
update public.patients set deleted_at = now() where id = :npat;
set request.jwt.claim.sub = :sec;
select tests.ok(jsonb_array_length(public.secretary_diary(:doc, '2030-01-10', '2030-01-11')) = 1, 'a deleted patient leaves the diary');
select tests.fails($$select public.secretary_change_appointment('a0000000-0000-0000-0000-0000000018e1', 'c0000000-0000-0000-0000-0000000018e2', p_status => 'arrived')$$,
                   '42501', 'and cannot be changed');

-- Access stops ------------------------------------------------------------------------
reset role;
update public.doctors set verification_status = 'suspended' where id = :doc;
set role authenticated;
select tests.fails($$select public.secretary_find_patients('a0000000-0000-0000-0000-0000000018e1', 'demo')$$, '42501', 'a suspended doctor''s secretary is stopped');
reset role;
update public.doctors set verification_status = 'verified' where id = :doc;
update public.doctors set verification_status = 'suspended' where id = :sec;
set role authenticated;
select tests.fails($$select public.secretary_find_patients('a0000000-0000-0000-0000-0000000018e1', 'demo')$$, '42501', 'so is a suspended secretary');
reset role;
update public.doctors set verification_status = 'pending' where id = :sec;
set role authenticated;
set request.jwt.claim.sub = :doc;
select public.end_secretary(:'link');
set request.jwt.claim.sub = :sec;
select tests.fails($$select public.secretary_diary('a0000000-0000-0000-0000-0000000018e1', '2030-01-10', '2030-01-11')$$, '42501', 'removing a secretary stops access at once');
select tests.ok(jsonb_array_length(public.my_secretary_links()) = 0, 'and the doctor leaves their list');

-- Declined, and a limit on asking again
select public.secretary_request_doctor(:doc) as link2 \gset
set request.jwt.claim.sub = :doc;
select public.respond_secretary(:'link2', false);
set request.jwt.claim.sub = :sec;
select public.secretary_request_doctor(:doc) as link3 \gset
select public.end_secretary(:'link3');
select tests.fails($$select public.secretary_request_doctor('a0000000-0000-0000-0000-0000000018e1')$$, '42501', 'at most three requests a day to one doctor');

-- Changing the kind of account ends the work
select public.secretary_request_doctor(:other) as link4 \gset
set request.jwt.claim.sub = :other;
select public.respond_secretary(:'link4', true);
set request.jwt.claim.sub = :sec;
update public.doctors set account_type = 'doctor' where id = :sec;
select tests.ok(jsonb_array_length(public.my_secretary_links()) = 0, 'becoming a doctor account ends the link');
select tests.ok((select verification_status = 'pending' from public.doctors where id = :sec), 'and needs the admin''s approval');
reset role;
select tests.ok((select count(*) from public.notifications where kind = 'account_review' and ref_id = :sec) >= 1, 'who is told');
set role anon;
select tests.fails($$select public.my_secretary_links()$$, '42501', 'signed-out visitors can call none of it');
reset role;
\echo 'ALL SECRETARY TESTS PASSED'
