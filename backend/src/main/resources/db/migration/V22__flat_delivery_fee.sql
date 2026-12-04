-- Tarifa única por restaurante; las direcciones no se geocodifican en este corte.
ALTER TABLE operation_settings ADD COLUMN delivery_flat_fee NUMERIC(12,2)
  CHECK (delivery_flat_fee IS NULL OR delivery_flat_fee >= 0);
ALTER TABLE conversation_cart ADD COLUMN delivery_fee_snapshot NUMERIC(12,2)
  CHECK (delivery_fee_snapshot IS NULL OR delivery_fee_snapshot >= 0);
UPDATE conversation_cart cc SET delivery_fee_snapshot=dz.fee
FROM delivery_zone dz WHERE cc.restaurante_id=dz.restaurante_id AND cc.delivery_zone_id=dz.id
  AND cc.fulfillment_mode='DELIVERY' AND cc.status IN ('CHECKOUT','SUBMITTED');

-- Mar Azul usa la tarifa ficticia indicada para las pruebas. Otros restaurantes la configuran desde Operación.
UPDATE operation_settings SET delivery_flat_fee=2.00
WHERE restaurante_id='11111111-1111-1111-1111-111111111111';
