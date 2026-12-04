-- Administración de plataforma: no reutiliza usuarios ni permisos operativos de un restaurante.
ALTER TABLE restaurant ADD COLUMN active BOOLEAN NOT NULL DEFAULT TRUE;

CREATE TABLE platform_user (
  id UUID PRIMARY KEY,
  name VARCHAR(120) NOT NULL,
  email VARCHAR(180) NOT NULL UNIQUE,
  password_hash VARCHAR(255) NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE platform_audit_log (
  id UUID PRIMARY KEY,
  platform_user_id UUID NOT NULL REFERENCES platform_user(id),
  target_restaurant_id UUID REFERENCES restaurant(id),
  action VARCHAR(100) NOT NULL,
  correlation_id UUID NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE platform_idempotency_operation (
  id UUID PRIMARY KEY,
  platform_user_id UUID NOT NULL REFERENCES platform_user(id),
  operation_type VARCHAR(80) NOT NULL,
  idempotency_key VARCHAR(120) NOT NULL,
  result_restaurant_id UUID REFERENCES restaurant(id),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE(platform_user_id, operation_type, idempotency_key)
);

-- Credencial sintética exclusiva para administrar negocios durante la demostración local.
INSERT INTO platform_user(id,name,email,password_hash) VALUES
  ('33333333-3333-3333-3333-333333333333','Administración de plataforma','platform@tesis.test','{bcrypt}' || crypt('password', gen_salt('bf', 10)));
