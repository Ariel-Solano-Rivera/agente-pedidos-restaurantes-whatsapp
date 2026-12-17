# Integración WhatsApp Business

## Reinicio de chat (2026-12-17)

«reiniciar conversación» y «empezar de cero» reinician el contexto de Dinia y el carrito del mismo número, sin borrar la conversación del CRM ni pedidos/pagos históricos. El comando también resuelve una derivación `OPEN` sin responsable. Si un empleado ya la tomó (`IN_PROGRESS`), el mensaje queda para atención humana; el cliente puede repetir el comando cuando se libere. Con Dinia apagada rige la atención manual. Mensajes duplicados no repiten el efecto.

## Canal de pruebas Kapso (2026-12-17)

La descarga de medios acepta identificadores opacos seguros del sandbox y prefiere `download_url` del proxy cuando está presente; registra solo clase de error o estado HTTP, sin URL ni credencial. Los archivos recibidos válidos se conservan por mensaje en `conversation_media` antes de intentar asociarlos al pago. Si falla la descarga, la derivación indica que no se recibió la imagen; si falla la asociación, la imagen permanece visible en CRM. Una foto antigua que falló antes de V33 debe reenviarse.

El número sandbox `597907523413541` usa el proxy Cloud API de Kapso con `X-API-Key`; el número configurado para Meta directo sigue usando su token y su callback actuales. `RoutingWhatsAppMessageSender` elige el proveedor por el identificador del número receptor para respuestas automáticas, botones, avisos de pago y mensajes STAFF. `KapsoWhatsAppMediaClient` resuelve comprobantes mediante el proxy y descarga únicamente desde hosts HTTPS permitidos, con límite de 5 MB.

Kapso se configura con un webhook del número sandbox hacia `POST /webhooks/kapso`, formato Kapso v2 y solo `whatsapp.message.received`; también se conserva el reenvío raw Meta si está disponible. El endpoint público exige `X-Webhook-Signature`, un HMAC-SHA256 hexadecimal sin prefijo, calculado con `KAPSO_WEBHOOK_SECRET` sobre los bytes recibidos. Para Kapso v2, `X-Webhook-Event` selecciona únicamente los mensajes recibidos; otros eventos se reconocen sin respuesta. El parser admite mensajes individuales o lotes `batch/data`, lee `phone_number_id` del nivel superior, el remitente y nombre de la conversación y el contenido de `message`, incluidos botones y metadatos de comprobantes; ignora mensajes pasivos. Rechaza una firma inválida con 401 `KAPSO_SIGNATURE_INVALID`, un payload no legible con 400 `WHATSAPP_PAYLOAD_INVALID` y otro número receptor con 400 `KAPSO_PHONE_MISMATCH`. No usa el desafío GET de Meta. Los mensajes auténticos pasan por la misma deduplicación, agente, carrito, control humano y CRM. El restaurante del sandbox se fija mediante `KAPSO_RESTAURANT_ID`; nunca lo decide el webhook.

Configuración local: `KAPSO_PHONE_NUMBER_ID`, `KAPSO_RESTAURANT_ID`, `KAPSO_API_KEY`, `KAPSO_WEBHOOK_SECRET` y, opcionalmente, `KAPSO_API_VERSION` (por defecto `v24.0`). Sin clave o secreto, Kapso no puede enviar ni aceptar webhooks. La cuenta de Meta, sus claves y su callback no se modifican. El sandbox solo admite destinatarios con sesión de prueba activa y no permite plantillas. **Pendiente de prueba en vivo:** comprobar el envío de comprobantes desde el sandbox con una API key y un webhook configurados por el propietario.

## Botón de confirmación (2026-12-14)

Si Dinia respondió con el total de un carrito completo en `CHECKOUT` y el texto cabe en 1024 caracteres junto con la indicación inicial, el servidor antepone «Para confirmar, pulsa el botón «Confirmar pedido» de este mensaje.» y envía ese resumen mediante Cloud API como `interactive.type=button`, con una sola respuesta «Confirmar pedido». Si es más largo, envía el resumen como texto sin mencionar un botón ausente y sigue aceptando «confirmo». El ID opaco `CONFIRM_ORDER:<UUID>` identifica el mensaje local que mostró el resumen; no contiene datos del cliente. Se usa dentro de la conversación iniciada por el cliente, sin plantilla. El envío y su identificador externo se guardan como una sola respuesta `AGENT` y la huella se marca solo tras el envío correcto.

El webhook verifica HMAC, número receptor, restaurante e idempotencia como para texto. `interactive.button_reply.id` se vincula al resumen guardado y a la huella vigente antes de llamar a `confirmar_pedido`; esta función vuelve a comprobar el horario. Botones antiguos, modificados o repetidos no crean otro pedido. En control humano o con Dinia apagada no hay respuesta automática. La pulsación se conserva en CRM como «Confirmar pedido» y la respuesta comunica el código y `PENDING_DECISION`; «confirmo» escrito sigue disponible. Otros tipos interactivos conservan la derivación existente.

## Comprobantes y avisos de pago (2026-12-11)

El webhook autenticado acepta imagen o documento con identificador de media, conserva el mensaje y descarga el archivo mediante Graph con token del servidor; valida host HTTPS de Meta, tipo real y hasta 5 MB. Tras aceptar una transferencia, el aviso muestra todas las cuentas del restaurante junto al importe y la solicitud de adjuntar el comprobante directamente. `PaymentWorkflowService` lo asocia al pedido aceptado del cliente y al intento vigente; si hay varios pedidos solicita el código. Un texto «pago realizado» se procesa mediante la función del agente. El aviso textual es opcional. El archivo válido del intento vigente deja el pago en `PENDING_VERIFICATION` para revisión humana. La aceptación/rechazo del pedido y la revisión del pago envían avisos por el mismo número receptor; ante fallo de envío o atención manual se genera tarea `STAFF` y derivación, sin revertir la decisión del pedido.

