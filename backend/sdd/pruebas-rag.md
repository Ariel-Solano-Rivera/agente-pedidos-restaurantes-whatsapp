# Pruebas privadas RAG

## Botón de confirmación (2026-12-14)

`GET` y `POST` de conversación incluyen `confirmationMessageId` cuando el carrito está completo en `CHECKOUT`, la huella coincide con el resumen que mostró Dinia y el control es `AGENT`; en otro caso es `null`. Si el mensaje cabe en 2000 caracteres junto con la indicación, el resumen empieza con «Para confirmar, pulsa el botón «Confirmar pedido» de este mensaje.». `POST /admin/rag-test/conversations/{id}/confirm-button` recibe `{summaryMessageId: UUID}` y registra la pulsación `CUSTOMER` y el resultado `AGENT` sin llamar al modelo ni a Meta. Comprueba el mismo resumen, horario y función `confirmar_pedido` que WhatsApp, con aislamiento por restaurante y conversación. Un botón antiguo no crea pedido, una repetición no duplica, y en control humano la pulsación queda `SKIPPED`. El formulario manual anterior permanece.

## Prueba del pago (2026-12-11)

El chat de prueba muestra el mismo recordatorio final de pago pendiente que WhatsApp aunque el cliente pregunte por otro tema; desaparece después de confirmar el pago.

ADMIN puede adjuntar PNG, JPEG o PDF de hasta 5 MB a la conversación privada por `POST /admin/rag-test/conversations/{id}/payment-receipt`; el archivo queda privado y el chat muestra su recepción. Una transferencia aceptada muestra todas las cuentas en un solo mensaje. El adjunto válido basta para enviar a revisión en Pagos. «Pago realizado» es opcional. Se conserva el sondeo del hilo sin Meta y la confirmación manual.

## Propósito y alcance

Permite a una cuenta ADMIN comprobar el agente conversacional y la recuperación del menú antes de disponer de un canal oficial de WhatsApp. El canal es interno: crea conversaciones de prueba persistentes y nunca llama a Meta ni a WhatsApp.

## Fuente y dependencias

- Código: `agente/RagTestChatController`, `ConversationAgentLoop`, `ConversationResponseService` y `menurag/MenuRagService`.
- Tablas existentes: `customer`, `conversation`, `conversation_message`, `human_handoff`, `audit_log` y el carrito conversacional V18–V19.
- Consumidor: `frontend/src/features/pruebas-rag/RagTestPage.tsx`; el hilo también puede abrirse en el CRM.

## Contratos y permisos

- Solo ADMIN: `POST /admin/rag-test/conversations` crea un hilo y devuelve su estado; `GET /admin/rag-test/conversations/{id}` lo consulta; `POST /admin/rag-test/conversations/{id}/messages` recibe `{body}` de 1 a 2000 caracteres y devuelve el hilo actualizado.
- Cada hilo crea un cliente sintético `Cliente de prueba RAG` con teléfono `RAG-<uuid>`, `external_channel=NULL` y control inicial `AGENT`.
- El envío usa `ConversationAgentLoop`, el mismo ciclo con funciones de WhatsApp. Cada mensaje `AGENT` del estado incluye `trace` con modelo, vueltas, funciones (`name`, `code`, `ok`, `durationMs`) y tokens de entrada, en caché, de salida y de razonamiento, leídos de `agent_turn` y `agent_tool_call` del mismo restaurante. No incluye argumentos ni datos personales; los mensajes sin modelo, como la derivación por alergia, llevan `trace=null`.
- El modelo decide cómo responder y qué funciones pedir según la guía; el backend valida cada función. El comportamiento esperado de cada tipo de mensaje está en los 10 casos de `docs/guion-prueba-agente.md`.
- El horario local configurado se aplica también en este canal: fuera de horario Dinia puede contestar preguntas del menú, pero las funciones para tomar o cambiar pedidos devuelven `FUERA_DE_HORARIO` sin modificar el carrito.

## Validaciones y efectos de estado

- Solo se acepta un hilo propio del restaurante cuyo cliente tenga el prefijo `RAG-`; otro identificador devuelve 404 `RAG_TEST_CONVERSATION_NOT_FOUND`.
- Dos envíos seguidos a un mismo hilo se procesan en orden; el segundo guarda su mensaje después de la respuesta del primero.
- Un mensaje entra como `CUSTOMER` con `PROCESSING`; una respuesta se guarda como `AGENT` y el mensaje queda `RESPONDED`. Un fallo queda `FAILED_RETRYABLE`.
- Ante alergias se crea o conserva una derivación abierta, el hilo pasa a `HUMAN`, se guarda la respuesta segura y no se llama al modelo. El cliente puede enviar varios mensajes durante el control humano; se conservan como `CUSTOMER` con estado `SKIPPED`, sin respuesta automática. Después de que el personal responde y libera la derivación, el siguiente mensaje vuelve al agente en el mismo hilo con el historial reciente y el estado resuelto.

## Aislamiento, trazabilidad e idempotencia

- Todas las lecturas y escrituras filtran `restaurante_id`. El teléfono sintético cabe en el límite de 40 caracteres y no coincide con datos de personas.
- Registra `RAG_TEST_STARTED`, `RAG_TEST_MESSAGE` y `RAG_TEST_REPLY` en `audit_log`. Este canal no acepta ni utiliza tokens de Meta.

## Pruebas

- `RagTestChatIntegrationTest` cubre, con el ciclo con funciones y un modelo guionado: acceso ADMIN y rechazo a CAJA, el mismo agente sin llamar a WhatsApp y con el menú de un solo restaurante, la alergia sin modelo con los mensajes siguientes `SKIPPED`, la confirmación desde el formulario del carrito, la retirada de un extra ya agregado con `editar_unidad` y la derivación tras aceptar una consulta.
- `AgentConversationCasesIntegrationTest` recorre por este endpoint los 10 casos acordados; `ConversationAgentLoopIntegrationTest` cubre el ciclo y la traza. El guion manual está en `docs/guion-prueba-agente.md`.

## TBD / exclusiones

- No representa un canal para clientes finales ni sustituye la suscripción oficial de una app al WABA. El mismo checkout ya se reutiliza desde el webhook; quedan pendientes la suscripción/configuración oficial y el número de producción.
