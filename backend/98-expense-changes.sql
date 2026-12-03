-- Tamimi Ice (live Supabase project) — change requests for expenses. Used by the native Android app.
-- Run once, as a single script.
--
-- A saved expense could never be corrected: finance_guard_field refuses every UPDATE and DELETE of
-- field records. Now, as for invoices, the distributor asks to edit an expense (type, amount, notes,
-- odometer reading) or to cancel it, with a reason, and a supervisor or manager approves or rejects.
-- Only while the campaign is open and its closing has not been sent; a waiting request blocks
-- sending the closing. Photos are never changed: a wrong photo means cancel and enter it again.
--
-- CHANGES EXISTING FUNCTION finance_guard_field: an UPDATE or DELETE of `expenses` is let through
-- only inside pureice_review_expense_change, for the pending request it is approving (it names the
-- request in the transaction-local setting pureice.expense_change). Everything else is the live body
-- (md5 502dde3f95ce5a416e7524d18b44a855 on 2026-12-03).
-- Undo: backend/98-expense-changes-rollback.sql. Tests: backend/test/run.sh backend/98-expense-changes.sql
BEGIN;

CREATE TABLE public.pureice_expense_changes (
 id uuid PRIMARY KEY,
 expense_id uuid NOT NULL,
 trip_id uuid NOT NULL REFERENCES public.trips(id),
 kind text NOT NULL CHECK (kind IN ('edit', 'cancel')),
 reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 500),
 replacement jsonb CHECK ((kind = 'edit') = (replacement IS NOT NULL)),
 snapshot jsonb NOT NULL,
 status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'approved', 'rejected')),
 requested_by uuid NOT NULL REFERENCES public.profiles(id),
 created_at timestamptz NOT NULL DEFAULT now(),
 reviewed_by uuid REFERENCES public.profiles(id),
 reviewed_at timestamptz,
 review_note text
);
-- One waiting request per expense.
CREATE UNIQUE INDEX pureice_expense_changes_one_pending ON public.pureice_expense_changes(expense_id) WHERE status = 'pending';
CREATE INDEX pureice_expense_changes_trip ON public.pureice_expense_changes(trip_id) WHERE status = 'pending';

REVOKE ALL ON public.pureice_expense_changes FROM PUBLIC, anon, authenticated;
GRANT SELECT ON public.pureice_expense_changes TO authenticated;
GRANT ALL ON public.pureice_expense_changes TO service_role;
ALTER TABLE public.pureice_expense_changes ENABLE ROW LEVEL SECURITY;
CREATE POLICY active_account_backstop ON public.pureice_expense_changes AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.active_staff(auth.uid()))) WITH CHECK ((SELECT public.active_staff(auth.uid())));
CREATE POLICY own_or_manager_read ON public.pureice_expense_changes FOR SELECT TO authenticated
  USING (requested_by = (SELECT auth.uid()) OR (SELECT public.is_manager(auth.uid())));

-- The app offers expense requests only when this answers 1.
CREATE FUNCTION public.pureice_expense_change_support() RETURNS integer
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS
$$ SELECT CASE WHEN public.is_staff(auth.uid()) THEN 1 ELSE 0 END $$;

-- p_request: {id, expense_id, kind: edit|cancel, reason, replacement: {category, amount, notes, odometer}}.
CREATE FUNCTION public.pureice_request_expense_change(p_request jsonb) RETURNS public.pureice_expense_changes
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public AS $$
DECLARE
 uid uuid := auth.uid();
 rid uuid; eid uuid;
 k text := p_request->>'kind';
 why text := btrim(coalesce(p_request->>'reason', ''));
 repl jsonb;
 cat text; amt numeric; note text; odo numeric;
 e public.expenses; t public.trips; r public.pureice_expense_changes;
