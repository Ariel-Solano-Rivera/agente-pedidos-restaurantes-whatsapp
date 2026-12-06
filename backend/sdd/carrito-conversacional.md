# Carrito conversacional

## Propósito y alcance

Convierte una conversación privada en una solicitud real. El carrito persiste por conversación y solo crea un pedido tras revisión y confirmación explícita.

## Fuente y dependencias

- Código: `agente/ConversationCartService.java`, `ConversationIntentService.java`, `agente/RagTestChatController.java`.
- Persistencia: V18–V19 (`conversation_cart`, unidades, opciones y checkout) y V22 (tarifa fija por restaurante y tarifa congelada en el carrito), menú, disponibilidad, conversaciones y pedidos. Los datos V21 de origen y radio siguen en el esquema, pero el carrito ya no consulta Mapbox ni calcula distancias.
- Consumidor: `frontend/src/features/pruebas-rag/RagTestPage.tsx`; al confirmar, el panel de Pedidos existente recibe el resultado.

## Contratos y permisos

- Solo ADMIN puede agregar o quitar unidades, revisar los datos o confirmar mediante rutas bajo `/admin/rag-test/conversations/{id}/cart`.
- El estado del chat incluye carrito recalculado y carta vigente. El cliente nunca aporta precios, disponibilidad ni tarifa.
- Confirmar crea `customer_order` en `PENDING_DECISION`, con `order_unit` y `order_unit_option`; el pago queda `PENDING`, sin confirmarse.

## Validaciones y efectos de estado

