# Persistencia, migraciones y datos ficticios

## Propósito y alcance

Describe las migraciones PostgreSQL que sostienen el incremento administrativo. Especifica la implementación existente; el modelo conceptual aprobado sigue siendo `Planificacion/modelo-base-datos.md`.

## Fuente y dependencias

- Migraciones: `src/main/resources/db/migration/V1__administrative_schema.sql` a `V27__bank_catalog_and_customer_choice.sql`.
- Arranque: Flyway se ejecuta por JDBC solo durante inicio; las rutas usan R2DBC.

## Reglas implementadas

- V33 crea `conversation_media` para guardar hasta 5 MB de imagen/PDF recibido por mensaje de WhatsApp, aislado por restaurante y conversación. La asociación válida con el pago conserva su propia copia en `payment_receipt`; el mensaje sigue visible en CRM aunque no se pueda asociar al pedido.
- V34 añade `conversation.agent_reset_at`: separa el contexto futuro de Dinia sin borrar mensajes, pedidos, pagos ni la identidad telefónica de la conversación.

- V29 crea `panel_notification` y `panel_notification_read` por restaurante y usuario, con triggers transaccionales de pedidos, derivaciones, mensajes bajo control humano y pagos. V30 limita el aviso de pedido al alta `PENDING_DECISION` y borra los avisos históricos `ORDER_STATUS` con sus lecturas; no altera los pedidos ni su historial. V31 retira el trigger de `payment_notification` y los avisos `MESSAGE_REVIEW` anteriores; las tareas `STAFF` permanecen en CRM. El texto no incluye secretos ni contenido de mensajes.
- V32 crea `panel_notification_hidden` por restaurante, evento y usuario. Ocultar avisos leídos no borra `panel_notification` ni la lectura de otro usuario.

