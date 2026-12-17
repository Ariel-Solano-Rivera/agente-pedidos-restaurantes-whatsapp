# Carrito conversacional

Un reinicio solicitado desde WhatsApp elimina las unidades del carrito vigente y limpia modalidad, datos de entrega, resumen y referencia al pedido enviado. Las copias del pedido ya confirmado y su pago permanecen intactas. El siguiente pedido usa el mismo número y un carrito vacío.

## Resumen y botón vigente (2026-12-14)

`currentSummaryMessageId` solo devuelve un mensaje cuando el carrito está completo en `CHECKOUT` y su huella coincide con la guardada al mostrar el resumen. Editar unidades, datos o modalidad invalida el botón anterior. Confirmar mediante botón usa `confirmar_pedido` después de comparar ese ID; un segundo clic no crea un pedido adicional. La solicitud sigue entrando en `PENDING_DECISION` y conserva la aceptación manual del restaurante.

La consulta de estado operativo también lee las coordenadas guardadas del local y construye el enlace de Google Maps para consultas de ubicación. El domicilio del cliente permanece independiente. El enlace falta si el local no tiene un punto completo registrado.

## Pago asociado a la confirmación (2026-12-11)

`confirmar_pedido` conserva `PENDING_DECISION`: la aceptación sigue a cargo de ADMIN/CAJA; Cocina solo ve el pedido aceptado. En la misma transacción se crea un pago `PENDING` y el enlace pedido/conversación. Entrega exige cuenta de transferencia configurada y fija `TRANSFER`; retiro comienza `UNDECIDED`. El cliente puede escoger medio tras confirmar, pero no se le solicita transferir hasta que el personal acepte. El pago nunca modifica las unidades ni el total del carrito.

## Propósito y alcance

Convierte una conversación privada en una solicitud real. El carrito persiste por conversación y solo crea un pedido tras revisión y confirmación explícita.

## Fuente y dependencias

El estado operativo de `ConversationCartService` lee juntos nombre, dirección del local y zona horaria del restaurante en cada consulta. La dirección del local sirve para informar dónde retirar. Se mantiene separada del domicilio guardado en el carrito y del origen de reparto.

- Código: `agente/ConversationCartService.java`, `AgentToolExecutor.java` (funciones del agente) y `agente/RagTestChatController.java` (formulario de ADMIN).
- Persistencia: V18–V19 (`conversation_cart`, unidades, opciones y checkout) y V22 (tarifa fija por restaurante y tarifa congelada en el carrito), menú, disponibilidad, conversaciones y pedidos. Los datos V21 de origen y radio siguen en el esquema, pero el carrito ya no consulta Mapbox ni calcula distancias.
- Consumidor: `frontend/src/features/pruebas-rag/RagTestPage.tsx`; al confirmar, el panel de Pedidos existente recibe el resultado.

## Contratos y permisos

- Solo ADMIN puede agregar o quitar unidades, revisar los datos o confirmar mediante rutas bajo `/admin/rag-test/conversations/{id}/cart`.
- El estado del chat incluye carrito recalculado y carta vigente. El cliente nunca aporta precios, disponibilidad ni tarifa.
- Confirmar crea `customer_order` en `PENDING_DECISION`, con `order_unit` y `order_unit_option`; el pago queda `PENDING`, sin confirmarse.

## Validaciones y efectos de estado

