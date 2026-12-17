# CRM: conversaciones y clientes

## Propósito y alcance

Permite a ADMIN y CAJA revisar conversaciones recibidas desde WhatsApp o generadas en Pruebas RAG, ver el hilo y la ficha del cliente, y responder como personal cuando tienen el control de una derivación. Reutiliza la toma y liberación de control de `intervencion-humana.md`. Una respuesta STAFF a un chat WhatsApp se envía por Meta desde el número receptor; en Pruebas RAG permanece local.

## Fuente y dependencias

- Código: `intervencion/CrmController.java`; contrato interno `pedidos/OrderReportingService.customerHistory` para los pedidos del cliente.
- Tablas o migraciones: `customer`, `conversation` (`customer_id`, `control_mode`, `whatsapp_phone_number_id`), `conversation_message` (`delivery_status`), `human_handoff`, `idempotency_operation` y `audit_log` (V12, V24). El panel consulta también `order_conversation_link`, `customer_order` y `payment` (V25).
- Consumidores: `frontend/src/features/crm/CrmPage.tsx`.

## Contratos y permisos

- Todas las rutas: ADMIN o CAJA (COCINA 403).
- `GET /crm/conversations?tab=ALL|PENDING|MINE|AI|HUMAN|RESOLVED&q&page&size` devuelve `{items, page, size, total}`, ordenado por último mensaje (más reciente primero).
  - `PENDING`: último autor `CUSTOMER` o `pendingAction` presente; `HUMAN`: `control_mode='HUMAN'`; `MINE`: control humano asignado a la cuenta autenticada; `AI`: control `AGENT` y último autor `AGENT`; `RESOLVED`: última derivación de la conversación con estado `RESOLVED`; `ALL`: sin filtro de estado.
  - Cada ítem: `id`, `customerId`, `customerName`, `phone`, `controlMode`, `externalChannel`, `awaitingReply`, `pendingAction`, `lastAuthor`, `lastMessage`, `lastMessageAt` y `handoff {id, status, reason, context, assignee, mine}`.
  - `handoff` es la derivación no resuelta más reciente o, si no hay, la última resuelta.
- `GET /crm/conversations/metrics` devuelve `{total, mine, requiresAttention, attendedByAi, humanControl, resolvedHandoffs}` para el restaurante autenticado.
  - Cuenta una vez cada conversación por filtro, sin búsqueda ni paginación. `total` corresponde a `ALL` y `mine` a `MINE` para la cuenta autenticada. Los demás aplican las condiciones de `PENDING`, `AI`, `HUMAN` y `RESOLVED`. `resolvedHandoffs` no representa «resueltos hoy»: `human_handoff` no conserva una fecha de resolución.
- `GET /crm/conversations/{id}` devuelve `{conversation, canReply, botEnabled, messages[], customer, linkedOrders[], cart}`. `cart` contiene el carrito vigente de esa conversación con unidades, personalizaciones, modalidad, datos de entrega y totales, o `null` si nunca se abrió uno. Se lee sin crear filas ni modificar el carrito; solo se devuelve tras comprobar que la conversación pertenece al restaurante autenticado.
  - Cada mensaje incluye `mediaType` (`image/jpeg`, `image/png`, `application/pdf` o `null`). `GET /crm/conversations/{id}/messages/{messageId}/media` devuelve el binario privado del mensaje para ADMIN/CAJA, limitado por restaurante y conversación, con `Cache-Control: no-store`; 404 si no existe.
  - `linkedOrders` contiene `{id, status, pendingAction}` solo de pedidos asociados al hilo y al restaurante. Primero aparecen los que necesitan una acción, con los más recientes primero dentro de cada grupo. El resumen toma la acción pendiente más reciente, o nulo.
  - `ORDER` indica una decisión pendiente. En pedidos aceptados, en preparación, listos o completados, `CASH` identifica efectivo pendiente y `TRANSFER` una transferencia por verificar. La consulta conserva una fila por conversación y no modifica pedidos ni pagos. Las decisiones siguen en los controladores de Pedidos y Pagos.
  - `messages` va en orden cronológico, con `authorType` (`CUSTOMER|AGENT|STAFF`), `authorEmail` del personal y `deliveryStatus` (`PENDING|SENT|FAILED|null`).
  - `customer` incluye `{id, name, phone, since, history {orders, completed, completedAmount, recent[10]}}`.
