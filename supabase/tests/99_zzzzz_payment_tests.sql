-- =============================================================================
-- Tests for migration 21: fees and payments. Demo data only.
-- =============================================================================
\set ON_ERROR_STOP 1
\set QUIET 1
\set doc '''a0000000-0000-0000-0000-0000000021e1'''
\set sec '''a0000000-0000-0000-0000-0000000021e2'''
\set oth '''a0000000-0000-0000-0000-0000000021e3'''
\set pat '''b0000000-0000-0000-0000-0000000021e1'''
\set pat2 '''b0000000-0000-0000-0000-0000000021e2'''
insert into auth.users (id, email, raw_user_meta_data) values
    (:doc, 'fdoc@example.test', '{"full_name": "Dr Demo Fees"}'),
    (:sec, 'fsec@example.test', '{"full_name": "Demo Fees Secretary"}'),
    (:oth, 'foth@example.test', '{"full_name": "Dr Demo Other"}');
update public.doctors set verification_status = 'verified', specialty = 'Surgery', hospital = 'Demo',
       license_number = 'DEMO-FE-' || right(id::text, 1), phone = '+201000000000' where id in (:doc, :oth);
update public.doctors set account_type = 'secretary' where id = :sec;

-- short names for the calls below
create function tests.pay(p_n int, p_kind text, p_price int, p_discount int, p_paid int, p_replaces int default null, p_patient int default 1)
returns void language sql security invoker as $$
    select public.fee_record('a0000000-0000-0000-0000-0000000021e1', ('e0000000-0000-0000-0000-' || lpad(p_n::text, 12, '0'))::uuid,
        ('b0000000-0000-0000-0000-0000000021e' || p_patient)::uuid, p_kind, p_price, p_discount, p_paid,
        case when p_paid > 0 then 'cash' end, null, ('e0000000-0000-0000-0000-' || lpad(p_replaces::text, 12, '0'))::uuid, 'Demo reason') $$;
create function tests.owed() returns bigint language sql security invoker as $$
    select (public.fee_patient('a0000000-0000-0000-0000-0000000021e1', 'b0000000-0000-0000-0000-0000000021e1') ->> 'owed')::bigint $$;

set role authenticated;
set request.jwt.claim.sub = :doc;
insert into public.patients (id, full_name) values (:pat, 'Demo Patient Fees');
select public.save_fee_settings('{"new": 300, "follow_up": 0}', false);
select tests.fails($$select public.save_fee_settings('{"new": -5}', false)$$, '22023', 'a price cannot be negative');
select tests.fails($$select public.save_fee_settings('{"new": 1.5}', false)$$, '22023', 'or have fractions');
select tests.fails($$select public.save_fee_settings('{"secret": 5}', false)$$, '22023', 'or be of an unknown kind');
select tests.fails($$select * from public.payments$$, '42501', 'the table itself is closed');
select tests.pay(1, 'new', 300, 50, 100);
select tests.pay(1, 'new', 300, 50, 100);
select tests.ok(jsonb_array_length(public.fee_entries(:doc)) = 1, 'trying again does not record it twice');
select tests.fails($$select tests.pay(1, 'new', 300, 50, 250)$$, '42501', 'and trying again with other amounts is not silently ignored');
select tests.ok(tests.owed() = 150, 'price - discount - paid is owed');
select tests.fails($$select tests.pay(2, 'new', 100, 101, 0)$$, '23514', 'a discount cannot exceed the price');
select tests.fails($$select tests.pay(2, 'balance', 100, 0, 100)$$, '23514', 'paying what is owed has no price');
select tests.pay(2, 'balance', 0, 0, 150);
select tests.ok(tests.owed() = 0, 'paying it settles the account');
select public.save_patient_prices(:pat, '{"new": 200}');
select tests.ok(public.fee_patient(:doc, :pat) -> 'prices' = '{"new": 200, "follow_up": 0}', 'a patient''s own price replaces the usual one');

-- another doctor, even one who also treats the patient, sees nothing
set request.jwt.claim.sub = :oth;
select tests.fails($$select public.fee_entries('a0000000-0000-0000-0000-0000000021e1')$$, '42501', 'another doctor cannot read payments');
select tests.fails($$select tests.pay(3, 'new', 300, 0, 300)$$, '42501', 'or record them');
select tests.fails($$select public.fee_patient('a0000000-0000-0000-0000-0000000021e3', 'b0000000-0000-0000-0000-0000000021e1')$$, '42501', 'or charge a stranger''s patient');
insert into public.patients (id, full_name) values (:pat2, 'Demo Other Patient');
select tests.ok(public.my_fee_balances() = '[]' and public.my_fee_settings() = '{}', 'they only have their own lists');

