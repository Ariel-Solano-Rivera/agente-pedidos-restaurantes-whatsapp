-- La cobertura usa distancia aproximada en línea recta desde un origen del restaurante.
ALTER TABLE restaurant ADD COLUMN delivery_latitude NUMERIC(9,6);
ALTER TABLE restaurant ADD COLUMN delivery_longitude NUMERIC(9,6);
ALTER TABLE restaurant ADD CONSTRAINT restaurant_delivery_coordinates_pair CHECK (
  (delivery_latitude IS NULL AND delivery_longitude IS NULL) OR
  (delivery_latitude BETWEEN -90 AND 90 AND delivery_longitude BETWEEN -180 AND 180)
);
ALTER TABLE delivery_zone ADD COLUMN max_distance_km NUMERIC(7,2);
ALTER TABLE delivery_zone ADD CONSTRAINT delivery_zone_max_distance_positive CHECK (max_distance_km IS NULL OR max_distance_km > 0);

-- Solo el restaurante sintético tiene origen y cobertura de demostración.
UPDATE restaurant SET delivery_latitude=-2.897400, delivery_longitude=-79.004500
WHERE id='11111111-1111-1111-1111-111111111111';
UPDATE delivery_zone SET max_distance_km=5.00
WHERE id='11111111-1111-1111-1111-111111111901'
  AND restaurante_id='11111111-1111-1111-1111-111111111111';
