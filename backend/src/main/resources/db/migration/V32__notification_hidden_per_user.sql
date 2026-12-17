-- Ocultar avisos leídos por usuario sin borrar el evento compartido del restaurante.
CREATE TABLE panel_notification_hidden (
  restaurante_id UUID NOT NULL,
  notification_id BIGINT NOT NULL,
  user_id UUID NOT NULL,
  hidden_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (notification_id, user_id),
  FOREIGN KEY (restaurante_id, notification_id) REFERENCES panel_notification(restaurante_id, id) ON DELETE CASCADE,
  FOREIGN KEY (restaurante_id, user_id) REFERENCES app_user(restaurante_id, id)
);
