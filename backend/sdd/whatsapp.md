# Integración WhatsApp Business

## Propósito y alcance

Recibe eventos de WhatsApp Cloud API, valida su autenticidad, deduplica mensajes entrantes, los asocia al restaurante configurado y envía respuestas de texto. El primer corte usa el número público de prueba de Meta y no incorpora un número de producción.

## Fuente y dependencias

- Código: `whatsapp/WhatsAppWebhookController`, `WhatsAppWebhookService`, `WhatsAppSignatureVerifier`, `MetaWhatsAppMessageSender`, `WhatsAppProperties`, `agente/ConversationAgentLoop`, `agente/ConversationIntentService` (solo en modo temporal `legacy`), `ConversationResponseService` y `ConversationCartService`.
- Tablas o migraciones: `whatsapp_channel`, columnas externas de `conversation` y estado de agente en `conversation_message` (V15).
- Consumidores: Meta Webhooks, `agente/ConversationResponseService` (que aplica las reglas previas y delega en `ConversationAgentService`) y CRM.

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
- Mensajes no textuales crean derivación humana. Las alergias se derivan antes del modelo por `ConversationResponseService`, compartido con el canal privado de Pruebas RAG. Una conversación con control `HUMAN` conserva el mensaje, marca `SKIPPED` y no invoca al agente.
- Para un pedido inequívoco, el webhook reutiliza el checkout conversacional: recibe modalidad, nombre y dirección u hora de retiro, juntos o por pasos. La entrega usa la tarifa fija del restaurante sin geocodificación ni pregunta de zona. Obtiene el teléfono del remitente, muestra resumen con el total del servidor y crea la solicitud solo tras «confirmar». Una edición de un ingrediente permitido actualiza la unidad existente.
- El flujo compartido pregunta primero entrega o retiro; después pide los datos correspondientes en una respuesta y acepta frases habituales. Una rectificación explícita de los platos sustituye el carrito sin conservar unidades anteriores.
- Una pregunta sobre ingredientes retirables se responde antes de interpretar un pedido o avanzar el checkout; no añade unidades al carrito ni depende del modelo para listar las opciones autorizadas.
- Los mensajes de texto comparten el intérprete estructurado con Pruebas RAG. La IA propone una acción; el backend valida platos, ingredientes, estado y confirmación antes de mutar el carrito. Alergias y control humano tienen prioridad sobre la interpretación.
- El flujo compartido reconoce «quitarle la yuca» como exclusión de un extra opcional y puede agregar otro producto mencionado en la misma frase. Una aceptación afirmativa de una oferta previa del agente para consultar una personalización no verificada abre una derivación y deja el chat bajo control `HUMAN`.
- Las respuestas enviadas se guardan como `AGENT` con el identificador devuelto por Meta.

## Aislamiento, trazabilidad e idempotencia

- Toda operación usa el `restaurante_id` resuelto por el número receptor, no un valor suministrado por el remitente.
- La firma se compara en tiempo constante y ningún secreto se guarda en PostgreSQL ni en el repositorio.
- Mensaje entrante, conversación, cliente, derivación y respuesta conservan identificadores externos y `correlation_id`.

## Pruebas

- `WhatsAppSignatureVerifierTest`: token, HMAC sobre cuerpo exacto y firma mal formada.
- `WhatsAppWebhookIntegrationTest`: desafío público, rechazo de firma, persistencia, respuesta y deduplicación, derivación por alergia sin modelo, ciclo con funciones que envía solo la respuesta y enlaza la traza, y reintento tras un fallo del proveedor sin repetir la función ya aplicada.

## TBD / exclusiones

- Número real, suscripción de la cuenta de WhatsApp Business, publicación, token permanente y alojamiento HTTPS estable.
- Estados de entrega, plantillas, adjuntos y reintento manual de filas `REVIEW_REQUIRED`.