BEGIN
 IF NOT public.is_staff(uid) THEN RAISE EXCEPTION 'الحساب غير مصرح' USING ERRCODE = '42501'; END IF;
 BEGIN
  rid := (p_request->>'id')::uuid;
  eid := (p_request->>'expense_id')::uuid;
 EXCEPTION WHEN others THEN RAISE EXCEPTION 'بيانات الطلب غير صحيحة' USING ERRCODE = '22023';
 END;
 IF rid IS NULL OR eid IS NULL THEN RAISE EXCEPTION 'بيانات الطلب غير صحيحة' USING ERRCODE = '22023'; END IF;
 PERFORM pg_advisory_xact_lock(hashtextextended('expense:' || eid::text, 0));
 SELECT * INTO r FROM public.pureice_expense_changes WHERE id = rid;
 IF FOUND THEN
  IF r.requested_by IS DISTINCT FROM uid OR r.expense_id <> eid OR r.kind IS DISTINCT FROM k THEN
   RAISE EXCEPTION 'تعارض معرف الطلب' USING ERRCODE = '23505'; END IF;
  RETURN r;
 END IF;
 IF k IS NULL OR k NOT IN ('edit', 'cancel') OR why = '' OR length(why) > 500 THEN
  RAISE EXCEPTION 'نوع الطلب أو السبب غير صحيح' USING ERRCODE = '22023'; END IF;
 SELECT * INTO e FROM public.expenses WHERE id = eid FOR UPDATE;
 IF NOT FOUND THEN RAISE EXCEPTION 'المصروف غير موجود أو أُلغي'; END IF;
 IF e.created_by IS DISTINCT FROM uid AND NOT public.is_manager(uid) THEN
  RAISE EXCEPTION 'المصروف يخص حساباً آخر' USING ERRCODE = '42501'; END IF;
 SELECT * INTO t FROM public.trips WHERE id = e.trip_id FOR UPDATE;
 IF NOT FOUND OR t.status <> 'open' OR EXISTS(SELECT 1 FROM public.closings WHERE trip_id = t.id) THEN
  RAISE EXCEPTION 'الحملة مغلقة أو أُرسل إغلاقها؛ لا يمكن طلب تعديل أو إلغاء المصروف'; END IF;
 IF EXISTS(SELECT 1 FROM public.pureice_expense_changes WHERE expense_id = eid AND status = 'pending') THEN
  RAISE EXCEPTION 'يوجد طلب سابق لهذا المصروف بانتظار الاعتماد' USING ERRCODE = '23505'; END IF;
 IF k = 'edit' THEN
  cat := nullif(btrim(p_request->'replacement'->>'category'), '');
  note := nullif(btrim(p_request->'replacement'->>'notes'), '');
  BEGIN
   amt := (p_request->'replacement'->>'amount')::numeric;
   odo := (p_request->'replacement'->>'odometer')::numeric;
  EXCEPTION WHEN others THEN RAISE EXCEPTION 'المصروف غير صحيح' USING ERRCODE = '22023';
  END;
  IF cat IS NULL OR length(cat) > 50 OR NOT public.finance_number_ok(amt) OR amt <= 0 OR length(note) > 500 THEN
   RAISE EXCEPTION 'المصروف غير صحيح' USING ERRCODE = '22023'; END IF;
  IF cat = 'وقود' THEN
   IF odo IS NULL OR NOT public.finance_number_ok(odo) OR odo < 0 THEN RAISE EXCEPTION 'قراءة العداد غير صحيحة' USING ERRCODE = '22023'; END IF;
   IF e.odometer_photo_path IS NULL THEN
    RAISE EXCEPTION 'صورة العداد مطلوبة للوقود؛ ألغِ المصروف وأدخله من جديد' USING ERRCODE = '22023'; END IF;
  ELSE
   odo := NULL;
  END IF;
  IF cat = e.category AND amt = e.amount AND note IS NOT DISTINCT FROM nullif(btrim(e.notes), '') AND odo IS NOT DISTINCT FROM e.odometer THEN
   RAISE EXCEPTION 'لم يتغير شيء في المصروف' USING ERRCODE = '22023'; END IF;
  repl := jsonb_build_object('category', cat, 'amount', amt, 'notes', note, 'odometer', odo);
 END IF;
 INSERT INTO public.pureice_expense_changes(id, expense_id, trip_id, kind, reason, replacement, snapshot, requested_by)
 VALUES (rid, eid, e.trip_id, k, why, repl, to_jsonb(e), uid)
 RETURNING * INTO r;
 RETURN r;
END $$;

CREATE FUNCTION public.pureice_review_expense_change(p_id uuid, p_status text, p_note text DEFAULT NULL) RETURNS public.pureice_expense_changes
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public AS $$
DECLARE
 uid uuid := auth.uid();
 note text := nullif(btrim(coalesce(p_note, '')), '');
 r public.pureice_expense_changes; e public.expenses; t public.trips;
