# Conversación y agente

## Propósito y alcance

Atiende cada mensaje de texto de WhatsApp y de Pruebas RAG con un ciclo de llamadas a funciones. El backend arma el contexto verificado, el modelo interpreta el mensaje, pide funciones y redacta la respuesta, y el backend valida y ejecuta cada función. El modelo nunca cambia precios, disponibilidad ni pedidos por su cuenta: el carrito y la solicitud son servicios transaccionales compartidos (`carrito-conversacional.md`).

## Fuente y dependencias

- Código: `agente/ConversationAgentLoop`, `AgentTools`, `AgentToolExecutor`, `AgentToolResult`, `ConversationResponseService`, `LanguageModelPort`, `CloudLanguageModelAdapter`, `ToolCallingCodec`, `LanguageModelProperties`, `AgentProperties` y la guía `resources/agente/guia-agente.md`.
- Datos: menú vigente y carrito de `ConversationCartService`, últimos 12 mensajes, nombre del restaurante, estado operativo y búsqueda de `menu-rag`.
- Servicio externo: OpenAI es el proveedor principal y Groq la alternativa gratuita, ambos mediante `WebClient`, sin llamadas bloqueantes ni Spring AI.

## Contratos y permisos

- `LLM_PROVIDER=openai|groq` selecciona el proveedor sin cambiar el contrato; el valor por defecto es `openai` con `gpt-6-luna`, y Groq usa `openai/gpt-oss-120b`.
- **Llamadas a funciones:** `LanguageModelPort.next(ModelRequest)` devuelve un `ModelTurn` con texto final o llamadas `ToolCall(callId, name, arguments)`, el uso de tokens (entrada, entrada en caché, salida y razonamiento), una marca `incomplete` y la salida opaca `ModelOutput` que debe reenviarse en la vuelta siguiente. `ModelRequest` lleva `correlation_id`, guía, funciones con esquema JSON estricto, el historial del turno (`UserInput`, `ModelOutput`, `ToolOutput`) y si se permiten funciones. El restaurante y la conversación nunca forman parte de los argumentos.
- **OpenAI** usa `POST /responses` sin estado: `store=false`, sin `previous_response_id`, funciones planas con `strict=true`, `parallel_tool_calls=false`, `tool_choice` `auto` o `none`, `max_output_tokens` y `reasoning.effort`. Reenvía sin cambios todos los elementos de salida, incluido el razonamiento con `encrypted_content`, antes de cada `function_call_output`. `status=incomplete` marca el turno como incompleto.
- **Groq** usa `POST /chat/completions` porque su Responses API no documenta la forma de las llamadas: funciones anidadas en `function` sin `strict`, `parallel_tool_calls=false`, `max_completion_tokens` y `reasoning_effort` solo si vale `low`, `medium` o `high`. Reenvía el mensaje del asistente con `tool_calls` y sin el campo `reasoning`, seguido de mensajes `tool` con `tool_call_id` y `name`. `finish_reason=length` marca el turno como incompleto.
- `temperature` solo se envía si `LLM_TEMPERATURE` tiene valor entre 0 y 2, porque la página de `gpt-6-luna` no la documenta. `LLM_MAX_OUTPUT_TOKENS` vale 1200 por defecto con tope 4096 e incluye los tokens de razonamiento. `AGENT_MAX_ROUNDS=6` y `AGENT_MAX_TOOL_CALLS=8` quedan configurados para el ciclo.
- **Funciones del agente:** `AgentTools.DEFINITIONS` declara 12 funciones con esquema estricto: `buscar_menu`, `ver_plato`, `ver_carrito`, `agregar_unidades`, `editar_unidad`, `quitar_unidades`, `reemplazar_carrito`, `registrar_entrega`, `preparar_resumen`, `confirmar_pedido`, `derivar_a_persona` y `estado_operativo`. Sus argumentos, códigos y reglas están en `docs/contratos-api.md`.
- `AgentToolExecutor.execute(ToolContext, nombre, argumentos)` recibe restaurante, conversación, mensaje, `correlation_id` y texto del cliente desde el canal, nunca desde el modelo. Devuelve `AgentToolResult {ok, codigo, datos, errores[{codigo, item?, campo?, valor?, candidatos?}]}` sin frases para el cliente, más la huella del resumen cuando el carrito queda listo para confirmar y una marca de derivación.
- Los nombres se resuelven contra el catálogo vigente del restaurante: coincidencia exacta y luego por palabras con plurales simples; varias coincidencias dan `PLATO_AMBIGUO` con candidatos. Un plato inexistente o agotado devuelve candidatos disponibles. «Sin X» sobre un extra opcional nunca se guarda como ingrediente retirado: no se agrega y se informa `EXTRA_NO_INCLUIDO`.
- `buscar_menu` informa `SIN_COINCIDENCIAS` con el menú disponible cuando ningún plato coincide con la consulta, para que el modelo no confunda el resumen general con el plato pedido. Las consultas generales como «menú» devuelven `OK`.
- Argumentos que no son JSON o no cumplen el esquema devuelven `ARGUMENTOS_INVALIDOS`; un nombre desconocido devuelve `FUNCION_DESCONOCIDA`. Los errores de dominio se traducen a códigos del agente, por ejemplo `CARRITO_ENVIADO` o `NO_DISPONIBLE`.
- **Ciclo con funciones:** `ConversationAgentLoop.respond` atiende WhatsApp y Pruebas RAG. Primero deriva las alergias sin llamar al modelo. Después arma un contexto verificado con el menú vigente (variantes, precios, disponibilidad, extras opcionales y retirables), fecha y hora local, recepción, tarifa, horarios, carrito con unidades numeradas, si el resumen vigente ya se mostró, los últimos 12 mensajes y el mensaje actual. El nombre de perfil no se incluye.
- Cada vuelta envía la guía, las 12 funciones y el historial del turno. Las llamadas se ejecutan una tras otra y su resultado JSON vuelve al modelo. Tras `AGENT_MAX_ROUNDS` vueltas o `AGENT_MAX_TOOL_CALLS` llamadas se pide una respuesta final sin funciones; si tampoco llega texto, el error es `LLM_LOOP_EXHAUSTED` y el mensaje queda reintentable.
- Una mutación con el mismo nombre y argumentos ya aplicada en el mismo mensaje devuelve `YA_APLICADO` con el carrito, también al reintentar un mensaje fallido. Tras `derivar_a_persona` las llamadas siguientes reciben `AGENTE_SUSPENDIDO` y el modelo solo redacta la despedida; el resultado es `HANDOFF`.
- Control final: si la respuesta afirma que el pedido está confirmado o enviado y el carrito no está `SUBMITTED`, se pide una reescritura sin funciones; si insiste, se responde con un aviso neutro. El texto se corta en 2000 caracteres.
- `recordReply` enlaza la traza con la respuesta guardada, registra los tokens en `agent_turn` y marca el resumen como mostrado si el carrito está listo para confirmar y la respuesta incluye su total con dos decimales.
- **Guía del agente:** `guia-agente.md` se carga al iniciar. Define rol y tono, la fuente de verdad, cuándo usar cada función, cómo conversar (una pregunta no es pedido, pedir un dato a la vez, extras frente a retirables), el resumen y la confirmación, y cinco ejemplos ficticios. Prohíbe mencionar funciones, sistema, IA, base de datos, proveedor o códigos.
- La clave seleccionada puede quedar vacía: el backend arranca normalmente y solo una invocación del agente devuelve `LLM_NOT_CONFIGURED`. Fallos o respuestas vacías se normalizan como `LLM_REQUEST_FAILED` y `LLM_RESPONSE_INVALID`.
- En `next`, un HTTP 429 espera `retry-after` (2 s si falta) y reintenta una sola vez si la espera no supera 10 s; si persiste devuelve `LLM_RATE_LIMITED` (503). Un 429 por saldo o límite de gasto (`insufficient_quota`, `credit_balance_exhausted` o un código `*_limit_exceeded`) devuelve `LLM_QUOTA_EXCEEDED` sin reintentar. Otro estado o 60 s sin respuesta devuelven `LLM_REQUEST_FAILED`.

