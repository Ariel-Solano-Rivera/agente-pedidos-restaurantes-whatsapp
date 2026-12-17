# CRM: conversaciones y clientes

## Propósito y alcance

ADMIN y CAJA atienden conversaciones y gestionan los pedidos del hilo sin salir del CRM. El permiso para responder como personal depende del control de la derivación. Las decisiones de pedidos y pagos conservan sus propios permisos.

## Fuente y dependencias

- Código: `src/features/crm/CrmPage.tsx`, `OrderPanel.tsx` y `crm.css`; componentes `Icon`, `PageHeader`, `EmptyState`, `Skeleton` y `StatusBadge` de `src/design/`, y clases `ds-search`, `ds-modal` y `ds-badge`.
- API:
  - `GET /crm/conversations?tab=ALL|PENDING|MINE|AI|HUMAN|RESOLVED&q&page&size`: lista paginada de conversaciones según la bandeja o el indicador elegido.
  - `GET /crm/conversations/metrics` incluye los seis totales del restaurante. Mis chats cuenta solo las conversaciones humanas asignadas al usuario autenticado.
  - `GET /crm/conversations/{id}`: conversación con `externalChannel`, `canReply`, `botEnabled`, mensajes con `deliveryStatus` y ficha, además del carrito vigente `cart` y los pedidos relacionados en `linkedOrders`.
  - `POST /crm/conversations/{id}/messages` con `Idempotency-Key`.
  - `POST /handoffs/{id}/claim` y `POST /handoffs/{id}/release`.
- Roles: ADMIN y CAJA; la entrada no aparece para COCINA y el backend responde 403.
- Navegación: un pedido de la ficha abre Pedidos con la búsqueda `PED-…` aplicada (`App.tsx` pasa `{ q }` como filtro inicial). Derivaciones abre el CRM con `initialConversation`: la pestaña «Todas» y esa conversación seleccionada.

## Comportamiento visible

- Cada filtro conserva su color en ambos temas. Todas usa azul, Pendientes ámbar, Control humano coral, Mis chats violeta, Atiende Dinia turquesa y Resueltas verde. El fondo se difumina hacia el color de la superficie. El filtro activo intensifica el degradado e invierte el contraste de la etiqueta. Los nombres, iconos y contadores se mantienen.

- **Bandeja**. Seis botones compactos junto al título muestran Todas, Pendientes, Control humano, Mis chats, Atiende Dinia y Resueltas. Cada botón indica el total global de conversaciones de su filtro aunque se muestre solo una página. El activo usa `aria-pressed`. En pantallas estrechas se distribuyen en varias filas. La búsqueda por nombre o teléfono tiene una espera de 300 ms. Cada fila muestra nombre, antigüedad y un estado. La selección usa el color de marca.
- **Pendientes** incluye mensajes del cliente sin respuesta y acciones de pedido o pago, incluso si Dinia escribió al final. El indicador de acción tiene prioridad.
- **Hilo:**
  - Las imágenes recibidas se muestran en el mensaje con opción de ampliarlas; un PDF recibido se abre desde el hilo. Los binarios se cargan con autenticación desde la ruta privada del CRM y se liberan al cerrar la conversación.
  - encabezado con cliente y modo de atención («Atiende el agente» o «Control humano: tú / responsable»);
  - acciones: «Tomar control» si la derivación está abierta y «Devolver a IA» si la tiene quien mira y Dinia está activa. Devolver pide confirmación en un `<dialog>` que explica que la derivación queda resuelta, vuelve al agente y queda auditada;
  - aviso de la derivación con motivo, contexto y responsable;
  - mensajes agrupados por día («Hoy», «Ayer» o la fecha). El cliente va a la izquierda; el agente a la derecha en tono de marca y el personal a la derecha en color de acción, cada uno con autor y hora;
  - solo se desplaza la lista de mensajes, que muestra siempre el último.
  - El cuadro de respuesta solo aparece si `canReply` es verdadero. Enter envía la respuesta y Shift + Enter añade una línea. En WhatsApp muestra el estado enviado, pendiente o fallido; en Pruebas RAG indica que el mensaje queda solo en esa conversación. Tras un error conserva el texto y la clave de idempotencia para reintentar sin duplicar el mensaje.