- Una variante debe estar activa y disponible; se agregan de 1 a 20 unidades. Las opciones deben pertenecer al plato.
- El agente modifica el carrito solo mediante funciones validadas (`docs/contratos-api.md`, «Funciones del agente»). No hay análisis de frases en el carrito: interpretar el mensaje es tarea del modelo y validar, del backend.
- Antes de agregar, reemplazar, editar o quitar unidades, registrar datos de entrega o confirmar, `AgentToolExecutor` comprueba el horario vigente en la zona horaria del restaurante. Fuera de horario devuelve `FUERA_DE_HORARIO` con hora local y horarios, sin cambiar el carrito ni crear un pedido. Un día no configurado o cerrado también queda fuera de horario; consultar el menú, el carrito, horarios y estado de pedidos sigue permitido.
- Los extras son opcionales y distintos de ingredientes retirables. «Sin X» sobre un extra no se guarda como retirado: si la unidad no lo tenía, no cambia nada; si lo tenía, `editUnit` quita solo esa opción `EXTRA` y recalcula el total.
- En entrega, una dirección completa y la tarifa fija configurada son obligatorias. La tarifa de Mar Azul Ficticio es $2,00; otros restaurantes deben configurar la propia. No se consulta Mapbox ni se selecciona zona. El importe se congela al completar el checkout y se incluye en el resumen.
- Nombre y teléfono son obligatorios. Retiro exige hora acordada; entrega exige dirección completa; referencia es opcional. Cambiar de entrega a retiro descarta dirección y tarifa anteriores y nunca vuelve a pedir dirección. El formulario de ADMIN usa la misma tarifa.
- `registrar_entrega` devuelve `faltan` con los campos obligatorios pendientes. El modelo pide juntos nombre y dirección para entrega, o nombre y hora para retiro, si ambos faltan; cuando falta la dirección sugiere una referencia opcional. Una referencia ausente no bloquea el resumen ni la confirmación.
- Una respuesta del agente que afirme que el pedido ya quedó confirmado o enviado se reescribe o se reemplaza por un aviso mientras el carrito no esté `SUBMITTED`. Solo la confirmación explícita después del resumen crea la solicitud visible en Pedidos.
- Confirmar exige `CHECKOUT`, revalida variantes y crea pedido, unidades, auditoría y enlace al carrito dentro de una transacción reactiva. Repetirlo no duplica el pedido. La ventana horaria del restaurante sigue limitando las mutaciones conversacionales.
- No hay reserva de inventario, pago ni envío a WhatsApp en este corte.
- **Pedido siguiente en la misma conversación:** un carrito `SUBMITTED` no se modifica. Si el agente agrega o reemplaza unidades después del envío, `startNextOrder` vacía el carrito, lo devuelve a `ACTIVE` sin datos de entrega ni huella, audita `CONVERSATION_CART_RESTARTED` y la función informa `PEDIDO_ANTERIOR_ENVIADO` con el código anterior. El pedido enviado conserva sus copias en Pedidos. Quitar, editar, registrar datos o confirmar sobre un carrito enviado siguen devolviendo `CARRITO_ENVIADO` o `YA_CONFIRMADO`.
- **Horario de retiro:** la hora de retiro debe caer en un horario de atención de ese día, en la zona horaria del restaurante. Sin horarios configurados, o si el día no tiene un intervalo abierto, no admite retiros y devuelve `HORA_FUERA_DE_HORARIO` con los horarios disponibles como candidatos.
- **Dirección precisa:** además de 5 a 400 caracteres, la dirección de entrega debe tener número, una vía o sector (calle, avenida, barrio, urbanización, manzana…) o una intersección; «mi casa» devuelve `DIRECCION_IMPRECISA`. Es una comprobación de texto: no geocodifica ni verifica cobertura.
- **Indicaciones de preparación:** cada unidad admite las indicaciones configuradas en el plato (por ejemplo «Ají aparte») como opción `INSTRUCTION`, que pasa al pedido. Una indicación no configurada devuelve `OPCION_NO_PERMITIDA` con las configuradas como candidatas.
- **Operaciones estructuradas para el agente con funciones:** `addUnits` y `replaceUnits` validan e insertan todas las unidades o ninguna en una transacción. `removeUnits` quita por número de unidad. `editUnit` agrega o quita extras e ingredientes retirados de una sola unidad sin duplicarla y recalcula su subtotal. Todas devuelven el `Cart` y nunca una frase.
- Agregar, quitar, editar o reemplazar unidades conserva modalidad, nombre, dirección u hora y tarifa. Solo si el carrito queda vacío se descartan esos datos y la huella del resumen.
- `registerFulfillment` recibe modalidad, nombre, dirección, referencia y hora `HH:MM`, y es todo o nada. Con un dato inválido (`NOMBRE_INVALIDO`, `DIRECCION_INVALIDA`, `REFERENCIA_INVALIDA`, `HORA_INVALIDA` o `MODALIDAD_INVALIDA`) no cambia nada; sin tarifa configurada devuelve `ENTREGA_NO_DISPONIBLE`. Con datos parciales guarda lo recibido y deja el carrito `ACTIVE` en el paso pendiente; con todo completo pasa a `CHECKOUT` con el teléfono de la conversación. Cambiar a retiro descarta dirección, referencia y tarifa; cambiar a entrega descarta la hora.
- `fingerprint(Cart)` resume unidades, opciones, modalidad, nombre, dirección, referencia, hora, tarifa y total. `markSummaryShown` guarda esa huella y la respuesta del agente que mostró el resumen.
- `confirmFromAgent` crea la solicitud solo con carrito `CHECKOUT`, resumen ya mostrado (`RESUMEN_NO_MOSTRADO`) y sin cambios desde entonces (`RESUMEN_DESACTUALIZADO`). El texto del cliente se clasifica de forma determinista: «confirmo» o «sí, confirmo el pedido» bastan; un «sí» corto solo confirma si ese resumen fue la última respuesta del agente. En otro caso devuelve `CONFIRMACION_NO_EXPLICITA`. Repetir devuelve `YA_CONFIRMADO` con el mismo pedido.
- `confirm` bloquea la fila del carrito con `FOR UPDATE` antes de crear el pedido, de modo que dos confirmaciones simultáneas producen un solo pedido. Las operaciones estructuradas usan el mismo bloqueo.
- El paso e retiró los métodos que devolvían frases (`tryHandleNaturalOrder`, `tryHandleNaturalCheckout`, `applyPlannedOrder`, `applyPlannedCheckout`, `excludeOptionalExtra` y afines) y el análisis de etiquetas y frases de entrega.