## Validaciones y efectos de estado

- Antes del modelo se aplican reglas deterministas: la mención de alergias crea o reutiliza una derivación, pasa el hilo a `HUMAN` y devuelve una respuesta fija sin llamar al modelo (`ConversationResponseService.allergyHandoff`). Con control humano, los canales marcan el mensaje `SKIPPED`; WhatsApp deduplica por identificador externo.
- Distinguir una pregunta de un pedido, aplicar varias indicaciones de un mensaje, diferenciar extras opcionales de ingredientes retirables y pedir un dato a la vez son reglas de la guía. El backend las respalda: las funciones validan cada nombre, opción y cantidad contra el catálogo, y «sin X» sobre un extra nunca se guarda como retirado.
- Solo `confirmar_pedido` crea la solicitud, y lo decide el backend con el texto del cliente y la huella del resumen mostrado. El control final impide responder que un pedido está confirmado o enviado si el carrito no está `SUBMITTED`.
- La respuesta se limita a 2000 caracteres antes de persistir y enviar. Fallos previos al envío dejan el mensaje `FAILED_RETRYABLE`; un envío iniciado pero incierto queda `REVIEW_REQUIRED`. Al reintentar, las mutaciones ya aplicadas del mismo mensaje devuelven `YA_APLICADO`.
- El paso e retiró el orquestador anterior (`ConversationIntentService`, `ConversationAgentService`, `MenuQuestionIntent`, la decisión JSON `QUERY|ADD|…`, `ToolResult` y los textos fijos del carrito) y los métodos `reply` e `interpret` del puerto.

