# Carrito conversacional

## Propósito y alcance

Extiende Pruebas RAG para demostrar una solicitud completa sin Meta: conversación, carta, carrito, retiro o entrega, revisión y confirmación.

## Fuente y dependencias

- Código: `src/features/pruebas-rag/RagTestPage.tsx` y `rag-test.css`.
- API: estado de Pruebas RAG y rutas de `cart/items`, `cart/checkout` y `cart/confirm`.
- Rol: ADMIN.

## Comportamiento visible

- La carta solo habilita presentaciones disponibles y las agrega como unidades individuales.
- Una solicitud simple escrita en el chat, como «quiero un encebollado sin cebolla», agrega esa unidad y refleja los ingredientes retirados en el carrito. «Sin pescado también» edita la misma unidad y conserva la cebolla retirada.
- Una consulta sobre cómo personalizar un plato muestra las opciones retirables sin agregarlo al carrito; volver a preguntarlo durante el checkout mantiene las unidades existentes y la etapa actual.
- Sin depender del formulario, el chat pregunta primero si es entrega o retiro y después solicita juntos los datos correspondientes. Acepta respuestas etiquetadas, frases habituales y datos parciales. Si el cliente cambia de opinión con «solo quiero…», el carrito muestra únicamente el nuevo pedido. Siempre muestra un resumen antes de «confirmar». En WhatsApp el teléfono se toma del remitente; en esta prueba se usa el teléfono sintético de su conversación.
- El mismo chat refleja una intención interpretada como consulta, alta, rectificación o retirada de un plato. La interfaz no ejecuta esas decisiones: muestra la respuesta y el carrito devueltos por el backend después de validar el menú y el estado.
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
