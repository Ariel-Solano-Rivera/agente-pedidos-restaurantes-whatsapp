# Conversación y agente

## Propósito y alcance

Interpreta la intención del mensaje y construye respuestas breves para WhatsApp y Pruebas RAG. El backend arma el contexto y conserva la autoridad sobre datos: el modelo propone una acción estructurada o redacta una consulta, pero no ejecuta operaciones. El carrito y la creación de solicitud son servicios transaccionales compartidos.

## Fuente y dependencias

- Código: `agente/ConversationIntentService`, `ConversationAgentService`, `ConversationResponseService`, `MenuQuestionIntent`, `LanguageModelPort`, `CloudLanguageModelAdapter` y `LanguageModelProperties`.
- Datos: últimos 12 mensajes de la conversación, nombre del restaurante, operación y resultados de `menu-rag`.
- Servicio externo de pruebas: Groq Responses API compatible mediante `WebClient`, sin llamadas bloqueantes. OpenAI usa el mismo puerto y queda configurable para producción.

## Contratos y permisos

- Contrato interno `LanguageModelPort.interpret(IntentContext)` devuelve una decisión estructurada `QUERY|ADD|EDIT|REPLACE|REMOVE|CHECKOUT|CONFIRM|CLARIFY` con elementos y datos opcionales, o una lista `actions` cuando el mensaje contiene varias indicaciones. `LanguageModelPort.reply(AgentContext)` devuelve `Mono<String>` para consultas y para redactar el resultado verificado de varias acciones.
- `AgentContext` incluye restaurante, cliente, mensaje actual, historial reciente, hechos recuperados, estado operativo y, cuando corresponde, un `ToolResult` con tipo y campos de dominio verificables. El adaptador serializa ese resultado como JSON dentro del contexto para que la IA redacte; la herramienta no devuelve una frase final.
- La serialización convierte el árbol JSON a texto antes de añadirlo al prompt; se evita un `ClassCastException` que impedía enviar mensajes con `ToolResult` en los dos canales.
- `LLM_PROVIDER=groq|openai` selecciona el proveedor sin cambiar el contrato. En pruebas usa Groq con `qwen/qwen3.8-27b`; el salto futuro usa OpenAI y su modelo configurable.
- La clave seleccionada puede quedar vacía: el backend arranca normalmente y solo una invocación del agente devuelve `LLM_NOT_CONFIGURED`. Fallos o respuestas vacías se normalizan como `LLM_REQUEST_FAILED` y `LLM_RESPONSE_INVALID`.

## Validaciones y efectos de estado

