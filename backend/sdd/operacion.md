# Operación, disponibilidad, zonas y horarios

## Propósito y alcance

Gestiona estado operativo, disponibilidad vendible, zonas de entrega y horarios. No crea pedidos ni reservas.

## Fuente y dependencias

- Código: `operacion/OperationController.java`.
- Tablas: `operation_settings`, `availability`, `availability_movement`, `idempotency_operation`, `delivery_zone`, `opening_hours`.
- Consumidor: panel operativo.

## Contratos y permisos

- Consultas: `GET /operation/settings`, `/availability`, `/operation/zones`, `/operation/schedules`, `/operation/delivery-fee`.
- ADMIN: `PUT /admin/operation/settings`, `POST /admin/zones`, `POST /admin/schedules`, `PUT /admin/operation/delivery-fee` con `{fee}`.
- ADMIN o CAJA: `POST /availability/adjustments` con `Idempotency-Key` UUID.
- Horarios: `day_of_week` va de 0 (domingo) a 6 (sábado), como `EXTRACT(DOW)` de PostgreSQL (confirmado por el equipo el 2026-11-10).
- El agente usa estos horarios para validar la hora de retiro: si el restaurante tiene horarios, un día sin fila o cerrado no admite retiros (`carrito-conversacional.md`). Mar Azul Ficticio solo trae el lunes en la semilla; para probar otros días hay que agregar horarios en Operación diaria.
- ADMIN o CAJA: `PUT /availability/dishes/{dishId}/sold-out` con cuerpo `{ soldOut }` y `Idempotency-Key` UUID. Marca o quita «agotado» en todas las variantes de un plato propio (crea la fila de disponibilidad sin control de cantidad si faltaba). En una transacción registra la operación idempotente y una fila en `audit_log` (`DISH_SOLD_OUT` o `DISH_SOLD_OUT_CLEARED`, entidad `dish`, usuario y `correlation_id`). No cambia cantidades, reservas ni movimientos. Repetir la clave devuelve el estado sin repetir efectos. Errores: 400 `IDEMPOTENCY_KEY_REQUIRED`, 403 (COCINA) y 404 `DISH_NOT_FOUND` (también para platos de otro restaurante). Responde `{dishId, soldOut, variants}`.

## Validaciones y efectos de estado

- Ajuste requiere variante, motivo y clave de idempotencia; inserta la clave, actualiza solo si `on_hand + delta >= reserved`, quita la marca `sold_out`, activa el control de cantidad (`tracked=true`) y registra movimiento `PANEL` con actor y correlación. Una variante inexistente o de otro restaurante devuelve 400 (no 404).
- Repetir la misma clave devuelve la disponibilidad actual sin aplicar otro movimiento.
- Horario acepta día 0 a 6; las nuevas zonas requieren tarifa decimal no negativa y radio máximo positivo de hasta 200 km. `GET /operation/zones` expone `maxDistanceKm`; zonas históricas sin radio no participan en el cálculo de entrega.
- La tarifa fija de entrega acepta USD de 0 a 100 con hasta dos decimales y se audita. El checkout usa esa tarifa por restaurante; las rutas de zonas siguen disponibles para datos históricos, sin participación en el cálculo actual. Sin tarifa configurada, una entrega no avanza.
- Pausa de recepción registra usuario y fecha.

## Pruebas

- `DishSoldOutIntegrationTest` (Testcontainers): CAJA marca y quita «agotado» y `available` cambia; repetir la clave no duplica la auditoría; COCINA recibe 403, otro restaurante 404 y una clave inválida 400.
- `DeliveryFeeIntegrationTest` verifica el valor sintético $2,00, aislamiento entre restaurantes, permisos y validación de la tarifa.

- Prueba manual de ajuste repetido y reversión sobre datos sintéticos; el saldo quedó restaurado.

## TBD / exclusiones

- Motivo al marcar agotado (requiere migración), cierre excepcional, editar/desactivar zonas u horarios, reservas y su liberación atómica.
