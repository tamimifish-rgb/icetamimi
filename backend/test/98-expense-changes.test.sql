-- Tests for backend/98-expense-changes.sql. Run with: backend/test/run.sh backend/98-expense-changes.sql
-- Accounts (stub-schema.sql): a0… admin, 50… supervisor, d1… / d2… distributors, d3… inactive.
-- d1 leads campaigns 1 and 2 on truck one; d2 leads campaign 3 on truck two. All open.
INSERT INTO public.trips(id, truck_id, distributor_id, status) VALUES
 ('11000000-0000-0000-0000-000000000001', '71000000-0000-0000-0000-000000000000', 'd1000000-0000-0000-0000-000000000000', 'open'),
 ('11000000-0000-0000-0000-000000000002', '71000000-0000-0000-0000-000000000000', 'd1000000-0000-0000-0000-000000000000', 'open'),
 ('11000000-0000-0000-0000-000000000003', '72000000-0000-0000-0000-000000000000', 'd2000000-0000-0000-0000-000000000000', 'open');

CREATE FUNCTION t.expense(id text, trip text, truck text, by text, cat text, amount numeric, odo numeric, photo text) RETURNS text LANGUAGE sql AS $$
 SELECT format('INSERT INTO public.expenses(id, trip_id, truck_id, created_by, category, amount, odometer, odometer_photo_path) VALUES (%L, %L, %L, %L, %L, %s, %s, %L)',
   id, trip, truck, by, cat, amount, coalesce(odo::text, 'NULL'), photo)
$$;
CREATE FUNCTION t.req(id text, expense text, kind text, reason text, repl jsonb) RETURNS text LANGUAGE sql AS $$
 SELECT format('SELECT public.pureice_request_expense_change(%L::jsonb)',
   jsonb_build_object('id', id, 'expense_id', expense, 'kind', kind, 'reason', reason, 'replacement', repl)::text)
$$;
CREATE FUNCTION t.review(id text, status text, note text) RETURNS text LANGUAGE sql AS $$
 SELECT format('SELECT public.pureice_review_expense_change(%L, %L, %L)', id, status, note)
$$;

DO $$
DECLARE d1 uuid := 'd1000000-0000-0000-0000-000000000000'; d2 uuid := 'd2000000-0000-0000-0000-000000000000';
        d3 uuid := 'd3000000-0000-0000-0000-000000000000';
        sv uuid := '50000000-0000-0000-0000-000000000000'; ad uuid := 'a0000000-0000-0000-0000-000000000000';
        t1 text := '11000000-0000-0000-0000-000000000001'; t2 text := '11000000-0000-0000-0000-000000000002'; t3 text := '11000000-0000-0000-0000-000000000003';
        k1 text := '71000000-0000-0000-0000-000000000000'; k2 text := '72000000-0000-0000-0000-000000000000';
        e1 text := 'e1000000-0000-0000-0000-000000000001'; e2 text := 'e1000000-0000-0000-0000-000000000002';
        e3 text := 'e1000000-0000-0000-0000-000000000003'; e4 text := 'e1000000-0000-0000-0000-000000000004';
        e5 text := 'e1000000-0000-0000-0000-000000000005';
        r1 text := 'f1000000-0000-0000-0000-000000000001'; r2 text := 'f1000000-0000-0000-0000-000000000002';
        r3 text := 'f1000000-0000-0000-0000-000000000003'; r4 text := 'f1000000-0000-0000-0000-000000000004';
        r5 text := 'f1000000-0000-0000-0000-000000000005'; r6 text := 'f1000000-0000-0000-0000-000000000006';
        r7 text := 'f1000000-0000-0000-0000-000000000007'; r8 text := 'f1000000-0000-0000-0000-000000000008';
        meal jsonb := '{"category": "وجبات", "amount": 3500, "notes": "عشاء الفريق", "odometer": null}';
