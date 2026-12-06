# Pruebas privadas RAG

## Propósito y alcance

Permite a una cuenta ADMIN comprobar el agente conversacional y la recuperación del menú antes de disponer de un canal oficial de WhatsApp. El canal es interno: crea conversaciones de prueba persistentes y nunca llama a Meta ni a WhatsApp.

## Fuente y dependencias

- Código: `agente/RagTestChatController`, `ConversationAgentLoop`, `ConversationIntentService` (solo en modo temporal `legacy`), `ConversationResponseService`, `ConversationAgentService` y `menurag/MenuRagService`.
- Tablas existentes: `customer`, `conversation`, `conversation_message`, `human_handoff`, `audit_log` y el carrito conversacional V18–V19.
- Consumidor: `frontend/src/features/pruebas-rag/RagTestPage.tsx`; el hilo también puede abrirse en el CRM.

## Contratos y permisos

- Solo ADMIN: `POST /admin/rag-test/conversations` crea un hilo y devuelve su estado; `GET /admin/rag-test/conversations/{id}` lo consulta; `POST /admin/rag-test/conversations/{id}/messages` recibe `{body}` de 1 a 2000 caracteres y devuelve el hilo actualizado.
- Cada hilo crea un cliente sintético `Cliente de prueba RAG` con teléfono `RAG-<uuid>`, `external_channel=NULL` y control inicial `AGENT`.
- El envío usa `ConversationAgentLoop`, el mismo ciclo con funciones de WhatsApp. Cada mensaje `AGENT` del estado incluye `trace` con modelo, vueltas, funciones (`name`, `code`, `ok`, `durationMs`) y tokens de entrada, en caché, de salida y de razonamiento, leídos de `agent_turn` y `agent_tool_call` del mismo restaurante. No incluye argumentos ni datos personales; los mensajes sin modelo, como la derivación por alergia, llevan `trace=null`.
- Antes del paso c, el envío usaba `ConversationIntentService` para elegir consulta, carrito o checkout mediante una decisión estructurada de IA; comparte hechos RAG, historial, límites y derivación determinista por alergias con WhatsApp. El contrato HTTP no cambia.
- Si el cliente expresa un pedido inequívoco, el mismo chat puede completar modalidad, nombre, dirección u hora de retiro en una sola respuesta etiquetada, o seguir por pasos. La entrega usa la tarifa fija configurada; su teléfono sintético ya está asociado a la conversación y no se vuelve a pedir. Las ediciones de un ingrediente permitido modifican una unidad existente.
- El chat pregunta la modalidad antes de los datos, admite respuestas naturales y refleja rectificaciones del carrito; las preguntas de información como «quiero saber qué tiene» no agregan unidades.
- Un saludo breve muestra todas las opciones vendibles verificadas. La repregunta «¿y el encebollado?» consulta ese plato y deja el carrito intacto.
- Una pregunta sobre opciones retirables tiene prioridad sobre agregar al carrito y sobre el checkout. Preguntar con «quiero personalizar» o «quiero editar» devuelve los ingredientes permitidos del plato sin crear otra unidad; después se puede dar una orden concreta como «un encebollado sin cebolla».

## Validaciones y efectos de estado

- Solo se acepta un hilo propio del restaurante cuyo cliente tenga el prefijo `RAG-`; otro identificador devuelve 404 `RAG_TEST_CONVERSATION_NOT_FOUND`.
- Un mensaje entra como `CUSTOMER` con `PROCESSING`; una respuesta se guarda como `AGENT` y el mensaje queda `RESPONDED`. Un fallo queda `FAILED_RETRYABLE`.
- Ante alergias se crea o conserva una derivación abierta, el hilo pasa a `HUMAN`, se guarda la respuesta segura y no se llama al modelo. Mensajes posteriores quedan `SKIPPED` hasta iniciar otra prueba.
- «Agregar una limonada y quitarle la yuca al encebollado» procesa la bebida y la condición del extra en el mismo turno. Si el extra no se había añadido, el agente explica ese hecho sin ofrecer consulta humana. Si una respuesta previa ofreció explícitamente consultar otra personalización, una aceptación breve del cliente crea una derivación `OPEN`, pasa el hilo a `HUMAN` y los siguientes mensajes quedan `SKIPPED`.

## Aislamiento, trazabilidad e idempotencia

- Todas las lecturas y escrituras filtran `restaurante_id`. El teléfono sintético cabe en el límite de 40 caracteres y no coincide con datos de personas.
- Registra `RAG_TEST_STARTED`, `RAG_TEST_MESSAGE` y `RAG_TEST_REPLY` en `audit_log`. Este canal no acepta ni utiliza tokens de Meta.

## Pruebas

- `RagTestChatIntegrationTest` cubre, con el ciclo con funciones y un modelo guionado: acceso ADMIN y rechazo a CAJA, el mismo agente sin llamar a WhatsApp y con el menú de un solo restaurante, la alergia sin modelo con los mensajes siguientes `SKIPPED`, la confirmación desde el formulario del carrito, la retirada de un extra ya agregado con `editar_unidad` y la derivación tras aceptar una consulta.
- `AgentConversationCasesIntegrationTest` recorre por este endpoint los 10 casos acordados; `ConversationAgentLoopIntegrationTest` cubre el ciclo y la traza. El guion manual está en `docs/guion-prueba-agente.md`.

## TBD / exclusiones

- No representa un canal para clientes finales ni sustituye la suscripción oficial de una app al WABA. El mismo checkout ya se reutiliza desde el webhook; quedan pendientes la suscripción/configuración oficial y el número de producción.
