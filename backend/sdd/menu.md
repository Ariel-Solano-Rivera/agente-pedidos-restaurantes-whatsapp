# Módulo de menú

## Propósito y alcance

Consulta categorías y platos del restaurante, y permite a ADMIN crear un plato con sus opciones permitidas provenientes del catálogo. Sus tablas vigentes alimentan directamente la recuperación textual de `menu-rag`; este módulo no genera respuestas.

## Fuente y dependencias

- Código: `menu/MenuController.java`.
- Tablas: `category`, `menu_presentation`, `catalog_ingredient`, `dish`, `sellable_variant`, `extra_option`, `removable_ingredient`, `preparation_instruction`, `availability`, `dish_image`.
- Consumidores: panel de menú y `menurag/MenuRagService`.

## Contratos y permisos

- `GET /menu/categories`, `GET /menu/dishes`, `GET /menu/dishes/{id}` y `GET /menu/dishes/{id}/image`: usuario autenticado del restaurante.
- `POST /admin/categories`, `PUT /admin/categories/{id}`, `POST /admin/dishes`, `PUT /admin/dishes/{id}`, `PATCH /admin/dishes/{id}/active`, `DELETE /admin/dishes/{id}` y `POST /admin/dishes/{id}/image`: ADMIN.
- Alta de plato exige categoría, presentación activa propia, una o más variantes y precio mayor que cero; extras y retirables enviados deben referenciar ingredientes activos propios.

## Validaciones y efectos de estado

- Todas las lecturas y escrituras filtran el restaurante autenticado.
- Cada plato devuelve `available`: verdadero si alguna variante está activa, no tiene `sold_out` y, cuando `availability.tracked` es verdadero, le queda al menos una unidad libre (`on_hand - reserved > 0`). Las variantes sin cantidad controlada (`tracked=false`) cuentan como disponibles mientras no estén agotadas. Cada variante expone `tracked`. `available` es independiente de `active` (visibilidad).
- Crear plato verifica que la categoría exista en el restaurante (no comprueba que esté activa) y que cada referencia del Catálogo sea del restaurante y esté activa; copia sus nombres a opciones del plato y crea disponibilidad inicial en cero y **sin control de cantidad** (`tracked=false`) para cada variante dentro de una transacción reactiva. El nombre del plato no se recorta al crearlo (sí al editarlo).
- Editar cambia categoría, nombre, descripción, la presentación y precio de la primera variante por orden alfabético de nombre (al renombrarla puede cambiar cuál es la primera), y reemplaza extras y retirables en una transacción. Cada opción se valida contra el catálogo activo del restaurante y copia su nombre; listas vacías los quitan. Una imagen opcional usa la carga existente. Activar/desactivar solo cambia `dish.active`.
- Eliminar borra imagen, opciones, disponibilidad y variantes dentro de una transacción; se rechaza con 409 cuando alguna variante registra movimientos de disponibilidad, preservando la trazabilidad.
- Las opciones opcionales vacías se interpretan como listas vacías.
- `removable_ingredient.removable` distingue un ingrediente informativo de una opción autorizada para retirar. V20 activa `Pescado` solo en el Encebollado ficticio de Mar Azul; el panel y `menu-rag` deben tratar únicamente los registros con `removable=true` como retirables.
- La imagen (bloque D) se lee con un límite de 2 MB (413 `IMAGE_TOO_LARGE`), se valida por su firma real como PNG, JPEG o WebP ignorando el tipo declarado (400 `IMAGE_INVALID_TYPE`; vacío 400 `IMAGE_EMPTY`), se convierte con `common/ImageService` (lado máximo 1600 px, WebP con calidad 0,82, transparencia conservada) en `Schedulers.boundedElastic()` y se guarda siempre como `image/webp` con la clave del restaurante y plato; un nuevo envío reemplaza la previa. Las imágenes guardadas antes del bloque D se mantienen en su formato hasta que se vuelvan a subir.
- Nombres de extras: V14 renombra en `catalog_ingredient` y `extra_option` los elementos «X extra» a «X» cuando no existe ya «X» (sin tocar `order_unit_option.name_snapshot`); la palabra «extra» la calcula el panel. Si coexistieran «X» y «X extra», se dejan y queda como TBD.

## Pruebas

- `MenuAvailabilityIntegrationTest` (Testcontainers): plato con stock disponible y agotado al llegar a cero tras un ajuste, que luego repone el stock porque la base de pruebas es compartida; plato nuevo sin cantidad controlada disponible hasta marcarse agotado; Sierra Verde no ve el menú de Mar Azul.
- Consulta autenticada de platos desde `scripts/smoke.ps1`.

## TBD / exclusiones

- **TBD:** ¿cómo marca ADMIN/CAJA un plato como agotado o pasa una variante a «sin control de cantidad» desde el panel? Hoy `sold_out` solo se cambia por base de datos y el primer ajuste activa el control. ¿Una reserva futura debe validar stock en variantes sin control?
- **TBD:** ¿la categoría debe estar activa para crear o editar un plato?
- Edición de instrucciones y múltiples presentaciones, auditoría de cambios de menú. El RAG textual actual no materializa un índice; sincronización/invalidez será necesaria si se incorporan embeddings.


## Ingredientes informativos del plato (2026-12-14)

`dish.informational_ingredients` ya existía. ADMIN ahora puede enviarlo en POST y editarlo en PUT mediante `informationalIngredients` (hasta 1000 caracteres); cadena vacía lo borra y omitirlo en PUT conserva el valor anterior para clientes antiguos. `GET /menu/dishes` lo entrega como `ingredients`. Es texto descriptivo verificado por ADMIN, distinto de extras opcionales y de ingredientes autorizados para retirar. No requiere migración.