BEGIN
  -- Saving expenses works as before.
  PERFORM t.ok(d1, t.expense(e1, t1, k1, d1::text, 'وجبات', 3000, NULL, NULL), 'd1 saves a meal expense');
  PERFORM t.ok(d1, t.expense(e2, t1, k1, d1::text, 'وقود', 20000, 1000, 'd1/odo-e2.jpg'), 'd1 saves a fuel expense with reading and photo');
  PERFORM t.ok(d1, t.expense(e3, t1, k1, d1::text, 'أخرى', 500, NULL, NULL), 'd1 saves another expense');
  PERFORM t.ok(d1, t.expense(e5, t2, k1, d1::text, 'وجبات', 2000, NULL, NULL), 'd1 saves an expense in his second campaign');
  PERFORM t.ok(d2, t.expense(e4, t3, k2, d2::text, 'وجبات', 1000, NULL, NULL), 'd2 saves an expense');
  PERFORM t.refused(d1, t.expense('e1000000-0000-0000-0000-000000000009', t1, k1, d1::text, 'وقود', 100, NULL, NULL), 'fuel without a reading or photo');
  PERFORM t.ok(d1, t.expense(e1, t1, k1, d1::text, 'وجبات', 3000, NULL, NULL), 'resending a saved expense is accepted');

  -- Direct changes stay refused for everyone.
  PERFORM t.refused(sv, format('UPDATE public.expenses SET amount = 1 WHERE id = %L', e1), 'a supervisor updating an expense directly');
  PERFORM t.refused(ad, format('UPDATE public.expenses SET amount = 1 WHERE id = %L', e1), 'an admin updating an expense directly');
  PERFORM t.ok(sv, format('DELETE FROM public.expenses WHERE id = %L', e1), 'a supervisor deleting an expense directly runs');
  PERFORM t.check(EXISTS(SELECT 1 FROM public.expenses WHERE id = e1::uuid), 'but deletes nothing (no delete policy)');

  -- Requests.
  PERFORM t.check(t.visible(d1, 'SELECT public.pureice_expense_change_support() WHERE public.pureice_expense_change_support() = 1') = 1, 'support answers 1 for a distributor');
  PERFORM t.check(t.visible(d3, 'SELECT public.pureice_expense_change_support() WHERE public.pureice_expense_change_support() = 1') = 0, 'and 0 for an inactive account');
  PERFORM t.refused(d3, t.req(r1, e1, 'edit', 'خطأ', meal), 'an inactive account');
  PERFORM t.refused(d2, t.req(r1, e1, 'edit', 'خطأ', meal), 'd2 asking to change d1''s expense');
  PERFORM t.refused(d1, t.req(r1, e1, 'edit', '  ', meal), 'a request without a reason');
  PERFORM t.refused(d1, t.req(r1, e1, 'move', 'خطأ', meal), 'an unknown kind');
  PERFORM t.refused(d1, t.req(r1, e1, 'edit', 'خطأ', '{"category": "وجبات", "amount": 3000, "odometer": null}'), 'an edit that changes nothing');
  PERFORM t.refused(d1, t.req(r1, e1, 'edit', 'خطأ', '{"category": "وجبات", "amount": 0}'), 'an edit to a zero amount');
  PERFORM t.refused(d1, t.req(r1, e1, 'edit', 'خطأ', '{"category": " ", "amount": 3500}'), 'an edit without a type');
  PERFORM t.refused(d1, t.req(r1, e1, 'edit', 'خطأ', '{"category": "وجبات", "amount": "abc"}'), 'an edit with a broken amount');
  PERFORM t.ok(d1, t.req(r1, e1, 'edit', 'المبلغ خطأ', meal), 'd1 asks to correct his meal expense');
  PERFORM t.ok(d1, t.req(r1, e1, 'edit', 'المبلغ خطأ', meal), 'sending the same request again is accepted');
  PERFORM t.refused(d1, t.req(r1, e1, 'cancel', 'المبلغ خطأ', NULL), 'reusing the request id for another kind');
  PERFORM t.refused(d1, t.req(r5, e1, 'cancel', 'مكرر', NULL), 'a second waiting request for the same expense');
  PERFORM t.refused(d1, t.req(r2, e2, 'edit', 'العداد خطأ', '{"category": "وقود", "amount": 21000}'), 'a fuel edit without a reading');
  PERFORM t.ok(d1, t.req(r2, e2, 'edit', 'العداد خطأ', '{"category": "وقود", "amount": 21000, "odometer": 1200}'), 'd1 asks to correct his fuel expense');
  PERFORM t.refused(d1, t.req(r3, e3, 'edit', 'كان وقود', '{"category": "وقود", "amount": 500, "odometer": 900}'), 'turning an expense without an odometer photo into fuel');
  PERFORM t.ok(d1, t.req(r3, e3, 'cancel', 'أُدخل بالخطأ', NULL), 'd1 asks to cancel an expense');
  PERFORM t.ok(d2, t.req(r8, e4, 'cancel', 'مكرر', NULL), 'd2 asks to cancel his expense');
  PERFORM t.check(t.visible(d1, 'SELECT 1 FROM public.pureice_expense_changes') = 3, 'd1 sees his three requests');
  PERFORM t.check(t.visible(d2, 'SELECT 1 FROM public.pureice_expense_changes') = 1, 'd2 sees only his own');
  PERFORM t.check(t.visible(sv, 'SELECT 1 FROM public.pureice_expense_changes') = 4, 'the supervisor sees all four');
  PERFORM t.check(t.visible(d1, 'SELECT 1 FROM public.pureice_expense_changes WHERE status = ''pending''') = 3, 'all waiting');

  -- Reviews.
  PERFORM t.refused(d1, t.review(r1, 'approved', NULL), 'a distributor approving');
  PERFORM t.refused(sv, t.review(r1, 'rejected', ' '), 'rejecting without a reason');
  PERFORM t.refused(sv, t.review(r1, 'done', NULL), 'an unknown decision');
  PERFORM t.ok(sv, t.review(r1, 'approved', NULL), 'the supervisor approves the meal correction');
  PERFORM t.check((SELECT amount = 3500 AND notes = 'عشاء الفريق' AND category = 'وجبات' AND odometer IS NULL FROM public.expenses WHERE id = e1::uuid), 'the expense now has the corrected values');
  PERFORM t.check((SELECT status = 'approved' AND reviewed_by = sv AND (snapshot->>'amount')::numeric = 3000 FROM public.pureice_expense_changes WHERE id = r1::uuid), 'the request is approved and keeps the old values');
  PERFORM t.ok(sv, t.review(r1, 'approved', NULL), 'approving it again is accepted');
  PERFORM t.refused(sv, t.review(r1, 'rejected', 'لا'), 'rejecting it after approval');
  PERFORM t.ok(ad, t.review(r2, 'approved', NULL), 'the admin approves the fuel correction');
  PERFORM t.check((SELECT amount = 21000 AND odometer = 1200 AND odometer_photo_path = 'd1/odo-e2.jpg' FROM public.expenses WHERE id = e2::uuid), 'the fuel expense is corrected and keeps its photo');
  PERFORM t.ok(sv, t.review(r3, 'approved', NULL), 'the supervisor approves the cancel');
  PERFORM t.check(NOT EXISTS(SELECT 1 FROM public.expenses WHERE id = e3::uuid), 'the expense is gone');
  PERFORM t.refused(d1, t.req(r6, e3, 'edit', 'خطأ', meal), 'a request for a cancelled expense');
  PERFORM t.ok(d1, t.req(r4, e1, 'cancel', 'لا داعي', NULL), 'd1 asks to cancel the corrected expense');
  PERFORM t.ok(sv, t.review(r4, 'rejected', 'المصروف صحيح'), 'the supervisor rejects it with a reason');
  PERFORM t.check((SELECT status = 'rejected' AND review_note = 'المصروف صحيح' FROM public.pureice_expense_changes WHERE id = r4::uuid), 'the rejection and its reason are kept');
  PERFORM t.check(EXISTS(SELECT 1 FROM public.expenses WHERE id = e1::uuid AND amount = 3500), 'and the expense stays');
  -- Naming a request that is not waiting does not open the guard.
  PERFORM t.refused(sv, format('SELECT set_config(''pureice.expense_change'', %L, true); UPDATE public.expenses SET amount = 1 WHERE id = %L', r4, e1), 'a direct update naming a reviewed request');

  -- Closings.
  PERFORM t.ok(d1, t.req(r6, e5, 'edit', 'خطأ', '{"category": "وجبات", "amount": 2500}'), 'd1 asks to correct an expense of his second campaign');
  PERFORM t.refused(d1, format('INSERT INTO public.closings(id, trip_id, counted_cash, created_by) VALUES (%L, %L, 0, %L)', 'c1000000-0000-0000-0000-000000000002', t2, d1), 'sending that campaign''s closing while the request waits');
  PERFORM t.ok(sv, t.review(r6, 'rejected', 'لا'), 'the supervisor rejects it');
  PERFORM t.ok(d1, format('INSERT INTO public.closings(id, trip_id, counted_cash, created_by) VALUES (%L, %L, 0, %L)', 'c1000000-0000-0000-0000-000000000002', t2, d1), 'then the closing is sent');
  PERFORM t.refused(d1, t.req(r7, e5, 'cancel', 'خطأ', NULL), 'a request once the closing is sent');
  UPDATE public.trips SET status = 'closed' WHERE id = t3::uuid;
  PERFORM t.refused(sv, t.review(r8, 'approved', NULL), 'approving a request of a closed campaign');
  PERFORM t.check(EXISTS(SELECT 1 FROM public.expenses WHERE id = e4::uuid), 'its expense stays');
  PERFORM t.ok(sv, t.review(r8, 'rejected', 'الحملة مغلقة'), 'it can still be rejected');
END $$;
