# Operación, disponibilidad, zonas y horarios

## Propósito y alcance

Gestiona el control de Dinia, disponibilidad vendible, zonas de entrega y horarios. No crea pedidos ni reservas.

## Fuente y dependencias

- Código: `operacion/OperationController.java`.
- Tablas: `operation_settings`, `availability`, `availability_movement`, `idempotency_operation`, `delivery_zone`, `opening_hours`.
- Consumidor: panel operativo.

## Contratos y permisos

- Consultas: `GET /operation/bot`, `/availability`, `/operation/zones`, `/operation/schedules`, `/operation/delivery-fee`.
- ADMIN: `PUT /admin/operation/bot` con `{enabled}`, `POST /admin/zones`, `POST /admin/schedules`, `PUT /admin/schedules/{id}`, `DELETE /admin/schedules/{id}`, `PUT /admin/operation/delivery-fee` con `{fee}`.
- ADMIN o CAJA: `POST /availability/adjustments` con `Idempotency-Key` UUID.
- Horarios: `day_of_week` va de 0 (domingo) a 6 (sábado), como `EXTRACT(DOW)` de PostgreSQL (confirmado por el equipo el 2026-11-10).
- `PUT /admin/schedules/{id}` recibe `{opensAt,closesAt,closed}` y actualiza solo el intervalo identificado del restaurante autenticado; el día no cambia. Responde el horario actualizado; 404 `SCHEDULE_NOT_FOUND` si falta o pertenece a otro negocio. `POST` y `PUT` rechazan un cierre no posterior a la apertura si `closed=false` (400 `SCHEDULE_INVALID`). Un día cerrado normaliza ambas horas a `00:00`. El agente lee `opening_hours` en cada turno y usa el valor actualizado sin reinicio ni migración.
- `DELETE /admin/schedules/{id}` elimina solo el intervalo propio y devuelve 204; si no existe o pertenece a otro restaurante, 404 `SCHEDULE_NOT_FOUND`. Cuando se elimina el último intervalo de un día, ese día queda sin horario y el agente no toma pedidos ni ofrece retiro para ese día. Sin ningún horario configurado, tampoco admite retiro. Se puede volver a crear un intervalo mediante `POST`; no requiere migración.
- El agente comprueba el día y la hora local actual antes de cambiar un pedido. Un día sin fila, cerrado o fuera de sus intervalos no admite pedidos conversacionales; las consultas de menú y horarios siguen disponibles (`carrito-conversacional.md`). También valida la hora solicitada de retiro. Mar Azul Ficticio solo trae el lunes en la semilla; para probar pedidos otros días hay que agregar horarios en Operación diaria.
- ADMIN o CAJA: `PUT /availability/dishes/{dishId}/sold-out` con cuerpo `{ soldOut }` y `Idempotency-Key` UUID. Marca o quita «agotado» en todas las variantes de un plato propio (crea la fila de disponibilidad sin control de cantidad si faltaba). En una transacción registra la operación idempotente y una fila en `audit_log` (`DISH_SOLD_OUT` o `DISH_SOLD_OUT_CLEARED`, entidad `dish`, usuario y `correlation_id`). No cambia cantidades, reservas ni movimientos. Repetir la clave devuelve el estado sin repetir efectos. Errores: 400 `IDEMPOTENCY_KEY_REQUIRED`, 403 (COCINA) y 404 `DISH_NOT_FOUND` (también para platos de otro restaurante). Responde `{dishId, soldOut, variants}`.

## Validaciones y efectos de estado

- Ajuste requiere variante, motivo y clave de idempotencia; inserta la clave, actualiza solo si `on_hand + delta >= reserved`, quita la marca `sold_out`, activa el control de cantidad (`tracked=true`) y registra movimiento `PANEL` con actor y correlación. Una variante inexistente o de otro restaurante devuelve 400 (no 404).
- Repetir la misma clave devuelve la disponibilidad actual sin aplicar otro movimiento.
- Horario acepta día 0 a 6 y apertura anterior al cierre en intervalos abiertos; las nuevas zonas requieren tarifa decimal no negativa y radio máximo positivo de hasta 200 km. `GET /operation/zones` expone `maxDistanceKm`; zonas históricas sin radio no participan en el cálculo de entrega.
- La tarifa fija de entrega acepta USD de 0 a 100 con hasta dos decimales y se audita. El checkout usa esa tarifa por restaurante; las rutas de zonas siguen disponibles para datos históricos, sin participación en el cálculo actual. Sin tarifa configurada, una entrega no avanza.
- `bot_enabled` controla solo las respuestas automáticas por WhatsApp del restaurante. Desactivarlo deja los mensajes entrantes en CRM para atención humana; activarlo resuelve las derivaciones manuales abiertas que nadie tomó. Los chats ya tomados conservan el control humano. El cambio registra actor, fecha y auditoría `BOT_DISABLED`/`BOT_ENABLED`. No bloquea la creación de pedidos desde otros flujos; los horarios y la disponibilidad siguen rigiendo los pedidos del agente.
- La ventana actual se evalúa en la zona horaria del restaurante, con apertura inclusiva y cierre exclusivo. Si no hay ningún horario configurado, el agente solo ofrece información hasta que se configure uno.

## Pruebas

- `DishSoldOutIntegrationTest` (Testcontainers): CAJA marca y quita «agotado» y `available` cambia; repetir la clave no duplica la auditoría; COCINA recibe 403, otro restaurante 404 y una clave inválida 400.
- `DeliveryFeeIntegrationTest` verifica el valor sintético $2,00, aislamiento entre restaurantes, permisos y validación de la tarifa.
- `ScheduleIntegrationTest` verifica edición, eliminación, permisos, aislamiento, lectura, rango inválido y cierre del día. `OpeningHoursIntegrationTest` comprueba que sin horarios configurados no se aceptan pedidos ni retiro.
- `WhatsAppWebhookIntegrationTest` verifica la desactivación, el aislamiento por restaurante y la atención manual del mensaje entrante.

- Prueba manual de ajuste repetido y reversión sobre datos sintéticos; el saldo quedó restaurado.

## TBD / exclusiones

- Motivo al marcar agotado (requiere migración), cierre excepcional, editar/desactivar zonas, reservas y su liberación atómica.
- **TBD (decisión de tesis):** `Informe/tesis.tex` pide pausar pedidos por separado; por decisión actual del usuario la pantalla solo controla el bot y se retiró la pausa de recepción. ¿Se modifica el informe o se reincorpora una pausa de pedidos en una futura etapa?
