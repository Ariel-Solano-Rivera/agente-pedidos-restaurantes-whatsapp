# Pruebas RAG

## Propósito y alcance

Da a ADMIN un chat interno para evaluar respuestas del mismo agente de menú que usará WhatsApp. Es una herramienta de demostración y validación: no envía ni recibe mensajes por Meta.

## Fuente y dependencias

- Código: `src/features/pruebas-rag/RagTestPage.tsx`, `rag-test.css`, `App.tsx` y `components/AppShell.tsx`.
- API: conversación y mensajes, más el carrito documentado en `carrito-conversacional.md`.
- Roles: solo ADMIN.

## Comportamiento visible

- La entrada «Pruebas RAG» aparece en Administrador. Un mensaje inicia el hilo de forma diferida; «Nueva conversación» crea otro hilo aislado.
- El identificador del hilo activo se guarda en `localStorage` por restaurante y cuenta; al volver desde Pedidos/CRM o recargar, la página recupera el estado vigente desde `GET /admin/rag-test/conversations/{id}`. Durante esa recuperación deshabilita escribir y crear otro hilo para evitar duplicados. Si falla, conserva el identificador y ofrece «Reintentar recuperación»; solo «Nueva conversación» cambia el hilo activo.
- El hilo identifica autor, hora y el canal interno. Presenta qué se está verificando y permite abrir el hilo actual en el CRM.
- El compositor es una fila de conversación: el campo ocupa el ancho disponible y «Enviar» queda inmediatamente a su derecha; en móvil conserva la fila mientras haya espacio y no muestra una etiqueta visual duplicada.
- En el compositor, Enter envía el mensaje; Shift+Enter conserva un salto de línea. El atajo no se ejecuta durante composición de texto del sistema operativo.
- Bajo cada respuesta del agente que usó el modelo aparece un detalle plegable nativo, «Detalle técnico», con las funciones en orden, su resultado en texto («Correcta» o «Con error») y código, la duración y los tokens de entrada, en caché, de salida y de razonamiento, más vueltas y modelo. No muestra argumentos ni datos del cliente. Este detalle existe solo en Pruebas RAG.
- Advierte y bloquea el editor cuando el backend deriva la conversación a una persona por una mención de alergia.

## Validaciones y errores

- No permite enviar un texto vacío, de más de 2000 caracteres, ni mientras existe una solicitud en curso o el control es humano; Enter aplica esas mismas validaciones al enviar.
- Muestra el error devuelto por el backend sin exponer claves, tokens ni detalles de proveedores.

## Estados de interfaz

- Vacío: explica una consulta de menú de ejemplo; recuperación: editor y «Nueva conversación» deshabilitados hasta obtener el hilo; carga: botón «Consultando…» y editor deshabilitado; error: aviso accesible; derivación: aviso semántico y editor bloqueado.
- La distribución pasa de guía lateral y chat a una columna en pantallas estrechas; el compositor apila sus controles en móvil.

## Pruebas

- La compilación de Vite comprueba tipos y el backend cubre el contrato y permisos mediante `RagTestChatIntegrationTest` y `ConversationAgentLoopIntegrationTest`.
- `TraceDetail.test.tsx` renderiza el detalle técnico con y sin funciones.

## TBD / exclusiones

- No permite que STAFF responda desde este panel, no se comparte con CAJA/COCINA y no reemplaza el webhook ni el número oficial.
- Carta, carrito y confirmación de solicitud viven en `carrito-conversacional.md`; no habilitan aún el número oficial.