## Aislamiento, trazabilidad e idempotencia

- Todas las consultas incluyen `restaurante_id` y la conversación del restaurante actual.
- Existe un carrito por conversación y la creación deja `CONVERSATION_ORDER_CREATED` en auditoría.

## Pruebas

- `AgentToolExecutorIntegrationTest` cubre las operaciones estructuradas: todo o nada, edición sin duplicar, conservación de datos al quitar o reemplazar, entrega parcial, cambio a retiro, huella del resumen, «sí» corto y confirmación única.- `RagTestChatIntegrationTest.confirmedConversationCartCreatesAPendingOrderForTheRestaurant` cubre agregar, retiro, confirmación y pedido persistido con PostgreSQL real.
- `AgentToolExecutorIntegrationTest` cubre las operaciones estructuradas: todo o nada, edición sin duplicar, conservación de datos al quitar o reemplazar, entrega parcial, cambio a retiro, huella del resumen, «sí» corto, confirmación única y bloqueo del carrito en un día cerrado sin bloquear consultas.- `RagTestChatIntegrationTest.confirmedConversationCartCreatesAPendingOrderForTheRestaurant` cubre agregar, retiro, confirmación y pedido persistido con PostgreSQL real.
- `AgentConversationCasesIntegrationTest` cubre el carrito por conversación: dos unidades con su configuración, entrega con datos completos y resumen, entrega con datos faltantes, quitar una unidad y pasar a retiro conservando el nombre, extra opcional que no se guarda como retirado y una sola solicitud al confirmar.
- `RagTestChatIntegrationTest.confirmedConversationCartCreatesAPendingOrderForTheRestaurant` cubre la confirmación desde el formulario de ADMIN.

## TBD / exclusiones

- El webhook autenticado de WhatsApp ya conecta sus mensajes al carrito y usa el teléfono asociado al remitente. Continúan pendientes el número de producción, un token permanente y alojamiento HTTPS estable.
- La UI muestra los ingredientes retirados por unidad; aún no ofrece selectores para extras, retirables ni instrucciones en el formulario.
- Reserva efectiva, vencimiento, modificaciones posteriores, método de pago y concurrencia de inventario siguen pendientes.