- Una variante debe estar activa y disponible; se agregan de 1 a 20 unidades. Las opciones deben pertenecer al plato.
- En el canal de pruebas, una frase inequívoca como «quiero un encebollado sin cebolla» reconoce el plato y un ingrediente retirable configurado, agrega una unidad con esa modificación y confirma la acción con lenguaje natural. Si incluye varios platos, como «encebollado sin cebolla y una limonada», segmenta cada unidad: la modificación se aplica solo al encebollado. Si no está disponible, solicita confirmación humana sin mencionar detalles técnicos.
- «No me gusta la cebolla» aplicado al plato solicitado equivale a retirarla solo si está permitida. «Me arrepentí, solo quiero una limonada» reemplaza atómicamente las unidades anteriores y sus opciones; el texto de respuesta indica el cambio. «Quiero saber/ver/conocer…» se trata como consulta y no agrega platos.
- La decisión estructurada del modelo dirige `ADD`, `EDIT`, `REPLACE`, `REMOVE` o `CHECKOUT` sin depender de frases literales. `EDIT` modifica una unidad inequívoca existente, conserva sus retirables previos y añade solo los nuevos permitidos; no crea otra unidad. Una segunda protección trata `ADD` como edición cuando el mensaje dice «también», «además» o «quítale» para el mismo único plato. El servicio revalida catálogo y opciones en la transacción; una propuesta ambigua o inválida no modifica el carrito.
- Los extras son opcionales y distintos de ingredientes retirables. «Sin yuca» sobre un encebollado sin ese extra conserva la unidad; si la unidad sí lo incluye, se elimina únicamente la opción `EXTRA` y se recalcula el total. La función devuelve `ExtraExclusionResult` con cambio y carrito vigente, y el orquestador lo convierte en datos para el modelo; ninguna de estas funciones entrega una respuesta ya redactada.
- «Quitarle la yuca» reconoce el extra aunque se use el verbo flexionado. Si el mismo mensaje pide añadir otro producto inequívoco, como limonada, se agrega esa unidad y se comprueba el extra en el encebollado antes de responder. El resultado `OPTIONAL_EXTRA` incluye los productos añadidos, unidades y total vigentes; la IA debe explicar que la yuca no estaba incluida cuando `wasInCart=false`, sin ofrecer una consulta humana por esa ausencia. Si la IA contradice el resultado, se responde desde los datos verificados con el resumen actualizado.
- «Quiero un encebollado sin yuca» agrega la unidad base sin ese extra aunque la IA llene `removedIngredients` con «Yuca»; la validación distingue el extra del ingrediente retirable antes de guardar.
- Al agregar o editar unidades se conservan modalidad, nombre, dirección o hora y tarifa de entrega ya capturados. El total se recalcula con las unidades vigentes; si el checkout estaba en confirmación se muestra un resumen actualizado y se exige una nueva confirmación explícita. Cambiar la modalidad sí limpia los datos incompatibles. Quitar el último producto deja el carrito sin posibilidad de confirmar hasta agregar otro.
- Un mensaje puede reunir edición de la unidad, alta de otro producto y modalidad. El modelo puede proponer una lista ordenada `actions`; el orquestador verifica con catálogo y carrito los productos y retirables mencionados, recupera una limonada omitida en «y una limonada» o «falta la limonada» y la modalidad explícita, y aplica el checkout al final. Tras varias acciones, el estado verificado se entrega como `CART_UPDATE` a la IA para redactar sin inventar unidades ni declarar el pedido enviado.
- Antes de agregar unidades o avanzar el checkout, una pregunta sobre qué ingredientes se pueden quitar se trata como consulta del menú, aunque incluya «quiero», «editar» o «personalizar» y aunque ya exista un carrito. No agrega unidades duplicadas ni cambia la etapa de checkout. Una frase de edición o retirada sin una opción concreta tampoco agrega un plato sin personalización; se pide una orden inequívoca para mutar el carrito.
- Tras agregar platos, pregunta primero por entrega o retiro. Según la modalidad pide en una respuesta nombre y dirección/referencia u hora; reconoce etiquetas, frases como «Soy Ana Pérez y paso a las 14:30» y datos separados por coma. También admite continuar por pasos. El teléfono se toma del `customer`; nunca se solicita en el chat.
- En entrega, una dirección completa y la tarifa fija configurada son obligatorias. La tarifa de Mar Azul Ficticio es $2,00; otros restaurantes deben configurar la propia. No se consulta Mapbox ni se selecciona zona. El importe se congela al completar el checkout y se incluye en el resumen.
- Nombre y teléfono son obligatorios. Retiro exige hora acordada; entrega exige dirección completa; referencia es opcional. Cambiar de entrega a retiro descarta dirección y tarifa anteriores y nunca vuelve a pedir dirección. El formulario de ADMIN usa la misma tarifa.
- Una respuesta generada por IA que afirme que el pedido ya quedó confirmado se sustituye por una aclaración mientras el carrito no esté `SUBMITTED`. Solo la confirmación explícita después del resumen crea la solicitud visible en Pedidos.
- Confirmar exige `CHECKOUT`, recepción activa, revalida variantes y crea pedido, unidades, auditoría y enlace al carrito dentro de una transacción reactiva. Repetirlo no duplica el pedido.
- No hay reserva de inventario, pago ni envío a WhatsApp en este corte.
- **Operaciones estructuradas para el agente con funciones (paso b):** `addUnits` y `replaceUnits` validan e insertan todas las unidades o ninguna en una transacción. `removeUnits` quita por número de unidad. `editUnit` agrega o quita extras e ingredientes retirados de una sola unidad sin duplicarla y recalcula su subtotal. Todas devuelven el `Cart` y nunca una frase.
- Agregar, quitar, editar o reemplazar unidades conserva modalidad, nombre, dirección u hora y tarifa. Solo si el carrito queda vacío se descartan esos datos y la huella del resumen.
- `registerFulfillment` recibe modalidad, nombre, dirección, referencia y hora `HH:MM`, y es todo o nada. Con un dato inválido (`NOMBRE_INVALIDO`, `DIRECCION_INVALIDA`, `REFERENCIA_INVALIDA`, `HORA_INVALIDA` o `MODALIDAD_INVALIDA`) no cambia nada; sin tarifa configurada devuelve `ENTREGA_NO_DISPONIBLE`. Con datos parciales guarda lo recibido y deja el carrito `ACTIVE` en el paso pendiente; con todo completo pasa a `CHECKOUT` con el teléfono de la conversación. Cambiar a retiro descarta dirección, referencia y tarifa; cambiar a entrega descarta la hora.
- `fingerprint(Cart)` resume unidades, opciones, modalidad, nombre, dirección, referencia, hora, tarifa y total. `markSummaryShown` guarda esa huella y la respuesta del agente que mostró el resumen.
- `confirmFromAgent` crea la solicitud solo con carrito `CHECKOUT`, resumen ya mostrado (`RESUMEN_NO_MOSTRADO`) y sin cambios desde entonces (`RESUMEN_DESACTUALIZADO`). El texto del cliente se clasifica de forma determinista: «confirmo» o «sí, confirmo el pedido» bastan; un «sí» corto solo confirma si ese resumen fue la última respuesta del agente. En otro caso devuelve `CONFIRMACION_NO_EXPLICITA`. Repetir devuelve `YA_CONFIRMADO` con el mismo pedido.
- `confirm` bloquea la fila del carrito con `FOR UPDATE` antes de crear el pedido, de modo que dos confirmaciones simultáneas producen un solo pedido. Las operaciones estructuradas usan el mismo bloqueo.