-- the secretary
set request.jwt.claim.sub = :sec;
select tests.fails($$select public.fee_entries('a0000000-0000-0000-0000-0000000021e1')$$, '42501', 'a secretary who was not accepted sees nothing');
select public.secretary_request_doctor(:doc) as link \gset
set request.jwt.claim.sub = :doc;
select public.respond_secretary(:'link', true);
set request.jwt.claim.sub = :sec;
select tests.fails($$select public.save_fee_settings('{"new": 1}', true)$$, '42501', 'a secretary cannot set prices');
select tests.ok(public.my_fee_settings() = '{}' and public.my_fee_balances() = '[]', 'or read the price list and balances');
select tests.fails($$select tests.pay(3, 'new', 300, 0, 300)$$, '42501', 'or use another price than this patient''s');
select tests.fails($$select tests.pay(3, 'new', 200, 10, 190)$$, '42501', 'or give a discount');
select tests.fails($$select tests.pay(3, 'other', 100, 0, 100, null, 2)$$, '42501', 'or charge a patient of another doctor');
select tests.pay(3, 'new', 200, 0, 50);
select tests.pay(4, 'procedure', 700, 0, 700);
select tests.ok(tests.owed() = 150, 'but records payments, and types a price where none is set');
select tests.fails($$select tests.pay(5, 'new', 200, 0, 0, 1)$$, '42501', 'the doctor''s own line is not theirs to correct');
select tests.pay(5, 'new', 200, 0, 200, 3);
select tests.ok(tests.owed() = 0, 'a correction counts instead of the old line');
select tests.ok((select count(*) from jsonb_array_elements(public.fee_entries(:doc)) e where e ->> 'voided_at' is not null) = 1, 'which stays visible');
select tests.fails($$select tests.pay(6, 'new', 200, 0, 0, 3)$$, '42501', 'and cannot be corrected twice');
select tests.ok(public.fee_letterhead(:doc) ?& array['doctor_name', 'letterhead'] and not public.fee_letterhead(:doc) ? 'signature_photo', 'the receipt heading has no signature');
select tests.fails($$select public.log_fee_export('2030-01-01', '2030-01-31')$$, '42501', 'no spreadsheet for a secretary');

-- the next day
reset role;
update public.payments set paid_on = paid_on - 1 where id::text like '%05';
set role authenticated;
select tests.ok(public.fee_entries(:doc, current_date - 30, current_date + 1)::text not like '%000000000005%', 'a secretary gets today only, whatever they ask');
select tests.ok(public.fee_patient(:doc, :pat)::text not like '%000000000005%', 'also for one patient');
select tests.fails($$select tests.pay(6, 'new', 200, 0, 0, 5)$$, '42501', 'yesterday''s line is closed for them');
select tests.fails($$select public.fee_void('a0000000-0000-0000-0000-0000000021e1', 'e0000000-0000-0000-0000-000000000005', 'x')$$, '42501', 'and cannot be cancelled');
set request.jwt.claim.sub = :doc;
select tests.pay(6, 'new', 200, 0, 120, 5);
select tests.ok((select (e ->> 'paid_on')::date < current_date + 1 and e ->> 'paid_on' <> (public.fee_patient(:doc, :pat) ->> 'today')
                   from jsonb_array_elements(public.fee_patient(:doc, :pat) -> 'entries') e where e ->> 'id' like '%06'), 'the doctor can, and it keeps its day');
select tests.ok(public.my_fee_balances() -> 0 ->> 'owed' = '80', 'the doctor sees who owes what');
select public.fee_void(:doc, 'e0000000-0000-0000-0000-000000000004', 'Demo');
select tests.ok(tests.owed() = 80, 'a cancelled line no longer counts');
select public.save_fee_settings('{"new": 300}', true);
select public.log_fee_export('2030-01-01', '2030-01-31');
set request.jwt.claim.sub = :sec;
select tests.pay(7, 'new', 200, 50, 150);
select tests.ok(true, 'with the doctor''s permission a secretary gives discounts');
set request.jwt.claim.sub = :doc;
select public.end_secretary(:'link');
set request.jwt.claim.sub = :sec;
select tests.fails($$select public.fee_entries('a0000000-0000-0000-0000-0000000021e1')$$, '42501', 'access ends with the secretary''s work');

reset role;
select tests.ok((select count(*) from public.audit_log where table_name = 'payments' and patient_id = :pat) >= 9, 'everything is in the activity log');
select tests.ok(not exists (select 1 from public.audit_log where table_name in ('payments', 'fee_settings', 'patient_fees') and details::text ~ '[^0-9-](200|300|700)[^0-9-]'), 'without amounts');
update public.doctors set deleted_at = now() where id = :doc;
select tests.ok(not exists (select 1 from public.payments where doctor_id = :doc) and not exists (select 1 from public.fee_settings where doctor_id = :doc), 'deleting the profile erases them');
drop function tests.pay(int, text, int, int, int, int, int), tests.owed();
\echo 'TESTS PASSED: payments'
