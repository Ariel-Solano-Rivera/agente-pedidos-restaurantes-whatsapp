-- La tarea para que el personal escriba al cliente sigue en el CRM;
-- no necesita una segunda notificación en la bandeja.
DROP TRIGGER panel_manual_notice ON payment_notification;
DROP FUNCTION panel_notify_manual_notice();

-- Quitar también los avisos anteriores y sus lecturas asociadas.
DELETE FROM panel_notification WHERE kind = 'MESSAGE_REVIEW';
