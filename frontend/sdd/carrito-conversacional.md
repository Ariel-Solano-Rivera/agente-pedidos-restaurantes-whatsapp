# Carrito conversacional

## Confirmación en el chat (2026-12-14)

Pruebas RAG muestra «Confirmar pedido» en la respuesta que contiene el resumen vigente, según `confirmationMessageId` del backend. Su pulsación actualiza el estado del chat y el carrito; el pedido queda pendiente de aceptación. Editar el carrito retira el botón anterior. El formulario manual de solicitud se conserva.

## Propósito y alcance

Extiende Pruebas RAG para demostrar una solicitud completa sin Meta: conversación, carta, carrito, retiro o entrega, revisión y confirmación.

## Fuente y dependencias

- Código: `src/features/pruebas-rag/RagTestPage.tsx` y `rag-test.css`.
- API: estado de Pruebas RAG y rutas de `cart/items`, `cart/checkout` y `cart/confirm`.
- Rol: ADMIN.

## Comportamiento visible

- La carta solo habilita presentaciones disponibles y las agrega como unidades individuales.
- El chat no interpreta nada en el navegador: el agente modifica el carrito con funciones del backend y la página muestra la respuesta y el carrito devueltos. Una unidad refleja sus extras («Con …»), retirados («Sin …») e indicaciones («Indicación: …»), y una edición no duplica la unidad.
- El carrito muestra unidades, subtotal, entrega y total calculados por backend; permite quitar unidades sin enviar.
- Nombre y teléfono son obligatorios. Retiro pide una hora; entrega pide dirección y referencia opcional. El servidor aplica la tarifa fija configurada ($2,00 para Mar Azul Ficticio); la UI no solicita zona. Al cambiar a retiro se borra la dirección y la tarifa. Una frase del agente no marca la solicitud como confirmada: debe aparecer el resumen y luego recibirse «confirmar».
- Revisar devuelve el resumen. Confirmar crea la solicitud e informa que queda disponible en Pedidos.

## Validaciones y errores

- El cliente no calcula precios ni puede agregar una presentación agotada. Las acciones se bloquean durante la petición y después del envío.
- El error del backend se presenta de forma accesible y se conservan los datos introducidos.

## Estados de interfaz

- En escritorio: guía, conversación y carrito. En tableta el carrito baja; en móvil queda una columna.
- Se conservan los estados vacío, carga, error y control humano del chat.

## Pruebas

- `npm run lint`, `npm run build` y prueba de integración de creación de solicitud.

## TBD / exclusiones

- Aún no ofrece selectores de extras, ingredientes retirados ni instrucciones. Cada unidad muestra sus extras («Con Camarón») y sus retirados («Sin Cebolla»), que el agente puede aplicar por unidad.
- No sustituye WhatsApp oficial ni confirma pagos.
