# Marca e información del restaurante

Las coordenadas guardadas en Configuración se usan para crear un enlace de Google Maps que Dinia comparte con clientes que preguntan por el local o por el retiro. La dirección escrita y el punto se consultan en cada turno. El enlace representa el punto exacto marcado por ADMIN y se omite si no hay coordenadas.

## Sugerencia de dirección (2026-12-12)

La dirección sugerida combina la calle base de Nominatim con una transversal solo si Overpass encuentra un nodo vial compartido con otra calle nombrada a menos de 85 metros del punto. Excluye servicios, senderos, escaleras y vías ciclistas como transversales. Escoge el cruce más cercano, no una calle paralela. Consulta `https://ovp.dresel.systems/api-sa` por defecto, configurable con `OVERPASS_BASE_URL`, con un radio de 110 metros, tiempo máximo de diez segundos y salida limitada a 2 MB. Si Overpass no responde, conserva la dirección base. El resultado usa el caché existente por punto. El texto siempre queda sujeto a revisión de ADMIN antes de guardar.

Administración resuelve una selección del mapa del local sin escribir en el perfil. Solo ADMIN puede consultar. Se valida el par antes de enviarlo al proveedor y se limita el tráfico total de la instancia. Se prueba con respuestas simuladas de una calle de Cuenca y un punto sin calle, sin enviar datos reales.

