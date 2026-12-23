-- =============================================================================
-- Migration 14: tell admins when an account is waiting for their approval.
--
-- Plain-language summary
--   * Admins get one notification (bell list + phone) when
--       - an account has filled in its profile and is ready to be checked,
--         also when it comes back after a licence or account type change;
--       - an approved doctor asks for a different grade.
--     Not at the moment of sign-up: there is nothing to check yet.
--   * It only says that something waits ("account_review") and which account,
--     never a name. No second one while the first is still unread.
--   * Once the account is dealt with, the notification counts as read for
--     every admin.
-- Run after migration 13.
-- =============================================================================

alter table public.notifications drop constraint notifications_kind_check;
alter table public.notifications add constraint notifications_kind_check check (kind in
    ('consult_request', 'consult_message', 'referral_request', 'referral_response', 'lab_request', 'account_review'));

create function public.doctors_notify_admins() returns trigger
language plpgsql security definer
set search_path = ''
as $$
declare
    v_ready_before boolean := old.verification_status = 'pending' and coalesce(trim(old.license_number), '') <> '';
    v_ready_now    boolean := new.verification_status = 'pending' and coalesce(trim(new.license_number), '') <> '';
    v_new_grade    boolean := new.verification_status = 'verified' and new.requested_grade is not null
                              and new.requested_grade is distinct from old.requested_grade;
begin
    if (v_ready_now and not v_ready_before) or v_new_grade then
        perform public.notify(a.id, 'account_review', new.id)
           from public.doctors a
          where a.role = 'admin' and a.verification_status = 'verified'
            and not exists (select 1 from public.notifications n
                             where n.recipient_id = a.id and n.kind = 'account_review'
                               and n.ref_id = new.id and n.read_at is null);
    elsif new.verification_status <> 'pending' and new.requested_grade is null
          and (old.verification_status = 'pending' or old.requested_grade is not null) then
        update public.notifications set read_at = now()
         where kind = 'account_review' and ref_id = new.id and read_at is null;
    end if;
    return new;
end;
$$;
create trigger doctors_notify_admins after update on public.doctors
    for each row execute function public.doctors_notify_admins();

revoke execute on function public.doctors_notify_admins() from public, anon, authenticated;
