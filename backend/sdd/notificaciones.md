# Notificaciones del panel

## Propósito y alcance

Mostrar avisos duraderos y en tiempo real de pedidos, derivaciones, mensajes bajo control humano y pagos. El origen incluye WhatsApp y Pruebas RAG. No se envían webhooks HTTP a terceros.

## Fuente y dependencias

- Código: `administracion/NotificationController.java`.
- Persistencia: V29–V32, `panel_notification`, `panel_notification_read`, `panel_notification_hidden` y triggers de negocio.
- Consumidores: shell y sección Notificaciones.

## Contratos y permisos

- `GET /api/v1/notifications?before={id}` devuelve hasta 50 avisos, conteos de leídos y sin leer e ID más reciente.
- `GET /api/v1/notifications/stream?after={id}` mantiene SSE autenticado y permite reanudar.
- `POST /api/v1/notifications/{id}/read` y `POST /api/v1/notifications/read-all` son idempotentes y devuelven 204.
- `DELETE /api/v1/notifications/read` oculta todos los avisos ya leídos para el usuario autenticado, también los de páginas anteriores; es idempotente y devuelve 204. No afecta los no leídos ni las bandejas de otros usuarios.
- ADMIN y CAJA ven avisos del restaurante. COCINA conserva acceso a los avisos `ALL`, pero los eventos vigentes son `OFFICE`, por lo que su bandeja queda vacía. PLATFORM_ADMIN no tiene acceso.

## Validaciones y efectos de estado

- Los triggers crean avisos cuando nace un pedido `PENDING_DECISION`, se abre una derivación, llega un mensaje bajo control humano, o se debe revisar o se resuelve un pago. Avanzar, retroceder o finalizar un pedido no genera aviso.
- V30 limita el trigger de pedidos a inserciones y elimina los avisos `ORDER_STATUS` anteriores junto con sus marcas de lectura. Los estados e historial del pedido permanecen en Pedidos y Cocina.
- V31 elimina el trigger y los avisos anteriores `MESSAGE_REVIEW`. Una comunicación automática fallida sigue creando la tarea de atención humana en CRM mediante `payment_notification.status=STAFF`; no genera aviso adicional en la bandeja.
- V32 guarda los avisos ocultos por usuario. El feed y SSE excluyen esas filas; el evento compartido y las lecturas de otros usuarios se conservan. La FK elimina las marcas ocultas si desaparece el evento.
- La inserción ocurre en la misma transacción de negocio. Marcar leído no altera el negocio.

## Aislamiento, trazabilidad e idempotencia

- Consultas y borrado lógico filtrados por `restaurante_id` del usuario autenticado y audiencia. FKs compuestas impiden lecturas cruzadas.
- Los eventos tienen ID creciente; el cliente deduplica IDs tras reconectar. El texto no incluye contenido de mensajes ni secretos.

## Pruebas

- Migración Flyway en PostgreSQL, prueba de integración de roles, aislamiento, lectura y generación de eventos.

## TBD / exclusiones

- Sin push del sistema operativo, correo ni webhooks a destinos externos.