- `ConversationIntentService` consulta el catálogo, carrito, etapa e historial reciente antes de pedir una decisión. Ambos canales usan esa decisión; preguntas pasan al RAG y las acciones al servicio de carrito. Una salida JSON inválida solicita aclaración y no cambia datos. Los dobles antiguos de pruebas sin interpretación conservan la ruta determinista anterior.
- Las acciones compuestas se aplican en orden con checkout al final. El backend completa una modalidad explícita o un producto añadido omitidos por el modelo y comprueba los retirables de la unidad existente contra el catálogo. La IA recibe `CART_UPDATE` con productos, retiradas, modo y total verificados para redactar; el resumen final se genera desde el carrito y nunca implica confirmación automática. Una corrección de productos después de capturar los datos de entrega conserva esos datos y requiere revisar el nuevo total antes de confirmar.
- El contexto de interpretación distingue ingredientes retirables del plato y extras opcionales que no forman parte de la unidad base. Para «sin yuca», el orquestador identifica el plato mediante el carrito o el tema reciente y entrega `OPTIONAL_EXTRA` con plato, opción, categoría, presencia y cambio real del carrito, total y etapa. Si el extra nunca estuvo agregado, no muta; si estaba en una única unidad, quita solo esa opción. Cuando hay varias unidades posibles, `needsTarget=true` pide que la IA solicite precisión. Si la redacción del modelo omite el extra, ofrece una consulta innecesaria o afirma una confirmación falsa, el agente usa un respaldo construido desde el carrito verificado para no dejar una mutación sin respuesta.
- El detector de exclusión reconoce «quitarle» y otras formas de quitar/retirar. Cuando la frase también solicita agregar un producto distinto e inequívoco, el orquestador aplica ambas operaciones verificadas y entrega en `OPTIONAL_EXTRA` la lista añadida, el carrito y el total; la IA menciona el extra y el producto, sin volver a pedir modalidad o datos existentes. Si el extra nunca estuvo en la unidad, informa que no había nada que retirar y no ofrece derivación por esa opción.
- Una orden inequívoca con nombre de plato, como «quiero un encebollado sin yuca», conserva la acción de alta. Aunque el modelo presente «Yuca» como ingrediente retirado, la validación reconoce que es un extra opcional y agrega solo la unidad base, sin ese extra.
- Una repregunta «¿solo tiene eso disponible?» produce `MENU_AVAILABILITY` con la lista completa de variantes vendibles y precios vigentes. La IA redacta a partir de esos datos; si omite un plato o usa jerga técnica, devuelve `LLM_RESPONSE_INVALID` sin inventar un texto de respaldo.
- Un saludo breve como «hola, cómo vas» entrega a la IA `MENU_AVAILABILITY` con todas las variantes vendibles; si la redacción omite una opción, se responde con una lista de respaldo formada solo con esos datos verificados. Una repregunta elíptica que nombra un plato, como «¿y el encebollado?», se trata como consulta y no agrega unidades al carrito aunque el clasificador proponga `ADD`.
- `ADD`/`REPLACE` solo admiten nombres exactos del catálogo, variantes disponibles, cantidades de 1 a 20 e ingredientes retirables del mismo plato. El backend vuelve a comprobarlos dentro de la transacción; `REMOVE` exige una unidad inequívoca. Una opción desconocida solicita aclaración o consulta humana sin mutar el carrito. `CONFIRM` exige resumen preparado y una confirmación positiva explícita del cliente.
- El prompt prohíbe inventar platos, ingredientes, precios, disponibilidad u horarios. No puede mencionar RAG, prompts, proveedor, backend, código, API, base de datos ni configuración; cuando una modificación no está confirmada, habla como restaurante y pide confirmación humana en lenguaje natural.
- La información recuperada incluye ingredientes retirables configurados. Ambos canales interpretan antes del modelo un pedido simple de una variante con «sin ingrediente» y persisten la modificación por unidad cuando está permitida. El contexto de interpretación incluye las unidades y sus retirables actuales; `EDIT` cambia la unidad existente sin duplicarla. El checkout recibe los campos estructurados, cambia de modalidad limpiando datos incompatibles, usa el teléfono asociado y la tarifa fija configurada, y exige confirmación explícita antes de crear la solicitud. Una respuesta de consulta que asegure falsamente que el pedido ya está confirmado se corrige mientras no haya pedido creado.
- La intención de consulta («quiero saber/ver…») precede a la mutación del carrito; «no me gusta la cebolla» se interpreta como retirada permitida del plato solicitado. Una rectificación explícita con «me arrepentí» o «solo quiero…» sustituye el carrito antes de volver a preguntar la modalidad. Tras agregar o cambiar platos se pregunta primero entrega o retiro y luego se acepta la información correspondiente en lenguaje natural o con etiquetas.
- Si la pregunta pide explícitamente qué ingredientes se pueden retirar de un único plato recuperado, incluida «¿qué se le puede quitar?», la respuesta enumera la lista vigente que entrega `menu-rag`, sin invocar al modelo. Esta intención se evalúa antes del carrito y del checkout en ambos canales; las demás consultas conservan el flujo del proveedor configurado.
- Antes de invocar al modelo, el agente entrega el historial de la conversación a `menu-rag`. Una pregunta general, un saludo o una frase libre sin coincidencias puede recuperar el tema de la última consulta específica o un resumen de platos visibles; con hechos recuperados el prompt prohíbe responder que no hay datos y lo orienta a venta: bienvenida breve, lista de opciones con nombre/precio/disponibilidad y una pregunta final que facilite elegir. Ante un ingrediente o plato citado responde primero a ese tema. No puede atribuir especialidades o un tipo de cocina que no estén en los datos recuperados.
- La respuesta se limita a 2000 caracteres antes de persistir y enviar.
- `ConversationResponseService` aplica antes del modelo la detección de alergias con texto normalizado, tanto para WhatsApp como para pruebas RAG; crea una derivación y suspende el agente. El control humano también lo suspende.
- Si la última respuesta del agente ofreció explícitamente consultar una personalización y el cliente responde afirmativamente, `ConversationIntentService` crea o reutiliza una derivación `OPEN`, cambia el control a `HUMAN` y confirma que una persona continuará por el chat; no vuelve a clasificar ese «sí» como una petición ambigua.
- Fallos previos al envío dejan el mensaje `FAILED_RETRYABLE`; un envío iniciado pero incierto queda `REVIEW_REQUIRED`.

