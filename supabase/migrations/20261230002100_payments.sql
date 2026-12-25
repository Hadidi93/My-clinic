-- =============================================================================
-- Migration 21: fees and payments.
--
-- Plain-language summary
--   * Each line belongs to ONE doctor: what a visit cost, the discount, what was
--     paid and how. Amounts are whole pounds. No other doctor sees it, not even
--     one who treats the same patient.
--   * Nothing is ever changed or deleted. A mistake is corrected by a new line
--     that replaces the old one, or the line is cancelled; the old one stays
--     visible. Everything is in the activity log, without amounts.
--   * A secretary the doctor accepted can record payments, see TODAY's list and
--     what a patient owes. They can't see other days, monthly income or the price
--     list, and can correct only today's lines that the doctor didn't write.
--   * Unless the doctor allows it, a secretary can't change a usual price or
--     give a discount.
--   * The day is the day in Egypt, decided here and not by the phone.
--   * The app can't touch these tables, only call the functions below.
-- Run after migration 20.
-- =============================================================================

create table public.fee_settings (
    doctor_id           uuid primary key references public.doctors (id) on delete cascade,
    prices              jsonb not null default '{}'::jsonb,
    secretary_discounts boolean not null default false,
    updated_at          timestamptz not null default now()
);

-- A doctor's own prices for one patient, instead of the usual ones.
create table public.patient_fees (
    doctor_id  uuid not null references public.doctors (id) on delete cascade,
    patient_id uuid not null references public.patients (id) on delete cascade,
    prices     jsonb not null default '{}'::jsonb,
    updated_at timestamptz not null default now(),
    primary key (doctor_id, patient_id)
);

create table public.payments (
    id             uuid primary key,
    doctor_id      uuid not null references public.doctors (id) on delete cascade,
    patient_id     uuid not null references public.patients (id) on delete cascade,
    appointment_id uuid references public.appointments (id) on delete set null,
    paid_on        date not null,
    -- 'balance': paying what was owed from before
    kind           text not null check (kind in ('new', 'follow_up', 'procedure', 'other', 'balance')),
    price          int not null check (price between 0 and 10000000),
    discount       int not null default 0 check (discount between 0 and price),
    paid           int not null check (paid between 0 and 10000000),
    method         text check (method in ('cash', 'card', 'instapay', 'wallet')),
    replaces_id    uuid references public.payments (id),
    created_by     uuid not null references public.doctors (id),
    created_at     timestamptz not null default now(),
    voided_at      timestamptz,
    voided_by      uuid references public.doctors (id),
    void_reason    text check (char_length(void_reason) <= 300),
    check (price > 0 or paid > 0),
    check (kind <> 'balance' or (price = 0 and paid > 0)),
    check ((paid > 0) = (method is not null))
);
create index payments_day_idx on public.payments (doctor_id, paid_on);
create index payments_patient_idx on public.payments (doctor_id, patient_id);
create unique index payments_replaced_once on public.payments (replaces_id) where replaces_id is not null;

alter table public.fee_settings enable row level security; -- no policies: only through the functions below
alter table public.patient_fees enable row level security;
alter table public.payments enable row level security;
revoke all on public.fee_settings, public.patient_fees, public.payments from anon, authenticated;
create trigger fee_settings_audit after insert or update on public.fee_settings
    for each row execute function public.audit_row_change();
create trigger patient_fees_audit after insert or update on public.patient_fees
    for each row execute function public.audit_row_change();
create trigger payments_audit after insert or update on public.payments
    for each row execute function public.audit_row_change();

-- "Delete my profile" also erases the doctor's income and prices: nobody else may ever read them.
create function public.doctors_erase_payments() returns trigger
language plpgsql security definer
set search_path = ''
as $$
begin
    delete from public.payments where doctor_id = new.id;
    delete from public.patient_fees where doctor_id = new.id;
    delete from public.fee_settings where doctor_id = new.id;
    return new;
end;
$$;
create trigger doctors_erase_payments after update of deleted_at on public.doctors
    for each row when (new.deleted_at is not null and old.deleted_at is null)
    execute function public.doctors_erase_payments();

-- -----------------------------------------------------------------------------
-- Internal checks (not callable from the app)
-- -----------------------------------------------------------------------------
create function public.clinic_today() returns date
language sql stable
set search_path = ''
as $$ select (now() at time zone 'Africa/Cairo')::date $$;

-- True for the doctor, false for their accepted secretary; anyone else is stopped.
create function public.fee_role_is_doctor(p_doctor_id uuid) returns boolean
language plpgsql stable security definer
set search_path = ''
as $$
begin
    if auth.uid() = p_doctor_id and public.is_verified_doctor(p_doctor_id) then
        return true;
    end if;
    perform public.require_secretary_of(p_doctor_id);
    return false;
