-- Live objects that backend/98-expense-changes.sql changes or calls, as on 2026-12-03:
-- finance_guard_field (md5 502dde3f95ce5a416e7524d18b44a855) and its trigger on expenses, the live
-- finance_lock_trip and finance_number_ok, simplified trip-scope helpers, and the expenses policies.
-- Loaded by run.sh after stub-schema.sql.
ALTER TABLE public.expenses ADD COLUMN notes text, ADD COLUMN receipt_path text, ADD COLUMN odometer_photo_path text;
CREATE TABLE public.customers (id uuid PRIMARY KEY);
CREATE TABLE public.freezers (id uuid PRIMARY KEY, customer_id uuid);

CREATE FUNCTION public.finance_number_ok(n numeric) RETURNS boolean LANGUAGE sql IMMUTABLE SET search_path = pg_catalog AS
$$ SELECT n IS NOT NULL AND n::text NOT IN ('NaN','Infinity','-Infinity') $$;
-- Stand-ins: the trip's distributor or a manager.
CREATE FUNCTION public.finance_trip_scope(p_trip uuid) RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS
$$ SELECT public.is_manager(auth.uid()) OR EXISTS(SELECT 1 FROM public.trips WHERE id = p_trip AND distributor_id = auth.uid()) $$;
CREATE FUNCTION public.pureice_trip_member(_trip uuid, _uid uuid) RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, public AS
$$ SELECT EXISTS(SELECT 1 FROM public.trips WHERE id = _trip AND distributor_id = _uid) $$;
CREATE FUNCTION public.finance_lock_trip(p_trip uuid, p_frozen_ok boolean DEFAULT false)
 RETURNS public.trips LANGUAGE plpgsql SECURITY DEFINER SET search_path TO 'pg_catalog', 'public'
AS $function$ DECLARE t public.trips; BEGIN
IF NOT public.is_staff(auth.uid()) THEN RAISE EXCEPTION 'الحساب غير نشط' USING ERRCODE='42501'; END IF;
SELECT * INTO t FROM public.trips WHERE id=p_trip FOR UPDATE;
IF NOT FOUND OR NOT public.finance_trip_scope(p_trip) THEN RAISE EXCEPTION 'الحملة غير مصرح بها' USING ERRCODE='42501'; END IF;
IF t.status<>'open' OR (NOT p_frozen_ok AND EXISTS(SELECT 1 FROM public.closings WHERE trip_id=t.id)) THEN RAISE EXCEPTION 'الحملة مغلقة أو أرسل إغلاقها'; END IF;
IF NOT public.is_manager(auth.uid()) AND NOT public.pureice_trip_member(t.id,auth.uid()) THEN RAISE EXCEPTION 'الموزع غير معين للحملة'; END IF;
RETURN t; END $function$;

CREATE FUNCTION public.finance_guard_field() RETURNS trigger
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
CREATE TRIGGER finance_field BEFORE INSERT OR DELETE OR UPDATE ON public.expenses FOR EACH ROW EXECUTE FUNCTION public.finance_guard_field();

GRANT INSERT, UPDATE, DELETE ON public.expenses TO authenticated;
GRANT INSERT ON public.closings TO authenticated;
ALTER TABLE public.expenses ENABLE ROW LEVEL SECURITY;
CREATE POLICY "manager update" ON public.expenses FOR UPDATE TO authenticated USING ((SELECT public.is_manager(auth.uid())));
CREATE POLICY "own or manager read" ON public.expenses FOR SELECT TO authenticated
  USING ((SELECT public.active_staff(auth.uid())) AND (created_by = (SELECT auth.uid()) OR (SELECT public.is_manager(auth.uid()))));
CREATE POLICY "staff insert own" ON public.expenses FOR INSERT TO authenticated
  WITH CHECK (created_by = (SELECT auth.uid()) AND (SELECT public.is_staff(auth.uid())));
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO authenticated;

CREATE TABLE t.original98 AS SELECT md5(prosrc) AS v FROM pg_proc WHERE proname = 'finance_guard_field';
