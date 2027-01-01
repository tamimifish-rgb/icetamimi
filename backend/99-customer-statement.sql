-- Run once in the Tamimi Ice Supabase SQL editor. Requires directory and deposits.
BEGIN;
CREATE OR REPLACE FUNCTION public.pureice_customer_statement(p_customer uuid, p_from date, p_to date)
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
  start_at timestamptz := p_from::timestamp AT TIME ZONE 'Asia/Aden';
  end_at timestamptz := (p_to + 1)::timestamp AT TIME ZONE 'Asia/Aden';
  opening numeric;
  result jsonb;
BEGIN
  IF auth.uid() IS NULL OR NOT coalesce(public.active_staff(auth.uid()) AND public.is_staff(auth.uid())
      AND public.pureice_directory_customer(p_customer), false)
      OR NOT EXISTS (SELECT 1 FROM public.customers WHERE id=p_customer)
  THEN RAISE EXCEPTION 'Customer unavailable' USING ERRCODE='42501'; END IF;
  IF start_at IS NULL OR end_at IS NULL OR p_from > p_to OR p_to > (now() AT TIME ZONE 'Asia/Aden')::date
  THEN RAISE EXCEPTION 'Invalid dates'; END IF;

  SELECT coalesce((SELECT sum(credit_amount) FROM public.sales WHERE customer_id=p_customer AND created_at<start_at),0)
       - coalesce((SELECT sum(amount) FROM public.payments WHERE customer_id=p_customer AND created_at<start_at),0)
    INTO opening;
  WITH events AS (
    SELECT s.id, s.created_at, s.created_by, 'sale' AS kind, s.credit_amount AS delta, s.cash_paid AS paid,
      (SELECT jsonb_agg(jsonb_build_object('name',v.name,'qty',i.qty) ORDER BY i.id)
         FROM public.sale_items i LEFT JOIN public.product_variants v ON v.id=i.variant_id WHERE i.sale_id=s.id) AS items
      FROM public.sales s WHERE s.customer_id=p_customer AND s.created_at>=start_at AND s.created_at<end_at
    UNION ALL
    SELECT p.id,p.created_at,p.created_by,'payment',-p.amount,p.amount,NULL::jsonb
      FROM public.payments p WHERE p.customer_id=p_customer AND p.created_at>=start_at AND p.created_at<end_at
  ), ledger AS (
    SELECT e.*, opening + sum(delta) OVER (ORDER BY created_at,id,kind ROWS UNBOUNDED PRECEDING) AS balance FROM events e
  )
  SELECT jsonb_build_object('opening', opening, 'lines', coalesce(jsonb_agg(jsonb_build_object(
    'created_at',l.created_at,'distributor',pr.full_name,'items',l.items,'balance',l.balance,'kind',l.kind,
    'cash',l.paid-coalesce(d.amount,0),'deposit',coalesce(d.amount,0),'credit',greatest(l.delta,0))
    ORDER BY l.created_at,l.id,l.kind),'[]'::jsonb)) INTO result
  FROM ledger l LEFT JOIN public.profiles pr ON pr.id=l.created_by
  LEFT JOIN public.pureice_deposits d ON d.id=l.id AND d.kind=l.kind;
  RETURN result;
END $$;
REVOKE ALL ON FUNCTION public.pureice_customer_statement(uuid,date,date) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.pureice_customer_statement(uuid,date,date) TO authenticated;
COMMIT;