BEGIN
 IF NOT public.is_manager(uid) THEN RAISE EXCEPTION 'الاعتماد للمشرف أو المدير فقط' USING ERRCODE = '42501'; END IF;
 SELECT * INTO r FROM public.pureice_expense_changes WHERE id = p_id FOR UPDATE;
 IF NOT FOUND THEN RAISE EXCEPTION 'الطلب غير موجود'; END IF;
 IF r.status <> 'pending' THEN
  IF r.status IS NOT DISTINCT FROM p_status THEN RETURN r; END IF;
  RAISE EXCEPTION 'تمت مراجعة هذا الطلب مسبقاً';
 END IF;
 IF p_status IS NULL OR p_status NOT IN ('approved', 'rejected') THEN RAISE EXCEPTION 'قرار المراجعة غير صحيح' USING ERRCODE = '22023'; END IF;
 IF p_status = 'rejected' THEN
  IF note IS NULL THEN RAISE EXCEPTION 'سبب الرفض مطلوب' USING ERRCODE = '22023'; END IF;
  UPDATE public.pureice_expense_changes SET status = 'rejected', reviewed_by = uid, reviewed_at = now(), review_note = note
   WHERE id = r.id RETURNING * INTO r;
  RETURN r;
 END IF;
 PERFORM pg_advisory_xact_lock(hashtextextended('expense:' || r.expense_id::text, 0));
 SELECT * INTO t FROM public.trips WHERE id = r.trip_id FOR UPDATE;
 IF NOT FOUND OR t.status <> 'open' OR EXISTS(SELECT 1 FROM public.closings WHERE trip_id = t.id) THEN
  RAISE EXCEPTION 'الحملة مغلقة أو أُرسل إغلاقها؛ لا يمكن اعتماد الطلب، ارفضه'; END IF;
 SELECT * INTO e FROM public.expenses WHERE id = r.expense_id FOR UPDATE;
 IF NOT FOUND THEN RAISE EXCEPTION 'المصروف غير موجود'; END IF;
 -- finance_guard_field lets this one write through (see there).
 PERFORM set_config('pureice.expense_change', r.id::text, true);
 IF r.kind = 'edit' THEN
  UPDATE public.expenses SET category = r.replacement->>'category', amount = (r.replacement->>'amount')::numeric,
         notes = r.replacement->>'notes', odometer = (r.replacement->>'odometer')::numeric
   WHERE id = e.id;
 ELSE
  DELETE FROM public.expenses WHERE id = e.id;
 END IF;
 PERFORM set_config('pureice.expense_change', '', true);
 UPDATE public.pureice_expense_changes SET snapshot = to_jsonb(e), status = 'approved', reviewed_by = uid, reviewed_at = now(), review_note = note
  WHERE id = r.id RETURNING * INTO r;
 RETURN r;
END $$;

-- A closing cannot be sent while one of its campaign's expense requests waits for review.
CREATE FUNCTION public.pureice_guard_closing_pending_expense_changes() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public AS $$
BEGIN
 IF EXISTS(SELECT 1 FROM public.pureice_expense_changes WHERE trip_id = NEW.trip_id AND status = 'pending') THEN
  RAISE EXCEPTION 'يوجد طلب تعديل أو إلغاء مصروف بانتظار الاعتماد؛ لا يمكن إرسال الإغلاق قبل مراجعته'; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER pureice_closing_pending_expense_changes BEFORE INSERT ON public.closings
 FOR EACH ROW EXECUTE FUNCTION public.pureice_guard_closing_pending_expense_changes();

REVOKE ALL ON FUNCTION public.pureice_expense_change_support(), public.pureice_request_expense_change(jsonb),
  public.pureice_review_expense_change(uuid, text, text), public.pureice_guard_closing_pending_expense_changes() FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION public.pureice_guard_closing_pending_expense_changes() FROM authenticated;
GRANT EXECUTE ON FUNCTION public.pureice_expense_change_support(), public.pureice_request_expense_change(jsonb),
  public.pureice_review_expense_change(uuid, text, text) TO authenticated;