## Aislamiento, trazabilidad e idempotencia

- El contexto y la recuperación reciben un `restaurante_id` ya resuelto por el adaptador de WhatsApp o por la sesión ADMIN del canal de prueba.
- Las claves de Groq y OpenAI solo se leen del entorno y nunca se incluyen en logs, errores o persistencia. La respuesta no menciona el proveedor.
- Cada función registra `agent_tool` con `correlation_id`, orden, nombre, código, resultado y duración; cada mensaje registra `agent_message` con vueltas, cantidad de funciones y tokens. Ninguno incluye texto, argumentos ni datos personales.
- Cada vuelta registra `llm_turn` con proveedor, modelo, `correlation_id`, duración, cantidad de llamadas, marca de incompleto y tokens de entrada, en caché, de salida y de razonamiento. Un error registra `llm_error` con estado, tipo, código y parámetro del proveedor. Ninguno registra mensajes, argumentos, resultados ni el cuerpo del error.

## Pruebas

- `ConversationAgentLoopIntegrationTest` usa un modelo guionado a través de Pruebas RAG. Cubre varias funciones con resumen marcado y confirmación única, un error de función entregado como datos, el límite de vueltas, la reescritura de una confirmación falsa, una mutación repetida que no se aplica dos veces, la derivación pedida por el modelo y la alergia sin llamar al modelo.
- `AgentToolExecutorIntegrationTest` ejecuta cada función contra PostgreSQL. Cubre unidades con configuraciones distintas, el extra opcional que no se guarda como retirado, el todo o nada con candidatos, el plato agotado y la edición sin duplicar. También cubre la entrega parcial y los datos inválidos, quitar y reemplazar conservando datos, la confirmación con resumen vigente y el «sí» corto, las lecturas sin mutación, la derivación y el aislamiento de Sierra Verde.
- `ToolCallingAdapterTest` simula respuestas de cada proveedor. Cubre las funciones estrictas y sin estado de OpenAI, el reenvío del razonamiento cifrado y de las llamadas antes de sus resultados, el turno incompleto y el formato de Groq sin `strict` ni `reasoning` reenviado. También cubre el envío condicional de `temperature` y del esfuerzo, el reintento único ante 429, la cuota agotada sin reintento, la falta de clave, el rechazo de una salida de otro proveedor y los valores por defecto.
- `AgentConversationCasesIntegrationTest` recorre los 10 casos acordados con un modelo guionado por Pruebas RAG: pedido completo con entrega y resumen, entrega con carrito vacío, quitar y pasar a retiro, pregunta sin mutación, extra opcional, dos unidades distintas, plato inexistente o agotado, «sí» sin resumen frente a «confirmo» con un solo pedido, alergia sin modelo y saludo con menú verificado.
- `WhatsAppWebhookIntegrationTest` usa el mismo ciclo: un duplicado no repite la generación, la alergia no llama al modelo, el webhook envía solo la respuesta y enlaza la traza, y un mensaje reintentado tras un fallo del proveedor no repite la función ya aplicada (`YA_APLICADO`).
- `RagTestChatIntegrationTest` conserva permisos, aislamiento, alergia, formulario, extra ya agregado y derivación tras aceptar una consulta.
- `ToolCallingAdapterTest` también cubre el cambio de proveedor sin alterar el puerto y la falta de clave de Groq, que antes estaban en `CloudLanguageModelAdapterTest`. Esa clase se eliminó en el paso e porque sus otras cuatro pruebas cubrían `reply` e `interpret`.

## TBD / exclusiones

- Reserva de inventario, seguimiento de pedido por chat, instrucciones de preparación como función y evaluación de la guía con un conjunto de referencia amplio.
- Resumen automático de contexto y límites de tokens por conversación.
- **TBD:** ¿Groq espera que el razonamiento de `gpt-oss` vuelva en las vueltas con funciones? Su documentación no lo indica; hoy se omite y se validará con el modelo real.
- **TBD:** ¿Groq aplica `strict` a los esquemas? No está documentado, así que no se envía; el backend valida los argumentos de todos modos.
- **TBD:** dos mensajes simultáneos de una misma conversación pueden intercalar cambios en el carrito. Falta decidir si se serializan por conversación.
