-- Agente con funciones (aprobado el 2026-12-06).
-- El resumen mostrado al cliente queda fijado por una huella: confirmar exige que el carrito no haya cambiado.
ALTER TABLE conversation_cart
  ADD COLUMN summary_fingerprint VARCHAR(64),
  ADD COLUMN summary_message_id UUID REFERENCES conversation_message(id);

-- Traza de cada función que pidió el modelo. No guarda argumentos, resultados ni datos personales:
-- solo nombre, huella de argumentos, código de resultado y duración.
CREATE TABLE agent_tool_call (
  id UUID PRIMARY KEY,
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  conversation_id UUID NOT NULL,
  message_id UUID NOT NULL REFERENCES conversation_message(id),
  seq INTEGER NOT NULL CHECK (seq > 0),
  tool_name VARCHAR(40) NOT NULL,
  args_hash VARCHAR(64) NOT NULL,
  result_code VARCHAR(40) NOT NULL,
  ok BOOLEAN NOT NULL,
  duration_ms INTEGER NOT NULL CHECK (duration_ms >= 0),
  correlation_id UUID NOT NULL,
  reply_message_id UUID REFERENCES conversation_message(id),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  FOREIGN KEY (restaurante_id, conversation_id) REFERENCES conversation(restaurante_id, id),
  UNIQUE (restaurante_id, message_id, seq)
);
CREATE INDEX agent_tool_call_reply_idx ON agent_tool_call(restaurante_id, reply_message_id);

-- Uso de tokens por mensaje del cliente procesado por el ciclo, sin contenido, para estimar el costo.
CREATE TABLE agent_turn (
  id UUID PRIMARY KEY,
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  conversation_id UUID NOT NULL,
  message_id UUID NOT NULL REFERENCES conversation_message(id),
  reply_message_id UUID REFERENCES conversation_message(id),
  provider VARCHAR(20) NOT NULL,
  model VARCHAR(80) NOT NULL,
  rounds INTEGER NOT NULL CHECK (rounds >= 0),
  input_tokens INTEGER NOT NULL DEFAULT 0 CHECK (input_tokens >= 0),
  cached_tokens INTEGER NOT NULL DEFAULT 0 CHECK (cached_tokens >= 0),
  output_tokens INTEGER NOT NULL DEFAULT 0 CHECK (output_tokens >= 0),
  reasoning_tokens INTEGER NOT NULL DEFAULT 0 CHECK (reasoning_tokens >= 0),
  outcome VARCHAR(30) NOT NULL,
  correlation_id UUID NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  FOREIGN KEY (restaurante_id, conversation_id) REFERENCES conversation(restaurante_id, id)
);
CREATE INDEX agent_turn_reply_idx ON agent_turn(restaurante_id, reply_message_id);