- **Pedido y pago**. La sección se abre al entrar en la conversación y puede plegarse de manera independiente. Si `cart.status` aún no es `SUBMITTED`, muestra el carrito en preparación como lectura: unidades, cambios, datos ya recogidos, tarifa y total, o un aviso si todavía está vacío. El cliente puede seguir cambiándolo; el CRM no confirma ni edita ese borrador. El carrito se actualiza con el hilo cada 8 s mientras la pestaña está visible. Solo se muestra un pedido vinculado con una tarea pendiente; si no hay carrito activo, se muestra el pedido no terminal más reciente. Los pedidos completados, rechazados o cancelados sin tareas pendientes quedan únicamente en el historial. No hay selector ni bloque de pedidos anteriores. Si no hay carrito ni pedido activo, se indica dónde consultar el historial. Para el pedido visible consulta `GET /orders/{id}` y `GET /payments?orderId={id}` y contrasta los identificadores del pedido y la conversación.
- En `PENDING_DECISION`, permite aceptar o rechazar según `allowedTransitions` con `TransitionDialog` y `POST /orders/{id}/transitions`. Tras la aceptación, el personal puede confirmar efectivo pendiente o verificar una transferencia en `PENDING_VERIFICATION`. El comprobante válido del intento actual basta para habilitar la revisión de la transferencia. Reutiliza `PaymentConfirmDialog` y el visor privado de Pagos, con descarga opcional. Rechazar una transferencia exige un motivo de hasta 300 caracteres. Los POST a `/payments/{id}/confirm|reject` y las decisiones conservan la clave de idempotencia al reintentar la misma acción. Se recargan hilo, pedido, lista y métricas.
- **Actividad reciente** muestra la fecha de alta con calendario, las tarjetas de Pedidos y Completados en una fila y Ventas completadas a todo el ancho. Conserva el teléfono real y oculta el identificador sintético de pruebas.
- **Historial de pedidos** aparece debajo con hasta diez pedidos recientes, importe, fecha, estado y botón «Ver pedido». El botón abre directamente el detalle del pedido en Pedidos usando su ID, con el resumen de unidades, total, entrega y pago. Si no hay pedidos muestra un aviso. Actividad e historial se abren al entrar al chat y se pliegan de manera independiente.
- Desde 890 px útiles se muestran tres columnas. Entre 641 y 889 px «Pedido y pago» alterna con el hilo. Hasta 640 px se muestra una sección a la vez.

## Validaciones y errores

- Responder exige tener el control: el backend responde 409 `CONTROL_REQUIRED` y el panel muestra el mensaje. Tomar el control solo es posible si la derivación está abierta o ya es de quien la toma (409 `HANDOFF_TAKEN`).
- La respuesta admite de 1 a 2000 caracteres; una respuesta nueva usa otra `Idempotency-Key`, pero un reintento del mismo texto conserva la clave.
- Errores de carga: `EmptyState` de error con «Reintentar» en el hilo y aviso en la lista.

## Estados de interfaz

Esqueletos en la lista, el hilo y la ficha; vacíos con `EmptyState` («Todo al día», «Sin resultados», «Elige una conversación»); botones deshabilitados mientras hay una acción en curso.

## Pruebas

- `CustomerCard.test.tsx` comprueba el orden y la apertura independiente de las secciones, los importes y conteos, el botón del historial y el caso sin pedidos.

- `ConversationFilters.test.tsx` verifica los seis conteos, el filtro activo y los estados de carga y cero. `OrderPanel.test.tsx` cubre ausencia de vínculo, carrito sin duplicar pedidos finalizados, transición permitida, revisión de transferencia, efectivo y pago confirmado mediante renderizado estático.

- `npm run build` y `npm run lint`; `CrmIntegrationTest` (pestañas `MINE`, `AI` y `RESOLVED`, métricas, respuesta con control e idempotencia, regla de dueño y aislamiento).
- La lista y métricas se actualizan cada 20 s; el hilo y el carrito abierto, cada 8 s mientras la pestaña está visible. No hay WebSocket ni eventos en tiempo real.

## TBD / exclusiones

- Plantillas de WhatsApp fuera de la ventana admitida y confirmación de entrega al dispositivo; el estado `SENT` solo confirma que Meta aceptó el envío.
- Reabrir una derivación resuelta o crear una desde el panel.
- Notas internas, adjuntos, emojis, respuestas rápidas, reasignación a otro usuario y filtros por canal o por contenido del mensaje.

## Estado Enviado (2026-12-14)

Pedido y pago considera `DISPATCHED` un pedido aceptado y conserva las acciones de cobro pendientes; no lo interpreta como pago confirmado.
