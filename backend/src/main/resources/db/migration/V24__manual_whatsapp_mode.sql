-- El modo de atención automática es independiente de la recepción de pedidos.
ALTER TABLE operation_settings ADD COLUMN bot_enabled BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE operation_settings DROP COLUMN reception_paused, DROP COLUMN pause_reason;

-- Conserva el número receptor de la conversación para responder manualmente desde el mismo canal.
ALTER TABLE conversation ADD COLUMN whatsapp_phone_number_id VARCHAR(64);

-- Estado de envío del mensaje escrito por el personal; los chats internos conservan NULL.
ALTER TABLE conversation_message ADD COLUMN delivery_status VARCHAR(12);
ALTER TABLE conversation_message ADD CONSTRAINT conversation_message_delivery_status_chk
  CHECK (delivery_status IS NULL OR delivery_status IN ('PENDING','SENT','FAILED'));
