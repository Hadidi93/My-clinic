-- =============================================================================
-- Tests for migration 15: deleting one's own account. Demo data only.
-- =============================================================================
\set ON_ERROR_STOP 1
\set QUIET 1

\set admin    '''a0000000-0000-0000-0000-000000000001'''
\set leaver   '''a0000000-0000-0000-0000-0000000000f1'''
\set helper   '''a0000000-0000-0000-0000-0000000000f2'''
\set earlier  '''a0000000-0000-0000-0000-0000000000f3'''
\set oldpat   '''b0000000-0000-0000-0000-0000000000f1'''
\set newpat   '''b0000000-0000-0000-0000-0000000000f2'''
\set reviewer '''b0000000-0000-0000-0000-0000000000f3'''

-- A request whose password was typed p_minutes_ago.
create function tests.jwt(p_sub uuid, p_minutes_ago int, p_method text default 'password') returns void
language plpgsql as $$
begin
    perform set_config('request.jwt.claim.sub', p_sub::text, false);
    perform set_config('request.jwt.claims', json_build_object('sub', p_sub, 'amr', json_build_array(json_build_object(
        'method', p_method, 'timestamp', floor(extract(epoch from now()))::bigint - p_minutes_ago * 60)))::text, false);
end; $$;

insert into auth.users (id, email, raw_user_meta_data) values
    (:leaver,  'leaver@example.test',  '{"full_name": "Dr Demo Leaver"}'),
    (:helper,  'helper@example.test',  '{"full_name": "Dr Demo Helper"}'),
    (:earlier, 'earlier@example.test', '{"full_name": "Dr Demo Earlier"}');
update public.doctors set verification_status = 'verified', specialty = 'Surgery', hospital = 'Demo',
       license_number = 'DEMO-' || right(id::text, 2), phone = '+201000000000'
 where id in (:leaver, :helper, :earlier);

set role authenticated;
-- An earlier doctor transfers one patient to the leaver, who has another one too.
set request.jwt.claim.sub = :earlier;
insert into public.patients (id, full_name) values (:oldpat, 'Demo Patient Old');
insert into public.allergies (patient_id, allergen) values (:oldpat, 'Demo allergen');
select public.create_referral(:oldpat, :leaver, 'transfer', null, true, current_date) as tr \gset
set request.jwt.claim.sub = :leaver;
select public.respond_referral(:'tr', true);
insert into public.patients (id, full_name) values (:newpat, 'Demo Patient New');
select public.create_referral(:oldpat, :helper, 'comanagement', null, true, current_date) as co \gset
select public.create_consult(:newpat, :helper, 'Demo question', array['allergies']::public.record_section[],
                             false, 7, true, current_date) as consult \gset
insert into public.allergies (patient_id, allergen) values (:newpat, 'Demo allergen 2');
set request.jwt.claim.sub = :helper;
select public.respond_referral(:'co', true);
select tests.ok((select count(*) from public.patients where id = :oldpat) = 1
                and (select count(*) from public.allergies where patient_id = :newpat) = 1,
                'before: the co-manager and the consultant have access');
set request.jwt.claim.sub = :earlier;
select tests.ok((select count(*) from public.allergies where patient_id = :oldpat) = 1,
                'before: the earlier doctor keeps their own old entries');


-- Refusals --------------------------------------------------------------------
select tests.jwt(:leaver, 1);
select tests.ok((public.my_deletion_status() ->> 'active_patients')::int = 2, 'the app is told how many active patients are left');
select tests.fails($$select public.delete_my_account()$$, '22023', 'refused while there are active patients');
update public.patients set discharged_at = now() where owner_id = :leaver;
select tests.ok((public.my_deletion_status() ->> 'locked_patients')::int = 2, 'and how many records will be locked');
select tests.jwt(:leaver, 11);
select tests.fails($$select public.delete_my_account()$$, '42501', 'refused if the password was typed too long ago');
select tests.jwt(:leaver, 1, 'otp');
select tests.fails($$select public.delete_my_account()$$, '42501', 'refused without a password (e.g. an email link)');
select set_config('request.jwt.claims', '', false);
select tests.fails($$select public.delete_my_account()$$, '42501', 'refused when the sign-in time is unknown');
select tests.jwt(:admin, 1);
select tests.fails($$select public.delete_my_account()$$, '22023', 'the only administrator cannot leave');
select tests.fails($$select * from public.locked_patients$$, '42501', 'the list of locked patients is not readable');
select tests.fails($$insert into public.locked_patients values ('b0000000-0000-0000-0000-0000000000f1')$$, '42501',
                   'nobody can lock a patient through the API');
