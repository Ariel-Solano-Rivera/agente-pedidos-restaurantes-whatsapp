-- Avisos duraderos del panel, aislados por restaurante y leídos por usuario.
CREATE TABLE panel_notification (
  id BIGSERIAL PRIMARY KEY,
  restaurante_id UUID NOT NULL REFERENCES restaurant(id),
  kind VARCHAR(40) NOT NULL,
  audience VARCHAR(12) NOT NULL CHECK (audience IN ('ALL','OFFICE')),
  title VARCHAR(120) NOT NULL,
  body VARCHAR(300) NOT NULL,
  target_view VARCHAR(20) NOT NULL CHECK (target_view IN ('pedidos','pagos','crm')),
  target_id UUID,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (restaurante_id, id)
);
CREATE INDEX panel_notification_feed_idx ON panel_notification(restaurante_id, id DESC);

CREATE TABLE panel_notification_read (
  restaurante_id UUID NOT NULL,
  notification_id BIGINT NOT NULL,
  user_id UUID NOT NULL,
  read_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (notification_id, user_id),
  FOREIGN KEY (restaurante_id, notification_id) REFERENCES panel_notification(restaurante_id, id) ON DELETE CASCADE,
  FOREIGN KEY (restaurante_id, user_id) REFERENCES app_user(restaurante_id, id)
);

CREATE FUNCTION panel_notify_order() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  event_kind TEXT;
  event_title TEXT;
  event_body TEXT;
  event_audience TEXT := 'ALL';
  order_code TEXT := 'PED-' || upper(left(NEW.id::text, 8));
BEGIN
  IF TG_OP = 'INSERT' THEN
    IF NEW.status <> 'PENDING_DECISION' THEN RETURN NEW; END IF;
    event_kind := 'ORDER_CREATED';
    event_title := 'Nuevo pedido por aceptar';
    event_body := 'El pedido ' || order_code || ' espera la decisión del restaurante.';
    event_audience := 'OFFICE';
  ELSIF NEW.status IS DISTINCT FROM OLD.status THEN
    event_kind := 'ORDER_STATUS';
    event_title := CASE NEW.status
      WHEN 'ACCEPTED' THEN 'Pedido aceptado'
      WHEN 'PREPARING' THEN 'Pedido en preparación'
      WHEN 'READY' THEN 'Pedido listo'
      WHEN 'DISPATCHED' THEN 'Pedido enviado'
      WHEN 'COMPLETED' THEN 'Pedido finalizado'
      WHEN 'REJECTED' THEN 'Pedido rechazado'
      WHEN 'CANCELLED' THEN 'Pedido cancelado'
      ELSE 'Pedido actualizado' END;
    event_body := order_code || ' cambió de estado.';
    IF NEW.status IN ('REJECTED','CANCELLED') THEN event_audience := 'OFFICE'; END IF;
  ELSE
    RETURN NEW;
  END IF;
  INSERT INTO panel_notification(restaurante_id, kind, audience, title, body, target_view, target_id)
  VALUES (NEW.restaurante_id, event_kind, event_audience, event_title, event_body, 'pedidos', NEW.id);
  RETURN NEW;
END $$;
CREATE TRIGGER panel_order_notice AFTER INSERT OR UPDATE OF status ON customer_order
  FOR EACH ROW EXECUTE FUNCTION panel_notify_order();

CREATE FUNCTION panel_notify_handoff() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.status = 'OPEN' THEN
    INSERT INTO panel_notification(restaurante_id, kind, audience, title, body, target_view, target_id)
    VALUES (NEW.restaurante_id, 'HANDOFF_OPENED', 'OFFICE', 'Conversación por atender',
      'Dinia derivó una conversación al personal.', 'crm', NEW.conversation_id);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER panel_handoff_notice AFTER INSERT ON human_handoff
  FOR EACH ROW EXECUTE FUNCTION panel_notify_handoff();

CREATE FUNCTION panel_notify_customer_waiting() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.author_type = 'CUSTOMER' AND EXISTS (
    SELECT 1 FROM conversation c WHERE c.restaurante_id=NEW.restaurante_id
      AND c.id=NEW.conversation_id AND c.control_mode='HUMAN'
  ) THEN
    INSERT INTO panel_notification(restaurante_id, kind, audience, title, body, target_view, target_id)
    VALUES (NEW.restaurante_id, 'CUSTOMER_WAITING', 'OFFICE', 'Cliente espera respuesta',
      'Llegó un mensaje a una conversación atendida por el personal.', 'crm', NEW.conversation_id);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER panel_customer_waiting_notice AFTER INSERT ON conversation_message
  FOR EACH ROW EXECUTE FUNCTION panel_notify_customer_waiting();

CREATE FUNCTION panel_notify_payment() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  event_title TEXT;
  event_kind TEXT;
  order_code TEXT := 'PED-' || upper(left(NEW.order_id::text, 8));
BEGIN
  IF NEW.status IS NOT DISTINCT FROM OLD.status THEN RETURN NEW; END IF;
  CASE NEW.status
    WHEN 'PENDING_VERIFICATION' THEN event_kind := 'PAYMENT_REVIEW'; event_title := 'Comprobante por verificar';
    WHEN 'CONFIRMED' THEN event_kind := 'PAYMENT_CONFIRMED'; event_title := 'Pago confirmado';
    WHEN 'REJECTED' THEN event_kind := 'PAYMENT_REJECTED'; event_title := 'Pago rechazado';
    ELSE RETURN NEW;
  END CASE;
  INSERT INTO panel_notification(restaurante_id, kind, audience, title, body, target_view, target_id)
  VALUES (NEW.restaurante_id, event_kind, 'OFFICE', event_title,
    'Revisa el pago del pedido ' || order_code || '.', 'pagos', NEW.id);
  RETURN NEW;
END $$;
CREATE TRIGGER panel_payment_notice AFTER UPDATE OF status ON payment
  FOR EACH ROW EXECUTE FUNCTION panel_notify_payment();

CREATE FUNCTION panel_notify_manual_notice() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  conversation UUID;
BEGIN
  IF TG_OP = 'UPDATE' AND NEW.status IS NOT DISTINCT FROM OLD.status THEN RETURN NEW; END IF;
  IF NEW.status = 'STAFF' THEN
    SELECT conversation_id INTO conversation FROM order_conversation_link
      WHERE restaurante_id = NEW.restaurante_id AND order_id = NEW.order_id;
    INSERT INTO panel_notification(restaurante_id, kind, audience, title, body, target_view, target_id)
    VALUES (NEW.restaurante_id, 'MESSAGE_REVIEW', 'OFFICE', 'Aviso al cliente pendiente',
      'Un mensaje del pedido requiere atención del personal.', 'crm', conversation);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER panel_manual_notice AFTER INSERT OR UPDATE OF status ON payment_notification
  FOR EACH ROW EXECUTE FUNCTION panel_notify_manual_notice();
