-- Undoes backend/98-expense-changes.sql: finance_guard_field gets its live body back (md5
-- 502dde3f95ce5a416e7524d18b44a855) and the expense requests go. Expenses already corrected or
-- removed by approved requests stay as they are.
BEGIN;

CREATE OR REPLACE FUNCTION public.finance_guard_field() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public AS $$
DECLARE t public.trips;c public.customers;previous jsonb;f public.freezers;
BEGIN
IF TG_OP<>'INSERT' THEN RAISE EXCEPTION 'السجلات المالية لا تعدل بعد حفظها'; END IF;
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

DROP TRIGGER pureice_closing_pending_expense_changes ON public.closings;
DROP FUNCTION public.pureice_guard_closing_pending_expense_changes();
DROP FUNCTION public.pureice_review_expense_change(uuid, text, text);
DROP FUNCTION public.pureice_request_expense_change(jsonb);
DROP FUNCTION public.pureice_expense_change_support();
DROP TABLE public.pureice_expense_changes;

COMMIT;