end;
$$;

-- Prices are {"new": 300, ...}: known visit kinds, whole pounds.
create function public.check_prices(p_prices jsonb) returns void
language plpgsql immutable
set search_path = ''
as $$
begin
    if p_prices is null or jsonb_typeof(p_prices) <> 'object' then
        raise exception 'Prices have the wrong shape' using errcode = '22023';
    end if;
    if exists (select 1 from jsonb_each(p_prices) e
                where e.key not in ('new', 'follow_up', 'procedure', 'other')
                   or jsonb_typeof(e.value) <> 'number' or e.value::text !~ '^[0-9]{1,8}$'
                   or (e.value::text)::int > 10000000) then
        raise exception 'Prices must be whole pounds' using errcode = '22023';
    end if;
end;
$$;

create function public.fee_prices(p_doctor_id uuid, p_patient_id uuid) returns jsonb
language sql stable security definer
set search_path = ''
as $$
    select coalesce((select prices from public.fee_settings where doctor_id = p_doctor_id), '{}'::jsonb)
        || coalesce((select prices from public.patient_fees where doctor_id = p_doctor_id and patient_id = p_patient_id), '{}'::jsonb);
$$;

create function public.fee_owed(p_doctor_id uuid, p_patient_id uuid) returns bigint
language sql stable security definer
set search_path = ''
as $$
    select coalesce(sum(price - discount - paid), 0) from public.payments
     where doctor_id = p_doctor_id and patient_id = p_patient_id and voided_at is null;
$$;

create function public.payment_json(x public.payments) returns jsonb
language sql stable security definer
set search_path = ''
as $$
    select jsonb_build_object(
        'id', x.id, 'patient_id', x.patient_id, 'patient_name', p.full_name, 'appointment_id', x.appointment_id,
        'paid_on', x.paid_on, 'kind', x.kind, 'price', x.price, 'discount', x.discount, 'paid', x.paid, 'method', x.method,
        'replaces_id', x.replaces_id, 'created_at', x.created_at, 'by_doctor', x.created_by = x.doctor_id,
        'recorded_by', d.full_name, 'voided_at', x.voided_at, 'void_reason', x.void_reason)
      from public.patients p, public.doctors d
     where p.id = x.patient_id and d.id = x.created_by;
$$;

-- May new lines be written for this patient? The doctor also may for someone they
-- charged before (to settle what is owed after a transfer).
create function public.require_fee_patient(p_doctor_id uuid, p_patient_id uuid, p_is_doctor boolean) returns void
language plpgsql stable security definer
set search_path = ''
as $$
begin
    if p_is_doctor and exists (select 1 from public.payments where doctor_id = p_doctor_id and patient_id = p_patient_id) then
        return;
    end if;
    if not public.doctor_manages_patient(p_doctor_id, p_patient_id)
       or not (p_is_doctor
               or exists (select 1 from public.patients where id = p_patient_id and owner_id = p_doctor_id)
               or exists (select 1 from public.appointments where patient_id = p_patient_id and doctor_id = p_doctor_id)) then
        raise exception 'This is not a patient of this doctor' using errcode = '42501';
    end if;
end;
$$;

-- Marks a line as cancelled, if this person may.
create function public.void_payment(p_doctor_id uuid, p_id uuid, p_reason text, p_is_doctor boolean) returns public.payments
language plpgsql security definer
set search_path = ''
as $$
declare
    v public.payments;
begin
    select * into v from public.payments where id = p_id and doctor_id = p_doctor_id for update;
    if not found or v.voided_at is not null then
        raise exception 'This payment was already corrected' using errcode = '42501';
    end if;
    if not p_is_doctor and (v.paid_on <> public.clinic_today() or v.created_by = p_doctor_id) then
        raise exception 'Only the doctor can correct this payment' using errcode = '42501';
    end if;
    update public.payments set voided_at = now(), voided_by = auth.uid(), void_reason = nullif(trim(p_reason), '') where id = p_id;
    return v;
end;
$$;

-- -----------------------------------------------------------------------------
-- For the app
-- -----------------------------------------------------------------------------
-- What is needed to record a payment for a patient. The doctor also gets the
-- whole history; a secretary only today's lines.
create function public.fee_patient(p_doctor_id uuid, p_patient_id uuid) returns jsonb
language plpgsql stable security definer
set search_path = ''
as $$
declare
    v_doctor boolean := public.fee_role_is_doctor(p_doctor_id);
