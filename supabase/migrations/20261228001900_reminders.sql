-- =============================================================================
-- Migration 19: appointment reminders and booking alerts.
--
-- Plain-language summary
--   * Each doctor can keep their own wording for the WhatsApp reminder. The
--     app only prepares the message: nothing is sent from this database.
--   * An appointment remembers when its reminder was opened in WhatsApp.
--     Giving it a new time forgets that, so it can be reminded again.
--   * When a secretary books, moves or cancels a visit, the doctor gets one
--     notification ("your appointments have changed"), without names. More
--     changes within 15 minutes don't add another while it is unread. Each
--     doctor can switch this off.
-- Run after migration 18.
-- =============================================================================

alter table public.doctors
    add column reminder jsonb not null default '{}'::jsonb
        check (jsonb_typeof(reminder) = 'object' and char_length(reminder::text) <= 3000),
    add column booking_alerts boolean not null default true;
grant update (reminder, booking_alerts) on public.doctors to authenticated;

-- "Delete my profile" also erases the wording (it holds the doctor's name).
create function public.doctors_erase_reminder() returns trigger
language plpgsql
set search_path = ''
as $$
begin
    new.reminder := '{}'::jsonb;
    return new;
end;
$$;
create trigger doctors_erase_reminder before update on public.doctors
    for each row when (new.deleted_at is not null and old.deleted_at is null)
    execute function public.doctors_erase_reminder();

alter table public.appointments add column reminded_at timestamptz;

create or replace function public.appointments_guard() returns trigger
language plpgsql security definer
set search_path = ''
as $$
begin
    if new.id <> old.id or new.patient_id <> old.patient_id or new.doctor_id <> old.doctor_id or new.created_by <> old.created_by then
        raise exception 'The patient, doctor and author of an appointment cannot be changed' using errcode = '42501';
    end if;
    -- The old reminder gave the old time.
    if new.starts_at <> old.starts_at then
        new.reminded_at := null;
    end if;
    return new;
end;
$$;

alter table public.notifications drop constraint notifications_kind_check;
alter table public.notifications add constraint notifications_kind_check check (kind in
    ('consult_request', 'consult_message', 'referral_request', 'referral_response', 'lab_request', 'account_review',
     'secretary_request', 'secretary_response', 'appointments_changed'));

create function public.appointments_notify() returns trigger
language plpgsql security definer
set search_path = ''
as $$
begin
    if auth.uid() is null or auth.uid() = new.doctor_id then
        return new;
    end if;
    if tg_op = 'UPDATE' and new.starts_at = old.starts_at
       and not (new.status <> old.status and 'cancelled' in (new.status, old.status)) then
        return new;
    end if;
    if not (select booking_alerts from public.doctors where id = new.doctor_id)
       or exists (select 1 from public.notifications
                   where recipient_id = new.doctor_id and kind = 'appointments_changed'
                     and read_at is null and created_at > now() - interval '15 minutes') then
        return new;
    end if;
    -- One line in the list is enough: the new one replaces an older unread one.
    update public.notifications set read_at = now()
     where recipient_id = new.doctor_id and kind = 'appointments_changed' and read_at is null;
    perform public.notify(new.doctor_id, 'appointments_changed', new.id);
    return new;
end;
$$;
create trigger appointments_notify after insert or update on public.appointments
    for each row execute function public.appointments_notify();

-- For the secretary: the doctor's wording, and which visits were reminded (otherwise unchanged).
create or replace function public.my_secretary_links() returns jsonb
language sql stable security definer
set search_path = ''
as $$
    select coalesce(jsonb_agg(jsonb_build_object(
               'id', l.id, 'status', l.status, 'created_at', l.created_at,
               'doctor', jsonb_build_object('id', d.id, 'full_name', d.full_name, 'specialty', d.specialty,
                                            'hospital', d.hospital, 'grade', d.grade),
               'appointment_minutes', d.appointment_minutes,
               'reminder', case when l.status = 'accepted' then d.reminder else '{}'::jsonb end,
               'doctor_active', public.is_verified_doctor(d.id),
               'secretary_name', s.full_name, 'secretary_phone', s.phone, 'secretary_email', s.email)
               order by l.created_at), '[]'::jsonb)
      from public.secretary_links l
      join public.doctors d on d.id = l.doctor_id
      join public.doctors s on s.id = l.secretary_id
     where auth.uid() in (l.doctor_id, l.secretary_id) and l.status in ('pending', 'accepted');
$$;

create or replace function public.secretary_diary(p_doctor_id uuid, p_from timestamptz, p_to timestamptz) returns jsonb
language plpgsql stable security definer
set search_path = ''
as $$
begin
    perform public.require_secretary_of(p_doctor_id);
    if p_from is null or p_to is null or p_to <= p_from or p_to - p_from > interval '8 days' then
        raise exception 'Ask for at most a week' using errcode = '22023';
    end if;
    return (
        select coalesce(jsonb_agg(jsonb_build_object(
                   'id', a.id, 'patient_id', a.patient_id, 'doctor_id', a.doctor_id, 'starts_at', a.starts_at,
                   'duration_minutes', a.duration_minutes, 'visit_type', a.visit_type, 'status', a.status,
                   'reminded_at', a.reminded_at,
                   'patient', public.secretary_patient_json(p, p_doctor_id)) order by a.starts_at, a.id), '[]'::jsonb)
          from public.appointments a
          join public.patients p on p.id = a.patient_id
         where a.doctor_id = p_doctor_id and a.starts_at >= p_from and a.starts_at < p_to
           and public.doctor_manages_patient(p_doctor_id, a.patient_id));
end;
$$;

create function public.secretary_mark_reminded(p_doctor_id uuid, p_id uuid) returns void
language plpgsql security definer
set search_path = ''
as $$
begin
    perform public.require_secretary_of(p_doctor_id);
    update public.appointments set reminded_at = now()
     where id = p_id and doctor_id = p_doctor_id and public.doctor_manages_patient(p_doctor_id, patient_id);
    if not found then
        raise exception 'Appointment not found' using errcode = '42501';
    end if;
end;
$$;

revoke execute on function public.doctors_erase_reminder(), public.appointments_notify() from public, anon, authenticated;
revoke execute on function public.secretary_mark_reminded(uuid, uuid) from public, anon;
grant execute on function public.secretary_mark_reminded(uuid, uuid) to authenticated;
