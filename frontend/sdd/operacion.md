# Operación diaria: Dinia, disponibilidad, horarios y entrega

## Propósito y alcance

Pantalla «Operación diaria» para ADMIN y CAJA con cuatro pestañas:

- **Atención:** activar o desactivar las respuestas automáticas de Dinia, solo ADMIN.
- **Disponibilidad:** porciones por variante y ajustes con motivo, ADMIN y CAJA.
- **Horarios:** consulta, alta en días vacíos, edición y eliminación de cada intervalo; cambios solo ADMIN.
- **Entrega:** consulta de tarifa fija; edición solo ADMIN.

No calcula saldos ni reservas; muestra la tarifa que devuelve el backend. Creada en la etapa 8.

## Fuente y dependencias

- Código: `src/features/operacion/OperationPage.tsx` y `operation.css`; kit `src/design/forms.css` para los diálogos; componentes `Icon`, `PageHeader`, `EmptyState` y `Skeleton`.
- API:
  - `GET /operation/bot` y `PUT /admin/operation/bot`;
  - `GET /availability` y `POST /availability/adjustments` con `Idempotency-Key`;
  - `GET /operation/schedules`, `POST /admin/schedules`, `PUT /admin/schedules/{id}` y `DELETE /admin/schedules/{id}`;
  - `GET /operation/delivery-fee` y `PUT /admin/operation/delivery-fee`.
- Roles: la entrada «Operación diaria» (grupo Operación) se muestra a ADMIN y CAJA. Los botones de alta y control de Dinia solo aparecen para ADMIN; el backend vuelve a validar.

## Comportamiento visible

- **Atención:**
  - un recuadro muestra «Dinia activa» o «Atención manual» y explica que el cambio afecta a las respuestas automáticas de WhatsApp, sin bloquear pedidos por otras vías;
  - ADMIN confirma en un diálogo antes de activar o desactivar a Dinia. CAJA consulta el estado. Los mensajes recibidos mientras el bot está apagado aparecen en CRM como derivaciones abiertas para que una persona tome el control y responda.
- **Disponibilidad:**
  - tabla por plato y variante con existencia, reservadas y estado (Disponible o Agotado, con icono);
  - «Ajustar» abre un diálogo con botones −5, −1, +1 y +5, un campo entero, la explicación en texto («Se descontará 1 porción») y el motivo como botones (Venta presencial, Reposición de porciones, Corrección de conteo, Otro), más un detalle obligatorio solo con «Otro»;
  - el motivo enviado combina la opción y el detalle; cada ajuste guarda motivo, autor y fecha en `availability_movement`.
  - Para marcar agotado se remite al interruptor del Menú.
- **Horarios:** `day_of_week` usa 0 = domingo, 1 = lunes … 6 = sábado (confirmado por el equipo; igual que `EXTRACT(DOW)`).
  - los siete días (de lunes a domingo) con el rango «08:30 – 15:30», «Cerrado» o «Sin horario»;
  - ADMIN agrega el horario de un día que no lo tiene o edita cada intervalo existente con sus valores precargados; el día permanece fijo al editar;
  - ADMIN puede eliminar un intervalo tras confirmarlo en un diálogo. Si era el último del día, se muestra «Sin horario», el agente no toma pedidos ese día y se puede volver a agregar un horario;
  - el formulario permite «Cerrado todo el día» o apertura y cierre, y la hora de cierre debe ser posterior. Tras guardar se recarga la lista; CAJA solo consulta.
- **Entrega:** muestra la tarifa fija por pedido; ADMIN puede guardarla de 0 a 100 USD con hasta dos decimales. El editor usa etiqueta encima del campo con el estilo `ds-input`, prefijo visual «$», botón alineado al campo y error accesible asociado al input. En móvil el botón queda debajo y ocupa el ancho disponible. Sin tarifa configurada se indica que las entregas no pueden completarse. No solicita zona ni calcula distancia.
- Avisos de éxito o error con icono (6 s). En móvil, las tablas se desplazan dentro de su tarjeta y los días ocupan dos líneas.

## Validaciones y errores

- El backend valida permisos, existencia y saldo (un ajuste no puede dejar menos unidades que las reservadas) y su mensaje se muestra en el diálogo.
- Cada ajuste envía una `Idempotency-Key` nueva.
- Errores de carga: `EmptyState` de error en la pestaña.
- Un horario inexistente o de otro restaurante devuelve 404 al editar o eliminar; un rango inválido devuelve 400. El error se muestra en el diálogo sin cerrarlo.

## Estados de interfaz

Esqueletos por pestaña y vacíos explicados («Sin disponibilidad registrada», «Tarifa sin configurar»).

## Pruebas

- `npm run build` y `npm run lint`; ajuste idempotente cubierto por `MenuAvailabilityIntegrationTest`; `ScheduleIntegrationTest` cubre edición, borrado, permisos, aislamiento, cierre y validación de horas; `OpeningHoursIntegrationTest` comprueba que sin horarios no se ofrecen pedidos ni retiro; `scripts/smoke.ps1`.
- Desde la interfaz:
  - como CAJA, un ajuste de −1 por «Venta presencial» y otro de +1 por «Corrección de conteo» en Limonada; `availability_movement` guardó ambos con motivo y autor y la existencia volvió a 30;
  - el control de Dinia se comprueba con `WhatsAppWebhookIntegrationTest`; la prueba manual anterior de pausa de recepción dejó de aplicar.

## TBD / exclusiones

- **Backend pendiente:**
  - cierres excepcionales; las rutas históricas de zonas quedan fuera de esta pantalla;
  - consultar el historial de movimientos de disponibilidad;
  - **TBD:** el informe exige una pausa de pedidos separada; el usuario eligió conservar solo el control del bot. ¿Se actualiza el informe o se incorpora después otro control?
  - error 409 claro al repetir el nombre de una zona en la API histórica (hoy lo impide la restricción de la base).