- Entidades dependientes incluyen `restaurante_id`; datos semilla contienen dos restaurantes ficticios.
- `restaurant` conserva nombre obligatorio, dirección y contacto opcionales propios; el perfil administrativo los actualiza sin migración, pues las tres columnas ya existen desde V1.
- El esquema incluye menú, disponibilidad, movimientos, configuración, pedidos históricos, pagos, conversaciones, derivaciones, tareas compartidas e idempotencia.
- `dashboard_task` se filtra por `restaurante_id`, conserva fecha programada y admite únicamente los estados `SCHEDULED`, `COMPLETED` o `CANCELLED`; la pantalla Inicio solo lee las tareas programadas.
- `dish_image` usa la clave compuesta `(restaurante_id,dish_id)`, admite solo JPEG/PNG/WebP y limita el binario a 2 MB; desde el bloque D el backend guarda siempre `image/webp`; la semilla no contiene imágenes reales.
- `order_status_history` conserva estado anterior/nuevo, motivo libre, `reason_code`, actor, `actor_role` (`ADMIN|CAJA|COCINA`), `change_type` (`AVANCE|RETROCESO|DESHACER`) y correlación; un `RETROCESO` exige `reason_code` (CHECK). `idempotency_operation` deduplica la acción por pedido.
- V10 añade `restaurant.timezone` (por defecto `America/Guayaquil`), un CHECK con los ocho estados de pedido, `UNIQUE(restaurante_id,id)` en `customer_order` y un índice por restaurante y fecha. También siembra 28 pedidos ficticios con IDs `md5('t1-order-N')::uuid` (24 de Mar Azul, 4 de Sierra Verde) repartidos en 60 días, todos los estados, modalidades y estados de pago, con historial coherente, pagos y un retroceso de ejemplo; los teléfonos usan el prefijo ficticio `+593 000 000`.
- `menu_presentation` y `catalog_ingredient` son catálogos aislados por restaurante y únicos por nombre. No son FKs de las opciones de plato, para que una edición o baja posterior no modifique configuraciones o ventas históricas.
- Restricciones evitan saldo o precio negativo en las tablas definidas y FKs relacionan recursos del mismo restaurante cuando están modeladas.
- V11 añade `availability.tracked` (por defecto `TRUE` para las variantes existentes): indica si la variante controla cantidad. Los platos creados desde el panel nacen con `tracked=false` y el primer ajuste de disponibilidad lo activa.
- V12 crea `customer` (único por `(restaurante_id, phone)`), añade `customer_id` con FK compuesta a `conversation` y `customer_order` (rellenado por teléfono), crea `conversation_message` (autor `CUSTOMER|AGENT|STAFF`, cuerpo de 1 a 2000 caracteres, `external_message_id` único por restaurante, FK compuesta a la conversación, `STAFF` exige `author_user_id`) y CHECK de `conversation.control_mode` y `human_handoff.status`. Siembra 7 conversaciones ficticias (6 de Mar Azul, 1 de Sierra Verde) con mensajes y derivaciones abiertas, en atención y resueltas.
- V13 crea `restaurant_branding` (PK `restaurante_id`, colores `#RRGGBB` en mayúsculas con CHECK, logo `BYTEA` de hasta 2 MB con tipo `image/png|jpeg|webp`, ambos nulos o ambos presentes, `updated_by`/`updated_at`). Siembra el tema por defecto para Mar Azul y una marca verde ficticia para Sierra Verde.
- V14 (segunda ronda, bloque D) renombra «X extra» a «X» en `catalog_ingredient` y `extra_option` cuando no choca con un nombre existente, sin tocar `order_unit_option.name_snapshot` ni borrar filas (en la semilla: «Camarón extra» pasa a «Camarón»).
- V15 habilita `pg_trgm` y `unaccent`, crea `whatsapp_channel` sin secretos, añade a `conversation` la identidad externa única por restaurante/canal/remitente y añade a `conversation_message` el estado del procesamiento del agente (`PROCESSING`, `RESPONDED`, `HANDOFF`, `SKIPPED`, `FAILED_RETRYABLE` o `REVIEW_REQUIRED`).
- V16 añade `restaurant.active`, las cuentas globales independientes `platform_user`, la auditoría `platform_audit_log` y la idempotencia `platform_idempotency_operation`. Si el restaurante está inactivo, su `app_user` no autentica; no se borra información de negocio. Siembra únicamente `platform@tesis.test` para la demostración local.
- V17 crea `platform_business_billing` (una tarifa configurable por restaurante: monto mensual no negativo, moneda ISO y día 1–31) y `platform_monthly_payment` (una constancia manual única por negocio y período, con monto, moneda y vencimiento copiados). La semilla configura valores ficticios y un pago de demostración del período actual; no integra pasarelas ni instrumentos financieros.
- V18 crea `conversation_cart` (uno por conversación), sus unidades y opciones por unidad. Conserva modalidad y datos de revisión hasta enlazar el pedido creado; no incorpora reservas ni pagos. V19 añade `checkout_step` (`ITEMS`, `FULFILLMENT`, `NAME`, `ADDRESS`, `ZONE`, `PICKUP_TIME`, `CONFIRMATION` o `SUBMITTED`) para reanudar el checkout conversacional sin requerir formulario.
- V20 habilita la opción ficticia de retirar «Pescado» solo en el Encebollado de Mar Azul, por identificadores del restaurante, plato y opción. La semilla histórica V2 no se altera.
- V21 agrega al restaurante un par opcional de coordenadas de salida y a cada zona un radio máximo opcional en km; siembra centro de Cuenca como origen ficticio de Mar Azul y 5 km para su zona central. No conserva coordenadas de clientes ni altera pedidos históricos.
- V22 agrega `operation_settings.delivery_flat_fee` y `conversation_cart.delivery_fee_snapshot`, con controles de no negatividad; congela en carritos ya avanzados la tarifa previa de su zona y siembra $2,00 para Mar Azul Ficticio. El checkout nuevo no consulta las zonas.
- V24 agrega `operation_settings.bot_enabled` (true por defecto), `conversation.whatsapp_phone_number_id` y `conversation_message.delivery_status` (`PENDING|SENT|FAILED` para respuestas STAFF del canal WhatsApp). Elimina las columnas `reception_paused` y `pause_reason`; el control visible afecta solo a Dinia, no a la creación de pedidos.
- V25 crea `bank_transfer_account` (una cuenta por restaurante), `order_conversation_link` (enlace permanente tras reutilizar el carrito), `payment_receipt` (archivo privado, hash e intento) y `payment_notification` (último aviso automático o pendiente para personal). `payment` conserva cuenta congelada, intento vigente, aviso y motivo de rechazo; una solicitud conversacional crea un pago en su misma transacción.
- V26 migró sin perder filas la cuenta bancaria única a varias cuentas por restaurante: incorporó `id`, `created_at` e `is_default`. V27 retira esa marca y su índice.
- V27 migra los nombres de bancos de cuentas existentes a `bank_catalog` por restaurante, enlaza cada cuenta con `bank_catalog_id` mediante clave foránea compuesta y elimina `bank_name` e `is_default` de la cuenta. Desde el 12 de diciembre, `payment.bank_snapshot` admite una lista JSON de cuentas ofrecidas al aceptar el pago por transferencia o el objeto individual histórico. El aviso es opcional y el comprobante del intento vigente habilita la revisión. Sin migración. No elimina cuentas existentes.
- V23 (aprobada el 2026-12-06) agrega a `conversation_cart` la huella del resumen mostrado y la respuesta que lo mostró. Crea `agent_tool_call` (una fila por función pedida: nombre, huella SHA-256 de argumentos, código, duración, `correlation_id`, única por mensaje y orden) y `agent_turn` (tokens de entrada, en caché, de salida y de razonamiento por mensaje procesado). Ninguna de las dos guarda argumentos, resultados ni datos personales.
- Credenciales de demostración se regeneran como BCrypt en la migración V5 y son solo para entorno local.

## Pruebas

- Arranque Docker y las pruebas de integración (Testcontainers) aplican Flyway V1 a V27 correctamente.
- La prueba de humo valida aislamiento entre los dos restaurantes ficticios.

## TBD / exclusiones

- No modificar migraciones ya aplicadas; agregar una nueva versión para cambios.
- Completar el modelo tras aprobar reserva, pagos, cancelaciones, privacidad y las restricciones de concurrencia asociadas.
- Pendiente: claves foráneas compuestas `(restaurante_id, …)` de `order_unit`, `order_unit_option`, `payment` y `order_status_history` hacia `customer_order` (V10 ya creó la clave única necesaria) y CHECK de estados de pago cuando ADR-001 los apruebe.


## V28: pedido enviado (2026-12-14)

`V28__delivery_dispatched_status.sql` amplía `customer_order_status_chk` con `DISPATCHED`; no transforma pedidos históricos ni agrega columnas. Los ingredientes informativos permanecen en `dish.informational_ingredients`, existente desde V1.