## Aislamiento, trazabilidad e idempotencia

- Todas las consultas incluyen `restaurante_id` y la conversación del restaurante actual.
- Existe un carrito por conversación y la creación deja `CONVERSATION_ORDER_CREATED` en auditoría.

## Pruebas

- `AgentToolExecutorIntegrationTest` cubre las operaciones estructuradas: todo o nada, edición sin duplicar, conservación de datos al quitar o reemplazar, entrega parcial, cambio a retiro, huella del resumen, «sí» corto y confirmación única.- `RagTestChatIntegrationTest.confirmedConversationCartCreatesAPendingOrderForTheRestaurant` cubre agregar, retiro, confirmación y pedido persistido con PostgreSQL real.
- `RagTestChatIntegrationTest.conversationCollectsFulfillmentDetailsAndUsesItsOwnPhoneBeforeCreatingTheOrder` cubre entrega en una sola respuesta, tarifa fija, teléfono asociado y creación solo después de «confirmar»; `uncertainDeliveryAddressDoesNotSetCheckoutOrCreateOrder` cubre dirección imprecisa. `editsOneUnitSwitchesFromDeliveryToPickupAndOnlyThenCreatesAnOrder` cubre edición sin duplicado, cambio de modalidad, nombre correcto, bloqueo de confirmación falsa y pedido visible.
- `RagTestChatIntegrationTest.naturalOrderRecognizesAConfiguredRemovableIngredientWithoutCallingTheModel` cubre «encebollado sin cebolla», la opción `REMOVED_INGREDIENT` y que no se delegue la decisión al modelo.
- `RagTestChatIntegrationTest.naturalOrderAppliesTheRemovalOnlyToItsDishAndAddsTheSecondItem` verifica que la limonada se agregue sin la modificación de cebolla.
- `RagTestChatIntegrationTest.customizationQuestionsDoNotCreateOrDuplicateCartItems` y `customizationQuestionDuringCheckoutKeepsTheExistingItemAndStep` reproducen consultas de personalización antes y después de iniciar un carrito sin duplicarlo.
- `RagTestChatIntegrationTest.naturalPreferenceRemovesOnionAndChangingMindReplacesTheCart` verifica la retirada de cebolla y que dos formas de rectificación dejen solo la limonada; `asksFulfillmentFirstAndAcceptsNaturalNameAndPickupTimeTogether` y `deliveryDetailsAcceptNaturalPhraseAfterChoosingTheMode` cubren preguntas frente a órdenes y datos de retiro o entrega escritos naturalmente.
- `oneMessageEditsAddsAndChoosesDeliveryWithoutDuplicatingTheDish` reproduce tres indicaciones en un mensaje incluso cuando el modelo solo devuelve `EDIT`; `addingOmittedDrinkDuringConfirmationKeepsDeliveryDetailsAndRefreshesSummary` verifica que una rectificación conserva entrega y recalcula el resumen.
- `addingDrinkAndExcludingOptionalYucaInOneMessageKeepsTheDeliverySummary` cubre limonada y exclusión de yuca en una frase, la repregunta «quitarle» y la conservación de los datos de domicilio.

## TBD / exclusiones

- El webhook autenticado de WhatsApp ya conecta sus mensajes al carrito y usa el teléfono asociado al remitente. Continúan pendientes el número de producción, un token permanente y alojamiento HTTPS estable.
- La UI muestra los ingredientes retirados por unidad; aún no ofrece selectores para extras, retirables ni instrucciones en el formulario.
- Reserva efectiva, vencimiento, modificaciones posteriores, método de pago y concurrencia de inventario siguen pendientes.