begin
    perform public.require_fee_patient(p_doctor_id, p_patient_id, v_doctor);
    return jsonb_build_object(
        'patient_name', (select full_name from public.patients where id = p_patient_id),
        'today', public.clinic_today(),
        'prices', public.fee_prices(p_doctor_id, p_patient_id),
        'special_prices', case when v_doctor then coalesce((select prices from public.patient_fees
                              where doctor_id = p_doctor_id and patient_id = p_patient_id), '{}'::jsonb) else '{}'::jsonb end,
        'free_prices', v_doctor or coalesce((select secretary_discounts from public.fee_settings where doctor_id = p_doctor_id), false),
        'owed', public.fee_owed(p_doctor_id, p_patient_id),
        'entries', coalesce((select jsonb_agg(public.payment_json(x) order by x.paid_on desc, x.created_at desc)
                               from public.payments x
                              where x.doctor_id = p_doctor_id and x.patient_id = p_patient_id
                                and (v_doctor or x.paid_on = public.clinic_today())), '[]'::jsonb));
end;
$$;

-- Records a payment, or a corrected one in place of [p_replaces_id] (which keeps
-- its day). The app chooses the id, so trying again can't record it twice.
create function public.fee_record(
    p_doctor_id uuid, p_id uuid, p_patient_id uuid, p_kind text, p_price int, p_discount int, p_paid int, p_method text,
    p_appointment_id uuid default null, p_replaces_id uuid default null, p_reason text default null
) returns void
language plpgsql security definer
set search_path = ''
as $$
declare
    v_doctor boolean := public.fee_role_is_doctor(p_doctor_id);
    v_old    public.payments;
    v_free   boolean;
    v_usual  int;
begin
    if exists (select 1 from public.payments where id = p_id) then
        if not exists (select 1 from public.payments
                        where id = p_id and doctor_id = p_doctor_id and patient_id = p_patient_id and created_by = auth.uid()
                          and (kind, price, discount, paid) = (p_kind, p_price, p_discount, p_paid) and method is not distinct from p_method) then
            raise exception 'This payment was already recorded' using errcode = '42501';
        end if;
        return;
    end if;
    perform public.require_fee_patient(p_doctor_id, p_patient_id, v_doctor);
    if p_appointment_id is not null and not exists (select 1 from public.appointments
            where id = p_appointment_id and doctor_id = p_doctor_id and patient_id = p_patient_id) then
        raise exception 'This is not a visit of this patient' using errcode = '42501';
    end if;
    if p_replaces_id is not null then
        v_old := public.void_payment(p_doctor_id, p_replaces_id, p_reason, v_doctor);
        if v_old.patient_id <> p_patient_id then
            raise exception 'A correction stays with the same patient' using errcode = '42501';
        end if;
    end if;
    if not v_doctor and p_kind <> 'balance' then
        v_free := coalesce((select secretary_discounts from public.fee_settings where doctor_id = p_doctor_id), false);
        v_usual := (public.fee_prices(p_doctor_id, p_patient_id) ->> p_kind)::int;
        -- What was already on the line being corrected may stay.
        if not v_free
           and not (v_old.id is not null and v_old.kind = p_kind and v_old.price = p_price and v_old.discount = p_discount)
           and (p_discount <> 0 or p_price <> coalesce(v_usual, p_price)) then
            raise exception 'Only the doctor can change the price or give a discount' using errcode = '42501';
        end if;
    end if;
    insert into public.payments (id, doctor_id, patient_id, appointment_id, paid_on, kind, price, discount, paid, method, replaces_id, created_by)
    values (p_id, p_doctor_id, p_patient_id, p_appointment_id, coalesce(v_old.paid_on, public.clinic_today()),
            p_kind, p_price, p_discount, p_paid, p_method, p_replaces_id, auth.uid());
end;
$$;

create function public.fee_void(p_doctor_id uuid, p_id uuid, p_reason text) returns void
language plpgsql security definer
set search_path = ''
as $$
begin
    perform public.void_payment(p_doctor_id, p_id, p_reason, public.fee_role_is_doctor(p_doctor_id));
end;
$$;

-- The lines of some days. A secretary always gets today, whatever was asked.
create function public.fee_entries(p_doctor_id uuid, p_from date default null, p_to date default null) returns jsonb
language plpgsql stable security definer
set search_path = ''
as $$
declare
    v_doctor boolean := public.fee_role_is_doctor(p_doctor_id);
    v_from   date := case when v_doctor then coalesce(p_from, public.clinic_today()) else public.clinic_today() end;
    v_to     date := case when v_doctor then coalesce(p_to, v_from) else public.clinic_today() end;
begin
    if v_to < v_from or v_to - v_from > 366 then
        raise exception 'Ask for at most a year' using errcode = '22023';
    end if;
    return (select coalesce(jsonb_agg(public.payment_json(x) order by x.paid_on, x.created_at), '[]'::jsonb)
              from public.payments x where x.doctor_id = p_doctor_id and x.paid_on between v_from and v_to);
end;
$$;

