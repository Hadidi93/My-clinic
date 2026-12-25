-- =============================================================================
-- Tests for migration 19: reminders and booking alerts. Demo data only.
-- =============================================================================
\set ON_ERROR_STOP 1
\set QUIET 1
\set doc '''a0000000-0000-0000-0000-0000000019e1'''
\set sec '''a0000000-0000-0000-0000-0000000019e2'''
\set pat '''b0000000-0000-0000-0000-0000000019e1'''
\set ap  '''c0000000-0000-0000-0000-0000000019e1'''
\set ap2 '''c0000000-0000-0000-0000-0000000019e2'''
insert into auth.users (id, email, raw_user_meta_data) values
    (:doc, 'rdoc@example.test', '{"full_name": "Dr Demo Reminder"}'),
    (:sec, 'rsec@example.test', '{"full_name": "Demo Reminder Secretary"}');
update public.doctors set verification_status = 'verified', specialty = 'Surgery', hospital = 'Demo',
       license_number = 'DEMO-RE-1', phone = '+201000000000' where id = :doc;
update public.doctors set account_type = 'secretary' where id = :sec;

create function tests.alerts(p_doctor uuid, p_unread boolean default false) returns bigint
language sql security definer set search_path = ''
as $$ select count(*) from public.notifications where recipient_id = p_doctor and kind = 'appointments_changed'
        and (not p_unread or read_at is null) $$;

set role authenticated;
set request.jwt.claim.sub = :doc;
insert into public.patients (id, full_name) values (:pat, 'Demo Patient Reminder');
insert into public.appointments (id, patient_id, starts_at) values (:ap, :pat, '2030-02-10 10:00+00');
select tests.ok(tests.alerts(:doc) = 0, 'a doctor''s own booking does not alert them');
update public.doctors set reminder = '{"ar": "SECRET-WORDING {date} {time}"}' where id = :doc;
select tests.ok((select verification_status = 'verified' from public.doctors where id = :doc), 'the wording can be changed without a new licence check');
select tests.fails($$update public.doctors set reminder = '[]' where id = 'a0000000-0000-0000-0000-0000000019e1'$$, '23514', 'it must have the right shape');
update public.appointments set reminded_at = now() where id = :ap;
select tests.ok((select reminded_at is not null from public.appointments where id = :ap), 'a visit remembers its reminder');
update public.appointments set status = 'arrived' where id = :ap;
select tests.ok((select reminded_at is not null from public.appointments where id = :ap), 'also after a change of status');
update public.appointments set starts_at = '2030-02-10 12:00+00', status = 'booked' where id = :ap;
select tests.ok((select reminded_at is null from public.appointments where id = :ap), 'but not after a new time');

set request.jwt.claim.sub = :sec;
select tests.fails($$select public.secretary_mark_reminded('a0000000-0000-0000-0000-0000000019e1', 'c0000000-0000-0000-0000-0000000019e1')$$,
                   '42501', 'a secretary who was not accepted cannot mark reminders');
select public.secretary_request_doctor(:doc) as link \gset
select tests.ok(public.my_secretary_links()::text not like '%SECRET-WORDING%', 'nor read the wording');
set request.jwt.claim.sub = :doc;
select public.respond_secretary(:'link', true);

set request.jwt.claim.sub = :sec;
select tests.ok(public.my_secretary_links()::text like '%SECRET-WORDING%', 'an accepted one uses the doctor''s wording');
select public.secretary_mark_reminded(:doc, :ap);
select tests.ok(public.secretary_diary(:doc, '2030-02-10', '2030-02-11') -> 0 ->> 'reminded_at' is not null, 'and marks reminders');
select public.secretary_change_appointment(:doc, :ap, p_status => 'arrived');
select tests.ok(tests.alerts(:doc) = 0, 'a reminder or an arrival does not alert the doctor');
select public.secretary_book(:doc, :ap2, :pat, '2030-02-10 14:00+00', 20, 'new');
select tests.ok(tests.alerts(:doc) = 1, 'a booking does');
select public.secretary_change_appointment(:doc, :ap2, p_starts_at => '2030-02-11 14:00+00');
select public.secretary_change_appointment(:doc, :ap2, p_status => 'cancelled');
select tests.ok(tests.alerts(:doc) = 1, 'more changes soon after do not add another');
set request.jwt.claim.sub = :doc;
select public.mark_all_notifications_read();
set request.jwt.claim.sub = :sec;
select public.secretary_change_appointment(:doc, :ap2, p_starts_at => '2030-02-12 14:00+00', p_status => 'booked');
select tests.ok(tests.alerts(:doc) = 2, 'once it was read, the next change alerts again');
reset role;
update public.notifications set created_at = now() - interval '1 hour' where recipient_id = :doc;
set role authenticated;
select public.secretary_change_appointment(:doc, :ap2, p_status => 'cancelled');
select tests.ok(tests.alerts(:doc) = 3 and tests.alerts(:doc, true) = 1, 'a later one replaces the unread one');
set request.jwt.claim.sub = :doc;
select public.mark_all_notifications_read();
update public.doctors set booking_alerts = false where id = :doc;
set request.jwt.claim.sub = :sec;
select public.secretary_change_appointment(:doc, :ap2, p_status => 'booked');
select tests.ok(tests.alerts(:doc) = 3, 'none when switched off');
reset role;
update public.doctors set deleted_at = now() where id = :doc;
select tests.ok((select reminder = '{}' from public.doctors where id = :doc), 'deleting the profile erases the wording');
set role anon;
select tests.fails($$select public.secretary_mark_reminded(null, null)$$, '42501', 'signed-out visitors cannot mark reminders');
reset role;
\echo 'ALL REMINDER TESTS PASSED'
