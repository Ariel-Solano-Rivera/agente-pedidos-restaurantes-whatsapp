# Arquitectura del incremento administrativo

El sistema es un monolito modular con React/Vite como panel y Spring WebFlux/R2DBC como API. PostgreSQL es la única fuente transaccional. La autenticación resuelve el `restaurante_id` y el rol desde el usuario; ningún endpoint recibe ese identificador desde el cliente.

## Módulos

| Módulo | Responsabilidad actual | Límite |
|---|---|---|
| `administracion` | identidad, roles, configuración del restaurante, horarios, zonas, pausa y resumen compartido | obtiene el plato más vendido mediante el contrato interno de `pedidos-disponibilidad`, no consulta `order_unit` directamente |
| `menu-rag` | recuperación textual por restaurante sobre categorías, platos, variantes, ingredientes y extras | máximo cinco hechos verificables; precio y disponibilidad se leen de las tablas vigentes, sin embeddings en este corte |
| `pedidos-disponibilidad` | disponibilidad y movimientos; lectura y transición manual idempotente de pedidos sintéticos | creación, reserva y vencimiento de pedidos quedan pendientes de ADR-001 |
| `pagos-notificaciones` | lectura de pagos sintéticos | confirmación manual pendiente de ADR-001 |
| `intervencion-humana` | lectura, toma y liberación de conversaciones derivadas | no llama a agente |
| `whatsapp` | desafío y firma del webhook, traducción de payloads, deduplicación y envío por Cloud API | solo texto; número real, estados de entrega, adjuntos y plantillas pendientes |
| `conversacion-agente` | contexto reciente, recuperación del menú y generación; OpenAI Responses sin estado como proveedor principal y Groq Chat Completions como alternativa gratuita, ambos con llamadas a funciones en el puerto | ciclo con funciones compartido por WhatsApp y Pruebas RAG: el modelo pide funciones y el backend valida y ejecuta carrito, datos de entrega y solicitud; no recibe funciones de reservas ni pagos |

Los paquetes son límites de módulo y los controladores son adaptadores HTTP del primer incremento. Las consultas R2DBC siempre incluyen el restaurante autenticado. Las transiciones manuales de pedidos sintéticos están trazadas e idempotentes; el siguiente incremento extraerá los casos de uso complejos a servicios de dominio antes de habilitar creación, reservas y vencimientos. Flyway usa JDBC únicamente durante el arranque para aplicar migraciones; las rutas WebFlux no usan JDBC ni `block()`.

## Aislamiento

Las tablas dependientes incluyen `restaurante_id`. Cada consulta y actualización filtra por ese valor. Las claves únicas y foráneas compuestas refuerzan que una variante, plato, movimiento, pedido o conversación pertenezcan al mismo restaurante. Los datos semilla contienen dos restaurantes ficticios.

## Integraciones externas

`whatsapp`, `conversacion-agente` y `menu-rag` se conectan mediante contratos internos reactivos. El webhook resuelve el restaurante por el número receptor, valida la firma de Meta y deduplica `external_message_id`; el agente recibe hechos ya aislados y no escribe reglas de negocio. Las claves de Meta y del proveedor de IA existen únicamente como variables de entorno. `LLM_PROVIDER` selecciona OpenAI o Groq sin alterar el puerto interno: el adaptador traduce cada vuelta al formato documentado del proveedor y reenvía su salida sin interpretarla. La asociación del número de prueba puede venir del entorno y `whatsapp_channel` deja preparada la asociación persistente para producción.
