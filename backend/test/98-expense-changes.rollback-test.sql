-- After backend/98-expense-changes-rollback.sql: the live finance_guard_field again, no request objects.
DO $$
BEGIN
  PERFORM t.check((SELECT md5(prosrc) FROM pg_proc WHERE proname = 'finance_guard_field') = (SELECT v FROM t.original98), 'finance_guard_field has its live body again');
  PERFORM t.check((SELECT md5(prosrc) FROM pg_proc WHERE proname = 'finance_guard_field') = '502dde3f95ce5a416e7524d18b44a855', 'the live md5');
  PERFORM t.check(to_regclass('public.pureice_expense_changes') IS NULL, 'the requests table is gone');
  PERFORM t.check(NOT EXISTS(SELECT 1 FROM pg_proc WHERE proname LIKE 'pureice_%expense_change%'), 'and its functions');
  PERFORM t.check(NOT EXISTS(SELECT 1 FROM pg_trigger WHERE tgname = 'pureice_closing_pending_expense_changes'), 'and the closing trigger');
  PERFORM t.check(EXISTS(SELECT 1 FROM public.expenses WHERE id = 'e1000000-0000-0000-0000-000000000001' AND amount = 3500), 'corrected expenses stay corrected');
  PERFORM t.refused('50000000-0000-0000-0000-000000000000', 'UPDATE public.expenses SET amount = 1 WHERE id = ''e1000000-0000-0000-0000-000000000001''', 'direct updates are still refused');
  PERFORM t.ok('d1000000-0000-0000-0000-000000000000', 'INSERT INTO public.expenses(id, trip_id, truck_id, created_by, category, amount) VALUES (''e1000000-0000-0000-0000-000000000008'', ''11000000-0000-0000-0000-000000000001'', ''71000000-0000-0000-0000-000000000000'', ''d1000000-0000-0000-0000-000000000000'', ''وجبات'', 100)', 'expenses are still saved');
END $$;
