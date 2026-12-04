# Recuperación del menú (RAG)

## Propósito y alcance

Recupera hasta cinco platos verificables para enriquecer una respuesta del agente. La primera versión usa búsqueda textual y similitud en PostgreSQL; no crea embeddings ni un índice vectorial.

## Fuente y dependencias

- Código: `menurag/MenuRagService`.
- Tablas: categoría, plato, variantes, extras, ingredientes retirables y disponibilidad.
- Migración V15: extensiones PostgreSQL `pg_trgm` y `unaccent`.

## Contratos y permisos

- Contrato interno `search(restaurante_id, consulta, historialReciente)` devuelve hechos de menú: nombre, categoría, descripción, ingredientes, variantes/precios, extras, ingredientes retirables y disponibilidad. La sobrecarga sin historial se conserva para consumidores que no tienen conversación.
- No existe endpoint público de RAG; solo lo consume el agente.

## Validaciones y efectos de estado

- Normaliza acentos, elimina palabras vacías frecuentes y combina coincidencia de términos con similitud por palabras.
- Solo considera platos visibles del restaurante y limita el resultado a cinco filas ordenadas por coincidencia.
- Ante una pregunta general como «¿qué tienen?», «hola, ¿qué venden?» o «muéstrame el menú», primero reutiliza la última consulta específica del cliente. Saludos comunes no se tratan como términos de plato. Si no existe un tema previo —o ya no devuelve resultados— recupera hasta cinco platos visibles, priorizando disponibles. Así el modelo puede resumir un menú verificable sin inventarlo.
- Para un saludo breve sin pedido («hola, cómo vas»), la capa de intención entrega el catálogo vendible completo mediante `MENU_AVAILABILITY`, sin depender de coincidencias textuales casuales del RAG.
- Para una frase libre que no encuentra coincidencias —por ejemplo «quiero algo rico para almorzar»— usa el mismo resumen visible como respaldo. De este modo, el agente recibe opciones para guiar la venta; solo queda sin hechos si el restaurante realmente no tiene platos visibles.
- Precio y disponibilidad se calculan en la consulta desde las tablas vigentes; no son texto generado ni una copia desactualizada.
- Los ingredientes retirables se recuperan solo cuando su opción está permitida para el plato; permiten al agente contestar con precisión ante frases como «sin cebolla».
- La recuperación también presenta los extras como opciones separadas de los ingredientes del plato. La exclusión de un extra opcional, como «sin yuca», se valida con el catálogo vigente antes de redactar; no se confunde con un ingrediente retirable.
- En preguntas explícitas sobre qué se puede quitar de un único plato recuperado, el agente enumera directamente los ingredientes `removable=true` de la base vigente. El modelo no decide ni completa esa lista.
- Es una operación de solo lectura.

## Aislamiento, trazabilidad e idempotencia

- Cada CTE y unión se filtra por `restaurante_id`; una consulta de Mar Azul no puede recuperar el menú de Sierra Verde.

## Pruebas

- `RagTestChatIntegrationTest` cubre «hola, ¿qué venden?» con el resumen de Mar Azul y que, después de consultar por pescado, «¿qué tienen?» conserva el tema en vez de mezclar el menú de otro restaurante.
- La misma prueba cubre una petición libre de almuerzo sin coincidencias textuales y confirma que recibe exclusivamente el menú visible del restaurante.
- El flujo de integración consulta «algo con pescado» sobre Mar Azul antes de invocar el modelo simulado.
- La suite completa aplica V15 sobre PostgreSQL real mediante Testcontainers.
- `RagTestChatIntegrationTest.removableIngredientsAnswerUsesCurrentMenuAndIncludesFish` comprueba el Encebollado ficticio tras V20 y la respuesta desde hechos vigentes sin invocar al modelo.

## TBD / exclusiones

- Definir el conjunto formal de evaluación y umbrales de precisión/recobrado.
- Incorporar embeddings/pgvector solo si la evaluación demuestra que la recuperación textual no cubre las expresiones imprecisas objetivo.
