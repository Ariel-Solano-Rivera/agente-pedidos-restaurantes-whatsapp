-- Métricas agregadas y control manual de la suscripción por negocio.
CREATE TABLE platform_business_billing (
  restaurante_id UUID PRIMARY KEY REFERENCES restaurant(id),
  monthly_amount NUMERIC(12,2) NOT NULL DEFAULT 0 CHECK (monthly_amount >= 0),
  currency CHAR(3) NOT NULL DEFAULT 'USD' CHECK (currency ~ '^[A-Z]{3}$'),
  due_day SMALLINT NOT NULL DEFAULT 15 CHECK (due_day BETWEEN 1 AND 31),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE platform_monthly_payment (
  id UUID PRIMARY KEY,
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  period_start DATE NOT NULL,
  amount NUMERIC(12,2) NOT NULL CHECK (amount > 0),
  currency CHAR(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
  due_date DATE NOT NULL,
  paid_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  recorded_by UUID NOT NULL REFERENCES platform_user(id),
  UNIQUE (restaurante_id, period_start)
);

INSERT INTO platform_business_billing(restaurante_id, monthly_amount, currency, due_day)
SELECT id,
  CASE name WHEN 'Mar Azul Ficticio' THEN 35.00 ELSE 20.00 END,
  'USD',
  CASE name WHEN 'Mar Azul Ficticio' THEN 10 ELSE 20 END
FROM restaurant;

-- Pago ficticio de demostración del período actual; no representa una pasarela ni un cobro real.
INSERT INTO platform_monthly_payment(id, restaurante_id, period_start, amount, currency, due_date, paid_at, recorded_by)
SELECT md5('platform-billing-mar-azul-' || date_trunc('month', current_date)::date)::uuid,
       r.id, date_trunc('month', current_date)::date, b.monthly_amount, b.currency,
       make_date(extract(year FROM current_date)::int, extract(month FROM current_date)::int, LEAST(b.due_day, extract(day FROM (date_trunc('month', current_date) + interval '1 month - 1 day'))::int)),
       now(), '33333333-3333-3333-3333-333333333333'
FROM restaurant r JOIN platform_business_billing b ON b.restaurante_id=r.id
WHERE r.name='Mar Azul Ficticio';
