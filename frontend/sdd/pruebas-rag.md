# Pruebas RAG

## Botón de confirmación (2026-12-14)

Solo debajo del mensaje `AGENT` cuyo ID coincide con `confirmationMessageId` aparece «Confirmar pedido». Cuando cabe, el texto del resumen empieza con una indicación breve para pulsar ese botón. Al pulsarlo se envía el ID al endpoint privado `confirm-button` y se actualizan hilo, carrito y pedido. El botón desaparece si cambia el carrito, se confirma o el control pasa a una persona; queda deshabilitado mientras hay una petición. No llama a Meta. El formulario manual de la barra lateral sigue disponible.

## Comprobantes (2026-12-11)

El compositor incluye adjunto PNG/JPEG/PDF de hasta 5 MB para simular el comprobante de transferencia. La conversación se actualiza periódicamente para mostrar los avisos enviados después de que ADMIN/CAJA decida en Pedidos y verifique en Pagos. Al aceptar un pedido por transferencia, Dinia envía el importe y todas las cuentas en un único mensaje y pide el comprobante. Adjuntarlo basta para pasar a revisión humana. El aviso textual es opcional.

## Propósito y alcance

Da a ADMIN un chat interno para evaluar respuestas del mismo agente de menú que usará WhatsApp. Es una herramienta de demostración y validación: no envía ni recibe mensajes por Meta.

## Fuente y dependencias

- Código: `src/features/pruebas-rag/RagTestPage.tsx`, `rag-test.css`, `App.tsx` y `components/AppShell.tsx`.
- API: conversación y mensajes, más el carrito documentado en `carrito-conversacional.md`.
- Roles: solo ADMIN.

## Comportamiento visible

- La entrada «Pruebas RAG» aparece en Administrador. Un mensaje inicia el hilo de forma diferida; «Nueva conversación» crea otro hilo aislado.
- El identificador del hilo activo se guarda en `localStorage` por restaurante y cuenta; al volver desde Pedidos/CRM o recargar, la página recupera el estado vigente desde `GET /admin/rag-test/conversations/{id}`. Durante esa recuperación deshabilita escribir y crear otro hilo para evitar duplicados. Si falla, conserva el identificador y ofrece «Reintentar recuperación»; solo «Nueva conversación» cambia el hilo activo.
- El hilo identifica autor, hora y el canal interno; las respuestas automáticas muestran «Dinia · Mesera virtual». Presenta qué se está verificando y permite abrir el hilo actual en el CRM.
- El compositor es una fila de conversación: el campo ocupa el ancho disponible y «Enviar» queda inmediatamente a su derecha; en móvil conserva la fila mientras haya espacio y no muestra una etiqueta visual duplicada.
- En el compositor, Enter envía el mensaje; Shift+Enter conserva un salto de línea. El atajo no se ejecuta durante composición de texto del sistema operativo.
- Bajo cada respuesta del agente que usó el modelo aparece un detalle plegable nativo, «Detalle técnico», con las funciones en orden, su resultado en texto («Correcta» o «Con error») y código, la duración y los tokens de entrada, en caché, de salida y de razonamiento, más vueltas y modelo. No muestra argumentos ni datos del cliente. Este detalle existe solo en Pruebas RAG.
- Durante el control humano muestra un aviso y mantiene el compositor activo. Los mensajes del cliente se ven en el hilo y quedan disponibles para el personal en CRM; el agente vuelve a responder tras la liberación. Mientras el control es humano, sondea el estado cada cinco segundos para mostrar respuestas del personal y el retorno a Dinia sin recargar.
- El editor acepta texto mientras se tramita otro envío. Los mensajes se ponen en cola y se envían en orden dentro del mismo hilo, permitiendo que el cliente escriba varios seguidos.

## Validaciones y errores

- No permite enviar un texto vacío o de más de 2000 caracteres; durante la recuperación del hilo no envía hasta conocer el identificador. Enter aplica esas mismas validaciones al enviar.
- Muestra el error devuelto por el backend sin exponer claves, tokens ni detalles de proveedores.

## Estados de interfaz

- Vacío: explica una consulta de menú de ejemplo; recuperación: se puede redactar, pero el envío y «Nueva conversación» esperan el hilo; carga: se puede redactar y enviar otro mensaje a la cola; error: aviso accesible; derivación: aviso semántico con editor activo.
- La distribución pasa de guía lateral y chat a una columna en pantallas estrechas; el compositor apila sus controles en móvil.

## Pruebas

- La compilación de Vite comprueba tipos y el backend cubre el contrato y permisos mediante `RagTestChatIntegrationTest` y `ConversationAgentLoopIntegrationTest`.
- `TraceDetail.test.tsx` renderiza el detalle técnico con y sin funciones.

## TBD / exclusiones

- No permite que STAFF responda desde este panel, no se comparte con CAJA/COCINA y no reemplaza el webhook ni el número oficial.
- Carta, carrito y confirmación de solicitud viven en `carrito-conversacional.md`; no habilitan aún el número oficial.