select tests.fails($$update public.doctors set deleted_at = now() where id = 'a0000000-0000-0000-0000-000000000001'$$, '42501',
                   'the deleted mark cannot be set by hand');

-- Deleting ----------------------------------------------------------------------
select tests.jwt(:leaver, 1);
select public.delete_my_account();
-- The old session token can live on for up to an hour: it must be useless.
select tests.ok((select count(*) from public.patients) = 0
                and (select count(*) from public.allergies) = 0
                and public.my_patient_ids() = '{}'
                and jsonb_array_length(public.sync_pull('patients', null)) = 0, 'the leaver sees no records any more');
select tests.ok(tests.affected($$update public.patients set full_name = 'x' where id = 'b0000000-0000-0000-0000-0000000000f2'$$) = 0,
                'and cannot change them');
select tests.fails($$select public.delete_my_account()$$, '42501', 'an account can only be deleted once');

set request.jwt.claim.sub = :helper;
select tests.ok((select count(*) from public.patients where id in (:oldpat, :newpat)) = 0
                and (select count(*) from public.allergies where patient_id in (:oldpat, :newpat)) = 0
                and not public.can_edit_patient(:oldpat), 'co-manager and consultant lose access');
select tests.ok(not exists (select 1 from jsonb_array_elements(public.my_consults()) c
                             where c ->> 'id' = :'consult' and (c ->> 'status') <> 'closed'), 'the consult is closed');
select tests.ok((select count(*) from jsonb_array_elements(public.my_referrals()) r
                  where r ->> 'patient_id' = :oldpat and r ->> 'primary_diagnosis' is not null) = 0,
                'referral lists no longer show the diagnosis');
set request.jwt.claim.sub = :earlier;
select tests.ok((select count(*) from public.patients where id = :oldpat) = 0
                and (select count(*) from public.allergies where patient_id = :oldpat) = 0,
                'the earlier doctor loses the old entries too');
set request.jwt.claim.sub = :admin;
select tests.ok((select count(*) from public.patients where id in (:oldpat, :newpat)) = 0, 'the admin cannot open them either');
select tests.ok(exists (select 1 from jsonb_array_elements(public.admin_activity_log(50)) a
                         where a ->> 'actor_id' = :leaver and a ->> 'table_name' = 'doctors' and a ->> 'action' = 'delete'),
                'the activity log shows the deletion');
select tests.ok((select count(*) from public.search_doctors('Leaver')) = 0, 'the doctor cannot be found any more');

reset role;
select tests.ok((select count(*) from public.patients where id in (:oldpat, :newpat)) = 2
                and (select count(*) from public.allergies where patient_id in (:oldpat, :newpat)) = 2,
                'the medical records themselves are kept');
select tests.ok((select email = '' and phone is null and license_number is null and specialty is null and hospital is null
                        and photo_path is null and full_name not like '%Leaver%' and verification_status = 'suspended'
                   from public.doctors where id = :leaver), 'personal details are gone');
select tests.ok(not exists (select 1 from auth.users where id = :leaver), 'the login is gone');
insert into auth.users (id, email, raw_user_meta_data) values
    ('a0000000-0000-0000-0000-0000000000f4', 'leaver@example.test', '{"full_name": "Dr Demo Back"}');
select tests.ok((select verification_status = 'pending' from public.doctors where id = 'a0000000-0000-0000-0000-0000000000f4'),
                'the same email can sign up again as a new, unapproved account');

-- Deleting a user in the dashboard behaves as before.
delete from auth.users where id = 'a0000000-0000-0000-0000-0000000000f4';
select tests.ok(not exists (select 1 from public.doctors where id = 'a0000000-0000-0000-0000-0000000000f4'),
                'dashboard: an account without records is removed with its profile');
select tests.fails($$delete from auth.users where id = 'a0000000-0000-0000-0000-0000000000f3'$$, '23503',
                   'dashboard: refused when medical records depend on the account');

-- Two admins: one may leave.
update public.doctors set role = 'admin' where id = :helper;
set role authenticated;
select tests.jwt(:helper, 0);
select public.delete_my_account();
reset role;
select tests.ok((select count(*) from public.doctors where role = 'admin' and verification_status = 'verified') = 1,
                'one of two admins can delete their account');
select set_config('request.jwt.claims', '', false);
\echo 'ALL DELETE ACCOUNT TESTS PASSED'
