-- Primer corte WhatsApp + agente de consulta: canal por restaurante, conversación externa y control idempotente del mensaje entrante.
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE EXTENSION IF NOT EXISTS unaccent;

CREATE TABLE whatsapp_channel (
  id UUID PRIMARY KEY,
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  phone_number_id VARCHAR(64) NOT NULL UNIQUE,
  business_account_id VARCHAR(64),
  environment VARCHAR(12) NOT NULL CHECK (environment IN ('TEST','PRODUCTION')),
  active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (restaurante_id, id)
);

ALTER TABLE conversation
  ADD COLUMN external_channel VARCHAR(20),
  ADD COLUMN external_thread_id VARCHAR(120);
ALTER TABLE conversation ADD CONSTRAINT conversation_external_channel_chk
  CHECK (external_channel IS NULL OR external_channel = 'WHATSAPP');
CREATE UNIQUE INDEX conversation_external_thread_uk
  ON conversation(restaurante_id, external_channel, external_thread_id)
  WHERE external_channel IS NOT NULL AND external_thread_id IS NOT NULL;

ALTER TABLE conversation_message
  ADD COLUMN agent_status VARCHAR(24),
  ADD COLUMN agent_error VARCHAR(120);
ALTER TABLE conversation_message ADD CONSTRAINT conversation_message_agent_status_chk
  CHECK (agent_status IS NULL OR agent_status IN ('PROCESSING','RESPONDED','HANDOFF','SKIPPED','FAILED_RETRYABLE','REVIEW_REQUIRED'));
