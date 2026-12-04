# CRM: conversaciones y clientes

## Propósito y alcance

Bandeja de conversaciones con clientes para ADMIN y CAJA en tres columnas: lista, hilo de mensajes y ficha del cliente con sus pedidos. Permite tomar y liberar el control de una derivación y registrar respuestas del personal. No envía nada por WhatsApp (TBD hasta integrar el canal). Rediseñado en la etapa 6 con el sistema de diseño.

## Fuente y dependencias

- Código: `src/features/crm/CrmPage.tsx` y `crm.css`; componentes `Icon`, `PageHeader`, `EmptyState`, `Skeleton` y `StatusBadge` de `src/design/`, y clases `ds-tabs`, `ds-search`, `ds-modal` y `ds-badge`.
- API:
  - `GET /crm/conversations?tab=ALL|PENDING|MINE|AI|HUMAN|RESOLVED&q&page&size`: lista paginada de conversaciones según la bandeja o el indicador elegido.
  - `GET /crm/conversations/metrics`: contadores de conversaciones que requieren atención, atendidas por IA, con control humano y con su última derivación resuelta.
  - `GET /crm/conversations/{id}`: conversación, `canReply`, mensajes y ficha.
  - `POST /crm/conversations/{id}/messages` con `Idempotency-Key`.
  - `POST /handoffs/{id}/claim` y `POST /handoffs/{id}/release`.
- Roles: ADMIN y CAJA; la entrada no aparece para COCINA y el backend responde 403.
- Navegación: un pedido de la ficha abre Pedidos con la búsqueda `PED-…` aplicada (`App.tsx` pasa `{ q }` como filtro inicial). Derivaciones abre el CRM con `initialConversation`: la pestaña «Todas» y esa conversación seleccionada.

## Comportamiento visible

- **Indicadores y lista** (280 px):
  - cuatro indicadores compactos y seleccionables: «Requieren atención», «Atendidos por IA», «Control humano» y «Derivaciones resueltas». Al elegir uno, aplica respectivamente `PENDING`, `AI`, `HUMAN` o `RESOLVED`; el último no dice «hoy» porque el modelo aún no guarda la fecha de resolución. Cada uno conserva un fondo neutro: solo su icono y número tienen color semántico;
  - pestañas principales «Todas», «Pendientes» y «Mis chats» (`ALL`, `PENDING` y `MINE`). «Pendientes» se calcula en el backend porque el último mensaje es del cliente; «Mis chats» limita a derivaciones en control humano asignadas a la persona autenticada;
  - búsqueda por nombre o teléfono, 300 ms después de dejar de escribir;
  - cada conversación muestra avatar con iniciales (y un punto ámbar si espera respuesta), nombre, tiempo desde el último mensaje y un único estado operativo priorizado con punto de color y texto: «Requiere atención», «Derivación abierta», «Control humano», «Derivación resuelta» o «Atiende IA». No muestra el contenido ni la vista previa del mensaje, que pertenece al hilo al abrir el chat;
  - la conversación elegida se resalta con fondo de marca y un filete.
- **Hilo:**
  - encabezado con cliente y modo de atención («Atiende el agente» o «Control humano: tú / responsable»);
  - acciones: «Tomar control» si la derivación está abierta y «Devolver a IA» si la tiene quien mira. Devolver pide confirmación en un `<dialog>` que explica que la derivación queda resuelta, vuelve al agente y queda auditada;
  - aviso de la derivación con motivo, contexto y responsable;
  - mensajes agrupados por día («Hoy», «Ayer» o la fecha). El cliente va a la izquierda; el agente a la derecha en tono de marca y el personal a la derecha en color de acción, cada uno con autor y hora;
  - solo se desplaza la lista de mensajes, que muestra siempre el último.
  - Caja de respuesta: activa solo si `canReply`; si no, explica por qué («Toma el control…»). Enter registra la respuesta y Shift + Enter añade una línea; una nota recuerda que aún no se envía por WhatsApp.
- **Ficha del cliente:** avatar, nombre, teléfono y la etiqueta «Cliente recurrente» cuando tiene más de un pedido. «Actividad reciente» queda fija debajo de la identidad para mostrar antigüedad, pedidos, completados y ventas completadas. «Pedidos recientes» queda debajo como el único acordeón de acceso; abre bajo demanda y muestra número, total, insignia de estado y fecha, y abre el pedido en Pedidos. No se muestran notas internas ni un resumen de IA porque no están disponibles.
- Avisos de éxito o error con icono (6 s). Recarga automática de la lista y del hilo cada 20 s mientras la pestaña está visible.
- Responsivo:
  - desde 1440 px, tres columnas a la altura de la ventana; bandeja y ficha de 280 px para priorizar el hilo;
  - entre 900 y 1439 px, lista e hilo, y el botón «Ficha» cambia el hilo por la ficha (con el menú lateral, a 1280 px el hilo quedaba demasiado angosto);
  - por debajo de 900 px, un panel a la vez («Conversaciones» para volver y «Ficha» para el cliente).

## Validaciones y errores

- Responder exige tener el control: el backend responde 409 `CONTROL_REQUIRED` y el panel muestra el mensaje. Tomar el control solo es posible si la derivación está abierta o ya es de quien la toma (409 `HANDOFF_TAKEN`).
- La respuesta admite de 1 a 2000 caracteres y envía una `Idempotency-Key` nueva.
- Errores de carga: `EmptyState` de error con «Reintentar» en el hilo y aviso en la lista.

## Estados de interfaz

Esqueletos en la lista, el hilo y la ficha; vacíos con `EmptyState` («Todo contestado», «Sin resultados», «Elige una conversación»); botones deshabilitados mientras hay una acción en curso.

## Pruebas

- `npm run build` y `npm run lint`; `CrmIntegrationTest` (pestañas `MINE`, `AI` y `RESOLVED`, métricas, respuesta con control e idempotencia, regla de dueño y aislamiento).
- La actualización automática es por sondeo cada 20 s mientras la pestaña del navegador está visible; no hay WebSocket ni eventos en tiempo real.

## TBD / exclusiones

- Envío real por WhatsApp y estados de entrega del mensaje.
- Reabrir una derivación resuelta o crear una desde el panel.
- Notas internas, adjuntos, emojis, respuestas rápidas, reasignación a otro usuario y filtros por canal o por contenido del mensaje.
