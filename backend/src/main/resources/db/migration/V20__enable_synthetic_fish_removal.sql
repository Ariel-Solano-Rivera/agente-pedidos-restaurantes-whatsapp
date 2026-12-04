-- Corrige exclusivamente la opción ficticia del Encebollado de Mar Azul.
UPDATE removable_ingredient
SET removable = true
WHERE id = '11111111-1111-1111-1111-111111111602'
  AND restaurante_id = '11111111-1111-1111-1111-111111111111'
  AND dish_id = '11111111-1111-1111-1111-111111111301'
  AND name = 'Pescado';