- `POST /crm/conversations/{id}/messages`: cabecera `Idempotency-Key` y cuerpo `{body}` (1 a 2000 caracteres; se recorta). Crea un `STAFF`; para WhatsApp lo envía a Meta con `whatsapp_phone_number_id` y `external_thread_id`, y devuelve 201 con `deliveryStatus=SENT` cuando Meta acepta. En el canal local devuelve 201 con `deliveryStatus=null`. Repetir la clave devuelve el mismo mensaje; si quedó `FAILED`, reintenta el envío.
- Tomar o liberar el control usa `POST /handoffs/{id}/claim|release` (ver `intervencion-humana.md`).

## Validaciones y efectos de estado

- **Por contestar** se calcula y no se guarda: el último mensaje de la conversación es del cliente (`CUSTOMER`). Responder como `STAFF` desactiva `awaitingReply`. El chat sigue en Pendientes si requiere una acción sobre un pedido.
- **Con control humano** muestra las conversaciones con `control_mode='HUMAN'`; **Mis chats** añade que la derivación esté asignada a la persona autenticada.
- La búsqueda `q` (hasta 80 caracteres) compara nombre y teléfono sin distinguir mayúsculas, además de los dígitos del teléfono; escapa `%` y `_`.
- Responder exige, dentro de la transacción y con la conversación bloqueada (`FOR UPDATE`), que `control_mode='HUMAN'` y que exista una derivación `IN_PROGRESS` asignada al usuario. Si no, devuelve 409 `CONTROL_REQUIRED`.
- El envío usa la exclusión por conversación del agente para ordenar la respuesta del personal con los mensajes entrantes. Una ruta de WhatsApp sin número receptor o destinatario registrado devuelve 409 `WHATSAPP_CHANNEL_UNKNOWN`. El adaptador de Meta puede rechazar texto libre fuera de su ventana permitida; el mensaje queda `FAILED` para reintento con la misma clave.
- Errores: 400 `FILTER_INVALID`, `IDEMPOTENCY_KEY_REQUIRED`, `VALIDATION`; 403 `FORBIDDEN`; 404 `CONVERSATION_NOT_FOUND`; 409 `CONTROL_REQUIRED`.

## Aislamiento, trazabilidad e idempotencia

- Toda consulta filtra `restaurante_id`, y las claves foráneas compuestas de V12 impiden vincular conversaciones, mensajes, clientes o pedidos de otro restaurante.
- Cada respuesta registra el mensaje con `author_user_id` y `correlation_id`, y una entrada `CRM_STAFF_REPLY` en `audit_log`.
- `idempotency_operation` (`CRM_REPLY:{id}`) guarda el id del mensaje en `result_reference`.
- `conversation_message.external_message_id` es único por restaurante y deduplica mensajes entrantes y salientes de WhatsApp; V15 conserva además el estado de procesamiento del mensaje entrante. `SENT` significa aceptación por Meta, no entrega al dispositivo. Una caída después de que Meta acepta pero antes de persistir `SENT` puede duplicar el envío en un reintento: límite pendiente de resolver con una estrategia de entrega confirmada.
- Las conversaciones del canal privado de pruebas se distinguen por un teléfono sintético que empieza con `RAG-`; su `external_channel` es nulo y nunca representan un contacto real ni habilitan una llamada a Meta.

## Pruebas

- `ConversationPaymentIntegrationTest` verifica el vínculo del pedido con el chat, el aislamiento entre restaurantes y los cambios de acción pendiente durante el cobro y la revisión de comprobantes.

- `CrmIntegrationTest` (Testcontainers):
  - pestañas calculadas (`MINE`, `AI` y `RESOLVED` incluidas), métricas, búsqueda por dígitos, COCINA 403 y pestaña inválida;
  - responder sin control (409), tomar el control dos veces sin efecto, otra persona no puede tomarlo (`HANDOFF_TAKEN`), respuesta idempotente que sale de «por contestar», liberar ajeno (`HANDOFF_NOT_HELD`) y auditoría;
  - ficha del cliente con pedidos del mismo restaurante;
  - aislamiento con Sierra Verde (404 al leer, tomar y responder).

## TBD / exclusiones

- **TBD:** plantillas para responder fuera de la ventana de texto libre y reconciliación de estados con webhooks de entrega.
- **TBD:** ¿puede el personal tomar el control de una conversación que no tiene derivación? Hoy solo se toma a través de una derivación.
- Fusión de clientes duplicados y normalización de teléfonos (hoy la unicidad es por texto exacto); notas internas; asignación o reasignación de conversaciones.
- Adjuntos, reacciones o emojis, respuestas rápidas, filtros por canal/contenido y eventos en tiempo real (el panel consulta cada 20 s).


## Pedido despachado (2026-12-14)

`DISPATCHED` cuenta como pedido aceptado para acciones de pago vinculadas al hilo. El panel muestra el estado vigente recibido de Pedidos.