## Propósito y alcance

Recibe eventos de WhatsApp Cloud API, valida su autenticidad, deduplica mensajes entrantes, los asocia al restaurante configurado y envía respuestas de texto. La prueba puede usar el número de Meta directo o el sandbox de Kapso; todavía no incorpora un número de producción.

## Fuente y dependencias

- Código: `whatsapp/WhatsAppWebhookController`, `WhatsAppWebhookService`, `WhatsAppSignatureVerifier`, `MetaWhatsAppMessageSender`, `WhatsAppProperties`, `agente/ConversationAgentLoop`, `ConversationResponseService` y `ConversationCartService`.
- Tablas o migraciones: `whatsapp_channel`, columnas externas de `conversation` y estado de agente en `conversation_message` (V15), número receptor por conversación y estado de envío manual (V24).
- Consumidores: Meta Webhooks, `agente/ConversationAgentLoop` (que aplica primero la derivación por alergias de `ConversationResponseService`) y CRM.

## Contratos y permisos

- `GET /webhooks/whatsapp` es público: acepta `hub.mode`, `hub.verify_token` y `hub.challenge`; devuelve el desafío solo con modo `subscribe` y token exacto.
- `POST /webhooks/whatsapp` es público únicamente a nivel HTTP: exige `X-Hub-Signature-256=sha256(...)` calculada sobre los bytes originales con `META_APP_SECRET`.
- Solo procesa cambios del campo `messages`; estados y otros cambios se reconocen sin crear mensajes.
- Configuración por entorno: `WHATSAPP_VERIFY_TOKEN`, `META_APP_SECRET`, `WHATSAPP_ACCESS_TOKEN`, `WHATSAPP_PHONE_NUMBER_ID`, `WHATSAPP_BUSINESS_ACCOUNT_ID`, `WHATSAPP_RESTAURANT_ID` y versión de Graph API.

## Validaciones y efectos de estado

- Resuelve el restaurante primero desde `whatsapp_channel`; para la demostración admite la asociación única declarada por variables de entorno. Un número desconocido devuelve `WHATSAPP_CHANNEL_NOT_FOUND`.
- Normaliza el remitente a teléfono con prefijo `+`, actualiza o crea el cliente y reutiliza una conversación por `(restaurante_id, WHATSAPP, remitente)`.
- Inserta el mensaje `CUSTOMER` con `external_message_id`; el índice único evita repetir efectos. `FAILED_RETRYABLE` puede reclamar de nuevo el procesamiento; `REVIEW_REQUIRED` nunca se reenvía automáticamente porque el resultado externo podría ser incierto.
- Un mensaje de texto pasa por `ConversationAgentLoop`, el mismo ciclo con funciones de Pruebas RAG. La traza de funciones y tokens se enlaza a la respuesta guardada y nunca se envía al cliente.
- La primera respuesta del agente en cada conversación presenta a Dinia como «tu mesera virtual», incluida la respuesta segura de una derivación inmediata por alergia. En respuestas posteriores no repite la presentación.
- Mensajes no textuales crean derivación humana. Las alergias se derivan antes del modelo por `ConversationResponseService`, compartido con el canal privado de Pruebas RAG. Una conversación con control `HUMAN` conserva el mensaje, marca `SKIPPED` y no invoca al agente.
- Cuando el personal libera la derivación con Dinia activa, el siguiente mensaje vuelve al agente con el estado resuelto y la última respuesta `STAFF` como contexto. Con Dinia desactivada, cada mensaje entrante se guarda en CRM y genera una derivación abierta si no existía; no se llama al modelo ni se envía respuesta automática. El personal toma el control y responde desde CRM usando el mismo número receptor. No se permite liberar hacia IA mientras Dinia esté apagada.
- El pedido, los datos de entrega o retiro y la confirmación se resuelven con las mismas funciones del agente que en Pruebas RAG; el teléfono se toma del cliente de la conversación y nunca se pide por chat. El mismo número puede hacer otro pedido después de enviar uno: agregar platos abre un pedido nuevo.
- El horario actual del restaurante también rige este canal: fuera de los intervalos registrados Dinia informa que no recibe pedidos ahora y puede seguir dando información del menú y los horarios; las funciones de pedido quedan rechazadas sin cambiar el carrito.
- Los mensajes de una misma conversación se procesan en orden: el turno completo, desde el control humano hasta guardar la respuesta, espera al anterior.
- Las respuestas enviadas se guardan como `AGENT` con el identificador devuelto por Meta.

## Aislamiento, trazabilidad e idempotencia

- Toda operación usa el `restaurante_id` resuelto por el número receptor, no un valor suministrado por el remitente.
- La firma se compara en tiempo constante y ningún secreto se guarda en PostgreSQL ni en el repositorio.
- Mensaje entrante, conversación, cliente, derivación y respuesta conservan identificadores externos y `correlation_id`.

## Pruebas

- `WhatsAppSignatureVerifierTest`: token, HMAC sobre cuerpo exacto y firma mal formada.
- `KapsoWebhookControllerTest` cubre firma, payload raw Meta, evento Kapso v2 y lote. `WhatsAppWebhookIntegrationTest` persiste mensajes de ambos formatos Kapso con deduplicación, además del desafío Meta, rechazo de firma, respuesta, derivación por alergia, ciclo con funciones, reintento, botón interactivo y modo manual.

## TBD / exclusiones

- Número real, suscripción de la cuenta de WhatsApp Business, publicación, token permanente y alojamiento HTTPS estable.
- Confirmación de entrega al dispositivo, plantillas, adjuntos y reintento manual de filas `REVIEW_REQUIRED`.