- `POST /admin/business-profile/address-suggestion` recibe `{latitude,longitude}` y devuelve `{address}` con calle, número y localidad disponibles, o 204 sin calle utilizable. Errores 400 por punto inválido, 403 por permisos, 429 por límite local y 503 por fallo del proveedor.
- `administracion/RestaurantAddressLookup.java` consulta la capa de direcciones de Nominatim en español con las coordenadas del local redondeadas a seis decimales. El proveedor no recibe el nombre, la dirección escrita, el contacto ni datos de pedidos. Se identifica la aplicación y se aplica un plazo de cinco segundos. La calle más cercana puede diferir de la real.
- Despliegue de pruebas con una sola instancia, caché en memoria de hasta 256 puntos por 24 horas y una consulta externa por segundo como máximo. Según la [política de Nominatim](https://operations.osmfoundation.org/policies/nominatim/), el límite es para toda la aplicación. Antes de escalar a varias instancias, centralizar el límite o configurar otro servicio compatible con `NOMINATIM_BASE_URL`. Solo para ubicaciones públicas de locales seleccionadas por ADMIN. Sin búsquedas automáticas al teclear ni consultas periódicas.

## Propósito y alcance

El campo `address` de Información del negocio se comparte con Dinia como dirección pública para el retiro de pedidos. Los cambios guardados se reflejan en el siguiente turno sin reiniciar. El agente no obtiene el contacto administrativo ni las coordenadas de reparto mediante esta consulta.

Guarda y entrega la marca del restaurante del usuario autenticado: color principal, color secundario y logo o foto del local. También entrega y actualiza su nombre, ubicación o dirección y contacto. Calcula los avisos de contraste WCAG AA. El panel aplica la marca; solo ADMIN modifica la marca o información.

## Fuente y dependencias

- Código: `administracion/BrandingController.java`, `administracion/BusinessProfileController.java` (API), `administracion/BrandingPolicy.java` (formato de color, contraste y tipo real de imagen) y `common/ImageService.java` (conversión a WebP, compartida con las fotos de platos).
- Tablas o migraciones: `restaurant` (V1; columnas `name`, `address`, `contact`), `restaurant_branding` (V13), `audit_log`.
- Consumidores: `frontend/src/shared/branding.ts`, `features/configuracion/SettingsPage.tsx`, y `components/AppShell.tsx`.

## Contratos y permisos

- `GET /branding` (todos los roles) devuelve `{primaryColor, secondaryColor, hasLogo, updatedAt, contrast[]}`. Si el restaurante no tiene fila, responde con el tema por defecto `#0A3165` / `#0A5EAE`.
- `GET /branding/logo` (todos los roles) devuelve el binario con su tipo detectado y `Cache-Control: no-cache`; sin logo, 404 `LOGO_NOT_FOUND`.
- `PUT /admin/branding` (ADMIN), cuerpo `{primaryColor, secondaryColor}`: guarda los colores y devuelve la marca con el contraste recalculado.
- `POST /admin/branding/logo` (ADMIN), `multipart/form-data` con `file`: guarda o reemplaza el logo, siempre convertido a WebP (bloque D).
- `DELETE /admin/branding/logo` (ADMIN): quita el logo.
- CAJA y COCINA reciben 403 `FORBIDDEN` en las rutas `/admin/branding*`.
- `GET /admin/business-profile` y `PUT /admin/business-profile` (ADMIN) leen o reemplazan `{name, address, contact, deliveryLatitude, deliveryLongitude}` del restaurante autenticado. Las coordenadas opcionales marcan el local y se conservan al omitirlas. Para quitarlas, PUT acepta `clearDeliveryOrigin:true` sin coordenadas. Enviarlas junto a esa opción da 400. CAJA y COCINA reciben 403 `FORBIDDEN`.

## Validaciones y efectos de estado

- Colores: formato `#RRGGBB` (se recorta y se guarda en mayúsculas); en otro caso, 400 `COLOR_INVALID`. La base lo refuerza con un `CHECK '^#[0-9A-F]{6}$'`.
- **Contraste (WCAG 2.x, AA para texto normal, umbral 4,5:1).** Se mide cada color de marca **contra el blanco `#FFFFFF`**, porque en el panel:
  - el principal es el fondo de botones y de la barra lateral, con texto blanco;
  - el secundario es el fondo de acciones con texto blanco, y también el color de textos, barras y gráficos sobre tarjetas blancas.
  - `contrast[]` trae `{color, usage, against, ratio (2 decimales), passesAA}`. Es un **aviso**: guardar con contraste insuficiente está permitido.
- Logo:
  - se lee de forma reactiva con un límite de 2 MB (si lo supera, 413 `LOGO_TOO_LARGE`);
  - el tipo se detecta por la firma de los primeros bytes (PNG `89 50 4E 47 0D 0A 1A 0A`, JPEG `FF D8 FF`, WebP `RIFF….WEBP`), ignorando la extensión y el tipo declarado; si no coincide, 400 `LOGO_INVALID_TYPE`; un archivo vacío da 400 `LOGO_EMPTY`;
  - se convierte a WebP (lado máximo 1600 px, calidad 0,82, transparencia conservada) en `Schedulers.boundedElastic()` y se guarda con `logo_content_type = image/webp`; un logo guardado antes del bloque D conserva su formato hasta que se reemplace;
  - se guarda en `BYTEA` mediante R2DBC, sin E/S bloqueante.
- Cada cambio actualiza `updated_by` y `updated_at`.
- Información del negocio: `name` es obligatorio, se recorta y admite hasta 120 caracteres; `address` y `contact` son opcionales, se recortan, admiten hasta 300 y 120 respectivamente y se guardan como `NULL` cuando quedan vacíos. Ninguno permite caracteres de control. Latitud y longitud se envían juntas y respetan ±90/±180. Errores: `BUSINESS_NAME_REQUIRED`, `BUSINESS_FIELD_TOO_LONG`, `BUSINESS_FIELD_INVALID` o `DELIVERY_ORIGIN_INVALID`.

## Aislamiento, trazabilidad e idempotencia

- La clave primaria es `restaurante_id`, que sale siempre del usuario autenticado: cada restaurante solo ve y cambia su propia marca.
- Cada cambio registra `BRANDING_COLORS_UPDATE`, `BRANDING_LOGO_UPDATE` o `BRANDING_LOGO_DELETE` en `audit_log`, con usuario y `correlation_id`.
- Cada guardado de información registra `RESTAURANT_PROFILE_UPDATE` sobre la entidad `RESTAURANT`, con usuario y `correlation_id`.
- Las operaciones son idempotentes por naturaleza (reemplazo del valor) y no usan `Idempotency-Key`.

## Pruebas

- `RestaurantAddressLookupTest` simula proveedor, formato, caché, límite y fallo externo. `BusinessProfileIntegrationTest` verifica además permisos y coordenadas inválidas en la consulta y distingue omitir el punto de quitarlo conservando la dirección.

- `BrandingPolicyTest`: formato y normalización, contraste (21:1 para negro sobre blanco, límite de `#767676`) y detección de PNG, JPEG y WebP frente a SVG o GIF renombrados.
- `BrandingIntegrationTest` (Testcontainers): lectura para todos los roles, 403 para CAJA, color inválido, normalización y avisos, auditoría, SVG renombrado como `.png` rechazado, 413 por tamaño, PNG declarado como JPEG guardado y servido como `image/webp` (firma `RIFF`), borrado y aislamiento con Sierra Verde. `ImageServiceTest`: PNG, JPEG y WebP de entrada, reducción a 1600 px con proporción y transparencia, y rechazo de SVG o PNG truncado con el prefijo del llamador.
- `BusinessProfileIntegrationTest` (Testcontainers): ADMIN lee y actualiza su restaurante, CAJA recibe 403, nombre vacío devuelve 400, Sierra Verde queda aislado y el guardado deja una auditoría.

## TBD / exclusiones

- **TBD:** ¿el logo debe mostrarse también en el login? Hoy el login aparece antes de saber el restaurante y usa el logo de la tesis.
- Tipografías, tema oscuro y colores adicionales (estado, fondo).
