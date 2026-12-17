CREATE TABLE conversation_media (
  message_id UUID PRIMARY KEY,
  restaurante_id UUID NOT NULL,
  conversation_id UUID NOT NULL,
  mime_type VARCHAR(30) NOT NULL CHECK (mime_type IN ('image/jpeg','image/png','application/pdf')),
  content BYTEA NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  FOREIGN KEY (restaurante_id, conversation_id) REFERENCES conversation(restaurante_id, id),
  FOREIGN KEY (message_id) REFERENCES conversation_message(id) ON DELETE CASCADE
);
CREATE INDEX conversation_media_thread_idx ON conversation_media(restaurante_id, conversation_id, created_at);
