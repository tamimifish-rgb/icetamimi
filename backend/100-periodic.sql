-- Run after 94-truck-care.sql. Upgrade distributor phones before enforcing the new RPC.
BEGIN;
CREATE TABLE public.pureice_trip_start (
 trip_id uuid PRIMARY KEY REFERENCES public.trips(id),
 truck_id uuid NOT NULL REFERENCES public.trucks(id),
 km numeric NOT NULL CHECK(km BETWEEN 0 AND 99999999),
 recorded_by uuid NOT NULL, recorded_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON public.pureice_trip_start(truck_id,km);
CREATE TABLE public.pureice_care_settings (
 truck_id uuid PRIMARY KEY REFERENCES public.trucks(id),
 fuel text CHECK(fuel IN ('diesel','petrol')), blocked boolean NOT NULL DEFAULT false,
 intervals jsonb NOT NULL DEFAULT '{}'
);
CREATE TABLE public.pureice_care_work (
 id uuid PRIMARY KEY, truck_id uuid NOT NULL REFERENCES public.trucks(id),
 tasks text[] NOT NULL, km numeric NOT NULL CHECK(km BETWEEN 0 AND 99999999),
 done date NOT NULL, cost numeric NOT NULL CHECK(cost BETWEEN 0 AND 999999999999),
 note text, receipt text, author uuid NOT NULL, status text NOT NULL CHECK(status IN ('pending','approved','rejected')),
 reviewer uuid, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON public.pureice_care_work(truck_id,done);
DO $$
DECLARE t text;
BEGIN
 FOREACH t IN ARRAY ARRAY['pureice_trip_start','pureice_care_settings','pureice_care_work'] LOOP
  EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('REVOKE ALL ON public.%I FROM PUBLIC,anon,authenticated',t);
 END LOOP;
END $$;

INSERT INTO public.pureice_care_settings(truck_id,fuel)
SELECT id, CASE WHEN name LIKE '%صغير%' THEN 'petrol'
 WHEN translate(trim(code),'٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹','01234567890123456789') ~ '^0*[12]$'
 OR translate(trim(name),'٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹','01234567890123456789') ~ '^(السيارة|سيارة|شاحنة|الشاحنة)? *(رقم)? *0*[12]$' THEN 'diesel' END
FROM public.trucks;

CREATE OR REPLACE FUNCTION public.pureice_truck_km(p_truck uuid) RETURNS numeric
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=pg_catalog AS $$
BEGIN
 IF NOT coalesce(public.active_staff(auth.uid()) AND (public.is_manager(auth.uid()) OR
 (public.is_staff(auth.uid()) AND public.pureice_my_truck()=p_truck)),false) THEN RAISE EXCEPTION 'غير مصرح'; END IF;
 RETURN greatest((SELECT max(odometer) FROM public.expenses WHERE truck_id=p_truck),
 (SELECT last_service_km FROM public.pureice_truck_service_plan WHERE truck_id=p_truck),
 (SELECT max(km) FROM public.pureice_trip_start WHERE truck_id=p_truck),
 (SELECT max(km) FROM public.pureice_care_work WHERE truck_id=p_truck AND status='approved'));
END $$;

CREATE FUNCTION public.pureice_start_load(p_trip uuid,p_km numeric) RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $$
DECLARE t public.trips; previous numeric;
BEGIN
 t:=public.finance_lock_trip(p_trip);
 IF auth.uid() IS NULL OR t.distributor_id IS DISTINCT FROM auth.uid() THEN RAISE EXCEPTION 'الموزع المعين فقط يعتمد'; END IF;
 PERFORM 1 FROM public.trucks WHERE id=t.truck_id FOR UPDATE;
 IF EXISTS(SELECT FROM public.pureice_care_settings WHERE truck_id=t.truck_id AND blocked) THEN
  RAISE EXCEPTION 'السيارة موقوفة للصيانة، راجع المشرف';
 END IF;
 IF t.loading_approved_at IS NULL THEN
  previous:=public.pureice_truck_km(t.truck_id);
  IF p_km IS NULL OR p_km NOT BETWEEN 0 AND 99999999 OR p_km<previous THEN
   RAISE EXCEPTION 'أدخل قراءة العداد، آخر قراءة % كم',coalesce(previous,0);
  END IF;
  INSERT INTO public.pureice_trip_start(trip_id,truck_id,km,recorded_by) VALUES(p_trip,t.truck_id,p_km,auth.uid());
 ELSIF p_km IS NOT NULL THEN RAISE EXCEPTION 'سبق اعتماد الرحلة، حدّث البيانات'; END IF;
 RETURN public.approve_trip_loads(p_trip);
END $$;
REVOKE EXECUTE ON FUNCTION public.approve_trip_loads(uuid) FROM PUBLIC,anon,authenticated;

CREATE FUNCTION public.pureice_periodic(p_truck uuid,p_request jsonb) RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog AS $$
DECLARE
 actor uuid:=auth.uid(); manager boolean:=coalesce(public.is_manager(actor),false);
 op text:=p_request->>'op'; task text:=p_request->>'task';
 allowed text[]:=ARRAY['oil','oil_filter','air','fuel','brakes','tyres','gear','cooling','battery','grease','box','wash'];
 job uuid:=(p_request->>'id')::uuid; selected text[]; saved public.pureice_care_work;
 reading numeric; service_day date; price numeric; receipt_path text:=p_request->>'receipt';
BEGIN
 IF NOT coalesce(public.active_staff(actor) AND (manager OR (public.is_staff(actor) AND p_truck=public.pureice_my_truck())),false)
 THEN RAISE EXCEPTION 'غير مصرح'; END IF;
 IF op='read' THEN
  RETURN jsonb_build_object('km',public.pureice_truck_km(p_truck),
    'start_km',(SELECT s.km FROM public.pureice_trip_start s JOIN public.trips t ON t.id=s.trip_id
      WHERE s.truck_id=p_truck AND t.status='open' ORDER BY s.recorded_at DESC LIMIT 1),
    'settings',(SELECT to_jsonb(s) FROM public.pureice_care_settings s WHERE truck_id=p_truck),
    'work',coalesce((SELECT jsonb_agg(to_jsonb(w) ORDER BY done DESC,km DESC,created_at DESC)
      FROM public.pureice_care_work w WHERE truck_id=p_truck AND (manager OR status='approved' OR author=actor)),'[]'));
 END IF;
 PERFORM 1 FROM public.trucks WHERE id=p_truck FOR UPDATE;
 IF op='record' THEN
  selected:=ARRAY(SELECT jsonb_array_elements_text(p_request->'tasks'));
  reading:=(p_request->>'km')::numeric;
  service_day:=(p_request->>'done')::date;
  price:=(p_request->>'cost')::numeric;
  IF cardinality(selected)=0 OR NOT selected <@ allowed OR service_day>(now() AT TIME ZONE 'Asia/Aden')::date
   OR (NOT manager AND service_day<>(now() AT TIME ZONE 'Asia/Aden')::date)
  THEN RAISE EXCEPTION 'تحقق من البنود والتاريخ'; END IF;
  IF receipt_path IS NOT NULL AND (split_part(receipt_path,'/',1)<>actor::text OR
     receipt_path !~ '^[0-9a-f-]+/care-[0-9a-f-]+[.]jpg$') THEN RAISE EXCEPTION 'ملف غير صالح'; END IF;
  INSERT INTO public.pureice_care_work(id,truck_id,tasks,km,done,cost,note,receipt,author,status,reviewer)
  VALUES(job,p_truck,selected,reading,service_day,price,p_request->>'note',receipt_path,actor,
    CASE WHEN manager THEN 'approved' ELSE 'pending' END,CASE WHEN manager THEN actor END)
  ON CONFLICT(id) DO NOTHING;
  IF NOT FOUND THEN
    SELECT * INTO saved FROM public.pureice_care_work WHERE id=job;
    IF (saved.author,saved.truck_id,saved.tasks,saved.km,saved.done,saved.cost,saved.note,saved.receipt)
      IS DISTINCT FROM (actor,p_truck,selected,reading,service_day,price,p_request->>'note',receipt_path)
    THEN RAISE EXCEPTION 'تعارض سجل الصيانة'; END IF;
  END IF;
 ELSIF NOT manager THEN RAISE EXCEPTION 'للإدارة فقط';
 ELSIF op IN ('approved','rejected') THEN
  UPDATE public.pureice_care_work SET status=op,reviewer=actor WHERE id=job AND truck_id=p_truck AND status='pending';
  IF NOT FOUND THEN RAISE EXCEPTION 'تمت مراجعة الطلب مسبقاً'; END IF;
 ELSIF op IN ('fuel','block','plan') THEN
  INSERT INTO public.pureice_care_settings(truck_id) VALUES(p_truck) ON CONFLICT DO NOTHING;
  IF op='fuel' THEN UPDATE public.pureice_care_settings SET fuel=p_request->>'fuel' WHERE truck_id=p_truck;
  ELSIF op='block' THEN UPDATE public.pureice_care_settings SET blocked=(p_request->>'blocked')::boolean WHERE truck_id=p_truck;
  ELSE
   IF task IS NULL OR NOT task=ANY(allowed) OR task='wash' OR
    coalesce((p_request->>'km')::int,0) NOT BETWEEN 0 AND 1000000 OR
    coalesce((p_request->>'days')::int,0) NOT BETWEEN 0 AND 3650 OR
    coalesce((p_request->>'days')::int,0)+coalesce((p_request->>'km')::int,0)=0
   THEN RAISE EXCEPTION 'فترة غير صحيحة'; END IF;
   UPDATE public.pureice_care_settings SET intervals=jsonb_set(intervals,ARRAY[task],
    jsonb_build_object('km',(p_request->>'km')::int,'days',(p_request->>'days')::int)) WHERE truck_id=p_truck;
  END IF;
 ELSE RAISE EXCEPTION 'طلب غير معروف'; END IF;
 RETURN 'true';
END $$;
REVOKE ALL ON FUNCTION public.pureice_start_load(uuid,numeric), public.pureice_periodic(uuid,jsonb) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.pureice_start_load(uuid,numeric), public.pureice_periodic(uuid,jsonb) TO authenticated;
NOTIFY pgrst,'reload schema';
COMMIT;