-- Everyone who owes this doctor money, or paid too much. Only for the doctor.
create function public.my_fee_balances() returns jsonb
language sql stable security definer
set search_path = ''
as $$
    select coalesce(jsonb_agg(jsonb_build_object('patient_id', b.patient_id, 'patient_name', p.full_name, 'owed', b.owed)
                              order by b.owed desc, p.full_name), '[]'::jsonb)
      from (select patient_id, sum(price - discount - paid) as owed from public.payments
             where doctor_id = auth.uid() and voided_at is null
             group by patient_id having sum(price - discount - paid) <> 0) b
      join public.patients p on p.id = b.patient_id
     where public.is_verified_doctor();
$$;

create function public.my_fee_settings() returns jsonb
language sql stable security definer
set search_path = ''
as $$
    select coalesce((select jsonb_build_object('prices', prices, 'secretary_discounts', secretary_discounts)
                       from public.fee_settings where doctor_id = auth.uid()), '{}'::jsonb);
$$;

create function public.save_fee_settings(p_prices jsonb, p_secretary_discounts boolean) returns void
language plpgsql security definer
set search_path = ''
as $$
begin
    if not public.is_verified_doctor() then
        raise exception 'Only approved doctors have prices' using errcode = '42501';
    end if;
    perform public.check_prices(p_prices);
    insert into public.fee_settings (doctor_id, prices, secretary_discounts)
    values (auth.uid(), p_prices, coalesce(p_secretary_discounts, false))
    on conflict (doctor_id) do update
        set prices = excluded.prices, secretary_discounts = excluded.secretary_discounts, updated_at = now();
end;
$$;

create function public.save_patient_prices(p_patient_id uuid, p_prices jsonb) returns void
language plpgsql security definer
set search_path = ''
as $$
begin
    if not public.is_verified_doctor() then
        raise exception 'Only approved doctors have prices' using errcode = '42501';
    end if;
    perform public.require_fee_patient(auth.uid(), p_patient_id, true);
    perform public.check_prices(p_prices);
    insert into public.patient_fees (doctor_id, patient_id, prices) values (auth.uid(), p_patient_id, p_prices)
    on conflict (doctor_id, patient_id) do update set prices = excluded.prices, updated_at = now();
end;
$$;

-- The heading and logo for a receipt; never the signature.
create function public.fee_letterhead(p_doctor_id uuid) returns jsonb
language plpgsql stable security definer
set search_path = ''
as $$
begin
    perform public.fee_role_is_doctor(p_doctor_id);
    return jsonb_build_object(
        'doctor_name', (select full_name from public.doctors where id = p_doctor_id),
        'letterhead', coalesce((select letterhead from public.prescription_setup where doctor_id = p_doctor_id), '{}'::jsonb),
        'logo_photo', (select logo_photo from public.prescription_setup where doctor_id = p_doctor_id));
end;
$$;

-- Written to the activity log before a spreadsheet is made.
create function public.log_fee_export(p_from date, p_to date) returns void
language plpgsql security definer
set search_path = ''
as $$
begin
    if not public.is_verified_doctor() or p_from is null or p_to is null then
        raise exception 'Only approved doctors can export' using errcode = '42501';
    end if;
    perform public.write_audit('export', 'payments', null, null, jsonb_build_object('format', 'csv', 'from', p_from, 'to', p_to));
end;
$$;

-- -----------------------------------------------------------------------------
-- Who may call what
-- -----------------------------------------------------------------------------
revoke execute on function
    public.doctors_erase_payments(), public.clinic_today(), public.fee_role_is_doctor(uuid), public.check_prices(jsonb),
    public.fee_prices(uuid, uuid), public.fee_owed(uuid, uuid), public.payment_json(public.payments),
    public.require_fee_patient(uuid, uuid, boolean), public.void_payment(uuid, uuid, text, boolean)
    from public, anon, authenticated;
revoke execute on function
    public.fee_patient(uuid, uuid), public.fee_record(uuid, uuid, uuid, text, int, int, int, text, uuid, uuid, text),
    public.fee_void(uuid, uuid, text), public.fee_entries(uuid, date, date), public.my_fee_balances(), public.my_fee_settings(),
    public.save_fee_settings(jsonb, boolean), public.save_patient_prices(uuid, jsonb), public.fee_letterhead(uuid),
    public.log_fee_export(date, date)
    from public, anon;
grant execute on function
    public.fee_patient(uuid, uuid), public.fee_record(uuid, uuid, uuid, text, int, int, int, text, uuid, uuid, text),
    public.fee_void(uuid, uuid, text), public.fee_entries(uuid, date, date), public.my_fee_balances(), public.my_fee_settings(),
    public.save_fee_settings(jsonb, boolean), public.save_patient_prices(uuid, jsonb), public.fee_letterhead(uuid),
    public.log_fee_export(date, date)
    to authenticated;
