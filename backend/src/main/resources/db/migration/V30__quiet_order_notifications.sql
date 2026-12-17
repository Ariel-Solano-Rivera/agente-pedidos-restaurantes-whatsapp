-- Los cambios de estado se consultan en Pedidos y Cocina; la bandeja avisa solo del pedido nuevo por aceptar.
DROP TRIGGER panel_order_notice ON customer_order;
CREATE TRIGGER panel_order_notice AFTER INSERT ON customer_order
  FOR EACH ROW EXECUTE FUNCTION panel_notify_order();

-- Retirar el ruido generado antes de esta migración, incluidas las marcas de lectura asociadas.
DELETE FROM panel_notification WHERE kind = 'ORDER_STATUS';
