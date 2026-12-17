-- Instrucciones bancarias y comprobantes privados del flujo conversacional.
CREATE TABLE bank_transfer_account (
  restaurante_id UUID PRIMARY KEY REFERENCES restaurant(id),
  bank_name VARCHAR(120) NOT NULL,
  account_type VARCHAR(30) NOT NULL CHECK (account_type IN ('AHORROS','CORRIENTE')),
  account_number VARCHAR(60) NOT NULL,
  holder_name VARCHAR(120) NOT NULL,
  holder_document VARCHAR(40),
  contact_email VARCHAR(120),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_by UUID REFERENCES app_user(id)
);

ALTER TABLE payment
  ADD COLUMN bank_snapshot TEXT,
  ADD COLUMN attempt_no INTEGER NOT NULL DEFAULT 1,
  ADD COLUMN notice_attempt_no INTEGER,
  ADD COLUMN notice_message_id UUID,
  ADD COLUMN rejected_at TIMESTAMPTZ,
  ADD COLUMN rejection_reason VARCHAR(300);
CREATE UNIQUE INDEX payment_one_per_order ON payment(restaurante_id,order_id);

CREATE TABLE order_conversation_link (
  order_id UUID PRIMARY KEY REFERENCES customer_order(id),
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  conversation_id UUID NOT NULL,
  FOREIGN KEY(restaurante_id,conversation_id) REFERENCES conversation(restaurante_id,id)
);
CREATE INDEX order_conversation_link_conversation ON order_conversation_link(restaurante_id,conversation_id);

CREATE TABLE payment_receipt (
  id UUID PRIMARY KEY,
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  payment_id UUID NOT NULL REFERENCES payment(id),
  attempt_no INTEGER NOT NULL,
  source_message_id UUID NOT NULL REFERENCES conversation_message(id),
  mime_type VARCHAR(30) NOT NULL CHECK (mime_type IN ('image/jpeg','image/png','application/pdf')),
  file_name VARCHAR(180) NOT NULL,
  content BYTEA NOT NULL,
  sha256 VARCHAR(64) NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE(restaurante_id,source_message_id)
);
CREATE INDEX payment_receipt_latest ON payment_receipt(restaurante_id,payment_id,attempt_no,created_at DESC);

CREATE TABLE payment_notification (
  order_id UUID PRIMARY KEY REFERENCES customer_order(id),
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  status VARCHAR(12) NOT NULL CHECK (status IN ('PENDING','SENT','STAFF')),
  body TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  sent_at TIMESTAMPTZ
);
