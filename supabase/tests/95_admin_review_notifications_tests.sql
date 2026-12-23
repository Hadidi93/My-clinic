-- =============================================================================
-- Tests for migration 14: admins are told about accounts waiting for approval.
-- Demo data only.
-- =============================================================================
\set ON_ERROR_STOP 1
\set QUIET 1

\set admin  '''a0000000-0000-0000-0000-000000000001'''
\set owner  '''a0000000-0000-0000-0000-000000000002'''
\set newdoc '''a0000000-0000-0000-0000-0000000000e1'''

create function tests.reviews(p_ref uuid, p_unread_only boolean default false) returns bigint
language sql security definer as $$
    select count(*) from public.notifications
     where kind = 'account_review' and ref_id = p_ref and (not p_unread_only or read_at is null);
$$;
grant execute on function tests.reviews(uuid, boolean) to authenticated;

insert into auth.users (id, email, raw_user_meta_data)
values (:newdoc, 'newdoc@example.test', '{"full_name": "Dr Demo Newcomer"}');
select tests.ok(tests.reviews(:newdoc) = 0, 'signing up alone does not alert the admins');

set role authenticated;
set request.jwt.claim.sub = :newdoc;
update public.doctors set specialty = 'Surgery', hospital = 'Demo Hospital' where id = :newdoc;
select tests.ok(tests.reviews(:newdoc) = 0, 'nor does a profile without a licence number');
update public.doctors set license_number = 'DEMO-E1', phone = '+201000000077', requested_grade = 'resident' where id = :newdoc;
select tests.ok(tests.reviews(:newdoc) = 1, 'a completed profile alerts the admin once');
update public.doctors set license_number = 'DEMO-E1-B', requested_grade = 'specialist' where id = :newdoc;
select tests.ok(tests.reviews(:newdoc) = 1, 'more edits while waiting do not repeat it');
select tests.ok((select count(*) from public.notifications) = 0, 'the new doctor does not see the admins'' notification');

set request.jwt.claim.sub = :admin;
select tests.ok((select count(*) from public.notifications where kind = 'account_review' and ref_id = :newdoc and read_at is null) = 1,
                'the admin sees it in the bell list');
select public.admin_set_verification(:newdoc, 'verified');
select tests.ok(tests.reviews(:newdoc, true) = 0, 'approving the account clears the alert');

set request.jwt.claim.sub = :newdoc;
update public.doctors set requested_grade = 'consultant' where id = :newdoc;
select tests.ok(tests.reviews(:newdoc, true) = 1, 'a grade change request alerts the admin');
update public.doctors set hospital = 'Demo Hospital 2' where id = :newdoc;
select tests.ok(tests.reviews(:newdoc, true) = 1, 'an ordinary profile edit does not');
set request.jwt.claim.sub = :admin;
select public.admin_review_grade(:newdoc, false);
select tests.ok(tests.reviews(:newdoc, true) = 0, 'deciding on the grade clears the alert');

set request.jwt.claim.sub = :newdoc;
update public.doctors set license_number = 'DEMO-E1-C' where id = :newdoc;
select tests.ok(tests.reviews(:newdoc, true) = 1, 'a changed licence comes back to the admin');

reset role;
select tests.ok((select count(*) from public.notifications n join public.doctors d on d.id = n.recipient_id
                  where n.kind = 'account_review' and d.role <> 'admin') = 0, 'only admins receive it');
\echo 'ALL ADMIN REVIEW NOTIFICATION TESTS PASSED'