CREATE OR REPLACE FUNCTION public.finance_guard_field() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public AS $$
DECLARE t public.trips;c public.customers;previous jsonb;f public.freezers;
BEGIN
IF TG_OP<>'INSERT' THEN
-- 98: only pureice_review_expense_change may correct or remove an expense, for the request it approves.
IF TG_TABLE_NAME='expenses' AND EXISTS(SELECT 1 FROM public.pureice_expense_changes x WHERE x.id::text=current_setting('pureice.expense_change',true) AND x.expense_id=OLD.id AND x.status='pending') THEN
IF TG_OP='DELETE' THEN RETURN OLD; END IF; RETURN NEW; END IF;
RAISE EXCEPTION 'السجلات المالية لا تعدل بعد حفظها'; END IF;
IF NEW.created_by IS DISTINCT FROM auth.uid() OR NOT public.is_staff(auth.uid()) THEN RAISE EXCEPTION 'الحساب غير مصرح'; END IF;
PERFORM pg_advisory_xact_lock(hashtextextended(TG_TABLE_NAME||':'||NEW.id::text,0));
EXECUTE format('SELECT to_jsonb(p) FROM public.%I p WHERE id=$1',TG_TABLE_NAME) INTO previous USING NEW.id;
IF previous IS NOT NULL THEN IF (previous-'created_at') IS DISTINCT FROM (to_jsonb(NEW)-'created_at') THEN RAISE EXCEPTION 'تعارض معرف السجل'; END IF; RETURN NULL; END IF;
t:=public.finance_lock_trip(NEW.trip_id);
IF TG_TABLE_NAME<>'freezer_events' THEN IF NEW.truck_id IS DISTINCT FROM t.truck_id THEN RAISE EXCEPTION 'الشاحنة لا تتبع الحملة'; END IF; END IF;
IF TG_TABLE_NAME='payments' THEN
SELECT * INTO c FROM public.customers WHERE id=NEW.customer_id FOR UPDATE;
IF NOT FOUND OR NOT public.pureice_directory_customer(c.id) THEN RAISE EXCEPTION 'العميل غير مصرح'; END IF;
IF NOT public.finance_number_ok(NEW.amount) OR NEW.amount<=0 OR NEW.amount>public.finance_balance(c.id) THEN RAISE EXCEPTION 'التحصيل غير صحيح أو يتجاوز الدين'; END IF;
ELSIF TG_TABLE_NAME='expenses' THEN
IF NOT public.finance_number_ok(NEW.amount) OR NEW.amount<=0 OR nullif(btrim(NEW.category),'') IS NULL THEN RAISE EXCEPTION 'المصروف غير صحيح'; END IF;
IF NEW.category='وقود' AND (NEW.odometer IS NULL OR NEW.odometer_photo_path IS NULL) THEN RAISE EXCEPTION 'قراءة وصورة العداد مطلوبتان'; END IF;
IF NEW.odometer IS NOT NULL AND (NOT public.finance_number_ok(NEW.odometer) OR NEW.odometer<0) THEN RAISE EXCEPTION 'قراءة العداد غير صحيحة'; END IF;
ELSIF TG_TABLE_NAME='gps_points' THEN
IF NOT (NEW.lat BETWEEN -90 AND 90 AND NEW.lng BETWEEN -180 AND 180) THEN RAISE EXCEPTION 'إحداثيات غير صحيحة'; END IF;
ELSIF TG_TABLE_NAME='maintenance_jobs' THEN
IF NEW.freezer_id IS NOT NULL OR NOT public.finance_number_ok(NEW.cost) OR NEW.cost<0 OR nullif(btrim(NEW.title),'') IS NULL THEN RAISE EXCEPTION 'الصيانة للشاحنة فقط والتكلفة غير سالبة'; END IF;
ELSIF TG_TABLE_NAME='freezer_events' THEN
SELECT * INTO f FROM public.freezers WHERE id=NEW.freezer_id FOR UPDATE;
IF NOT FOUND OR NEW.event_type NOT IN ('place','move','remove','maintenance','condition') THEN RAISE EXCEPTION 'حركة الثلاجة غير صحيحة'; END IF;
IF NOT public.is_manager(auth.uid()) AND f.customer_id IS NOT NULL AND NOT public.pureice_directory_customer(f.customer_id) THEN RAISE EXCEPTION 'الثلاجة غير مصرح بها'; END IF;
IF NEW.event_type IN ('place','move') AND (NEW.customer_id IS NULL OR NOT public.pureice_directory_customer(NEW.customer_id)) THEN RAISE EXCEPTION 'العميل غير مصرح'; END IF;
END IF; RETURN NEW; END $$;

COMMIT;
