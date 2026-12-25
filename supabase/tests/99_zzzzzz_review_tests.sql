-- Tests for migration 22. All people and patients are fake demo data.
\set ON_ERROR_STOP 1
\set QUIET 1
\set one  '''a0000000-0000-0000-0000-0000000022e1'''
\set two  '''a0000000-0000-0000-0000-0000000022e2'''
\set pat  '''b0000000-0000-0000-0000-0000000022e1'''
\set pat2 '''b0000000-0000-0000-0000-0000000022e2'''
reset role;
insert into auth.users (id, email) values (:one, 'review1@example.com'), (:two, 'review2@example.com');
update public.doctors set full_name = 'Dr Review', verification_status = 'verified', specialty = 'Surgery', hospital = 'Demo',
       license_number = 'DEMO-RV-' || right(id::text, 1), phone = '+201000000000' where id in (:one, :two);

set role authenticated;
set request.jwt.claim.sub = :one;
insert into public.patients (id, full_name) values (:pat, 'Demo Review One'), (:pat2, 'Demo Review Two');
insert into public.allergies (patient_id, allergen) values (:pat, 'Demo allergy'), (:pat2, 'Demo other');
select tests.ok(jsonb_array_length(public.sync_pull('allergies', null)) = 2, 'a doctor downloads all their patients'' entries');
select tests.ok(jsonb_array_length(public.sync_pull('allergies', null, p_patients => array[:pat]::uuid[])) = 1, 'or those of one patient');
select tests.fails($$update public.allergies set patient_id = 'b0000000-0000-0000-0000-0000000022e2' where allergen = 'Demo allergy'$$, '42501', 'an entry cannot be moved to another patient');
select tests.fails($$update public.allergies set created_by = 'a0000000-0000-0000-0000-0000000022e2' where allergen = 'Demo allergy'$$, '42501', 'or be put in a colleague''s name');
select tests.fails($$update public.allergies set created_at = '2020-01-01' where allergen = 'Demo allergy'$$, '42501', 'or be backdated');
select tests.ok(tests.affected($$update public.allergies set allergen = 'Demo changed' where allergen = 'Demo allergy'$$) = 1, 'but its text can be corrected');

set request.jwt.claim.sub = :two;
select tests.ok(public.sync_pull('allergies', null, p_patients => array[:pat]::uuid[]) = '[]', 'asking for a stranger''s patient gives nothing');
set request.jwt.claim.sub = :one;
select public.create_referral(:pat, :two, 'comanagement', null, true, current_date) as r \gset
set test.r = :'r';
set request.jwt.claim.sub = :two;
select public.respond_referral(current_setting('test.r')::uuid, true);
select tests.ok(jsonb_array_length(public.sync_pull('allergies', null, p_patients => array[:pat, :pat2]::uuid[])) = 1, 'a co-manager gets the shared patient''s older entries, and no others');
set request.jwt.claim.sub = '';
set role anon;
select tests.fails($$select public.sync_pull('allergies', null)$$, '42501', 'nothing without signing in');
reset role;
select tests.ok(not exists (select 1 from pg_class c, unnest(array['anon', 'authenticated']) r
    where relnamespace = 'public'::regnamespace and relkind = 'S' and has_sequence_privilege(r, c.oid, 'usage')), 'ids come from the server only');
select tests.ok(not exists (select 1 from pg_proc p where pronamespace = 'public'::regnamespace and prosecdef and has_function_privilege('anon', p.oid, 'execute')),
    'no privileged function can be called without signing in');
select tests.ok(not exists (select 1 from pg_class c, unnest(array['select', 'insert', 'update', 'delete', 'truncate']) v
    where relnamespace = 'public'::regnamespace and relkind = 'r' and has_table_privilege('anon', c.oid, v)), 'and no table can be reached');
select tests.ok(not exists (select 1 from pg_class where relnamespace = 'public'::regnamespace and relkind = 'r' and not relrowsecurity), 'every table is protected');
