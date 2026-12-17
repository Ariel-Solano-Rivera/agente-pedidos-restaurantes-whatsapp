# Recuperación del menú (RAG)

## Propósito y alcance

Recupera hasta cinco platos verificables para enriquecer una respuesta del agente. La primera versión usa búsqueda textual y similitud en PostgreSQL; no crea embeddings ni un índice vectorial.

## Fuente y dependencias

- Código: `menurag/MenuRagService`.
- Tablas: categoría, plato, variantes, extras, ingredientes retirables y disponibilidad.
- Migración V15: extensiones PostgreSQL `pg_trgm` y `unaccent`.

## Contratos y permisos

- Contrato interno `search(restaurante_id, consulta, historialReciente)` devuelve hechos de menú: nombre, categoría, descripción, ingredientes, variantes/precios, extras, ingredientes retirables y disponibilidad. La sobrecarga sin historial se conserva para consumidores que no tienen conversación. El agente la usa mediante `buscar_menu` y `ver_plato` sin historial; el precio, la disponibilidad y las opciones que se agregan al carrito se validan aparte contra el catálogo vigente.
- No existe endpoint público de RAG; solo lo consume el agente.

## Validaciones y efectos de estado

- Normaliza acentos, elimina palabras vacías frecuentes y combina coincidencia de términos con similitud por palabras.
- Solo considera platos visibles del restaurante y limita el resultado a cinco filas ordenadas por coincidencia.
- Ante una pregunta general como «¿qué tienen?», «hola, ¿qué venden?» o «muéstrame el menú», primero reutiliza la última consulta específica del cliente. Saludos comunes no se tratan como términos de plato. Si no existe un tema previo —o ya no devuelve resultados— recupera hasta cinco platos visibles, priorizando disponibles. Así el modelo puede resumir un menú verificable sin inventarlo. **TBD:** desde el paso e el agente no envía historial, así que esta reutilización del tema ya no se ejerce; ¿se elimina de `MenuRagService` o se vuelve a usar?
- El saludo y las preguntas generales se responden con el menú vigente que el ciclo incluye en el contexto del agente; ya no existe el resultado `MENU_AVAILABILITY`.
- Para una frase libre que no encuentra coincidencias —por ejemplo «quiero algo rico para almorzar»— usa el mismo resumen visible como respaldo. De este modo, el agente recibe opciones para guiar la venta; solo queda sin hechos si el restaurante realmente no tiene platos visibles.
- Precio y disponibilidad se calculan en la consulta desde las tablas vigentes; no son texto generado ni una copia desactualizada.
- Los ingredientes retirables se recuperan solo cuando su opción está permitida para el plato; permiten al agente contestar con precisión ante frases como «sin cebolla».
- La recuperación también presenta los extras como opciones separadas de los ingredientes del plato. La exclusión de un extra opcional, como «sin yuca», se valida con el catálogo vigente antes de redactar; no se confunde con un ingrediente retirable.
- Las preguntas sobre qué se puede quitar de un plato se responden con `ver_plato`, que devuelve solo los ingredientes `removable=true`; el atajo que respondía sin modelo se retiró en el paso e.
- Es una operación de solo lectura.

## Aislamiento, trazabilidad e idempotencia

- Cada CTE y unión se filtra por `restaurante_id`; una consulta de Mar Azul no puede recuperar el menú de Sierra Verde.

## Pruebas

- `AgentToolExecutorIntegrationTest` cubre `buscar_menu` con coincidencias, sin coincidencias (`SIN_COINCIDENCIAS` con el menú disponible) y como consulta general, y `ver_plato` con extras y retirables del Encebollado ficticio tras V20.
- El caso 10 de `AgentConversationCasesIntegrationTest` comprueba que el contexto del agente trae el menú vigente con precios y solo de Mar Azul.
- La suite completa aplica V15 sobre PostgreSQL real mediante Testcontainers.
- Las pruebas del tema reciente («¿qué tienen?» tras preguntar por pescado) y del atajo que listaba retirables sin modelo se retiraron en el paso d; el atajo se eliminó en el paso e.

## TBD / exclusiones

- Definir el conjunto formal de evaluación y umbrales de precisión/recobrado.
- Incorporar embeddings/pgvector solo si la evaluación demuestra que la recuperación textual no cubre las expresiones imprecisas objetivo.


## Composición verificada (2026-12-14)

El catálogo del agente, `buscar_menu` y `ver_plato` leen `dish.informational_ingredients` vigente. La herramienta indica `ingredientes_registrados`; cuando es falso, Dinia debe reconocer que no dispone de la lista y ofrecer consultar al personal. El nombre del plato, la descripción general, los extras y los retirables no autorizan a inferir una composición completa. Cambiar la ficha actualiza las próximas respuestas sin reindexar.