## Aislamiento, trazabilidad e idempotencia

- El contexto y la recuperación reciben un `restaurante_id` ya resuelto por el adaptador de WhatsApp o por la sesión ADMIN del canal de prueba.
- Las claves de Groq y OpenAI solo se leen del entorno y nunca se incluyen en logs, errores o persistencia. La respuesta no menciona el proveedor.

## Pruebas

- `CloudLanguageModelAdapterTest` verifica selección de Groq, URL y cabecera, extracción de Responses API y decisión JSON, falta de clave y cambio de proveedor sin alterar el puerto.
- `CloudLanguageModelAdapterTest.serializesStructuredToolResultWithoutCastingJsonToText` cubre el prompt real cuando el saludo aporta `MENU_AVAILABILITY`.
- El webhook de integración sustituye `LanguageModelPort` y verifica que un duplicado no repita la generación.
- La derivación por alergia verifica que el modelo no sea invocado.
- `RagTestChatIntegrationTest` verifica que el canal de pruebas llega al mismo modelo y hechos RAG, conserva el aislamiento y comparte la derivación por alergias sin llamar a WhatsApp.
- `RagTestChatIntegrationTest.interpretedQuestionDoesNotMutateAndInterpretedCorrectionReplacesTheCart` cubre consulta, alta con ingrediente retirable y rectificación guiadas por IA; `interpretedUnknownCustomizationCannotAlterTheCart` comprueba que una opción inventada no se persiste. `WhatsAppWebhookIntegrationTest.whatsappExecutesValidatedStructuredIntent` cubre el mismo flujo en el webhook.
- `RagTestChatIntegrationTest.optionalExtraExclusionUsesVerifiedMenuFactBeforeAndAfterAddingTheDish` cubre «no tenga yuca» y «pero sin yuca» sin duplicar el plato y verifica el `ToolResult` entregado a la IA; `optionalExtraExclusionRemovesOnlyTheExtraAlreadyInTheCart` cubre la retirada de un extra realmente agregado.
- `RagTestChatIntegrationTest.availabilityFollowUpUsesTheCompleteVerifiedMenu` cubre la repregunta sobre todo el menú disponible.
- `RagTestChatIntegrationTest.greetingShowsEveryAvailableDishAndEllipticFollowUpDoesNotOrder` cubre el saludo con menú completo y la repregunta que no muta el carrito.
- `RagTestChatIntegrationTest.orderingAPlatedDishWithoutAnOptionalExtraAddsOneBaseUnit` cubre una orden explícita sin un extra opcional, incluso cuando la decisión del modelo lo clasifica erróneamente como ingrediente retirado.
- `CloudLanguageModelAdapterTest.interpretsSeveralActionsEvenWhenTopLevelActionIsOmitted` cubre el contrato de varias acciones; dos pruebas de `RagTestChatIntegrationTest` cubren tres indicaciones en un mensaje y la rectificación del carrito durante la confirmación.
- `RagTestChatIntegrationTest.addingDrinkAndExcludingOptionalYucaInOneMessageKeepsTheDeliverySummary` cubre el extra y la bebida en una frase; `acceptingAnOfferedCustomizationConsultationOpensHumanHandoff` cubre la aceptación y la derivación persistida.

## TBD / exclusiones

- Tool calling nativo del proveedor, reserva, seguimiento de pedido y evaluación de prompts con un conjunto de referencia amplio. El MVP usa una decisión JSON validada como contrato independiente del proveedor.
- Resumen automático de contexto y límites de tokens por conversación.
