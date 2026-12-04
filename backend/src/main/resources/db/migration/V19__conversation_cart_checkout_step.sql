-- Etapa persistente para que el asistente pueda completar un pedido por chat,
-- incluso cuando el canal no dispone de un formulario.
ALTER TABLE conversation_cart
  ADD COLUMN checkout_step VARCHAR(24) NOT NULL DEFAULT 'ITEMS'
  CHECK (checkout_step IN ('ITEMS','FULFILLMENT','NAME','ADDRESS','ZONE','PICKUP_TIME','CONFIRMATION','SUBMITTED'));
