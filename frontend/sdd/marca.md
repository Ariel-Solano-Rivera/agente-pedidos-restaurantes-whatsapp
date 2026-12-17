# Configuración: información y marca del restaurante

## Ubicación del local (2026-12-12)

La sugerencia puede incluir una calle transversal verificada por una intersección cercana. Si no se identifica, presenta la calle principal y el texto sigue editable. El aviso pide revisar ambas calles, el número y la referencia antes de guardar.

ADMIN puede revisar el punto y la dirección pública juntos. Al marcar el local, arrastrar el marcador o usar «Ubicación actual», el formulario sugiere una dirección editable. Solo se consulta el último punto elegido, nunca al cargar el perfil ni al escribir. Una edición manual tiene prioridad sobre una respuesta tardía. Si no hay calle o falla el servicio, se conserva el texto y se permite escribirlo. Quitar punto conserva la dirección. Descartar restaura los dos valores y Guardar información los persiste juntos. Dinia usa la dirección guardada para el retiro.

«Buscar dirección del punto» repite la consulta para un marcador existente. Si el usuario ya escribió una dirección en el borrador y mueve el marcador, puede aplicar la nueva sugerencia con «Usar dirección sugerida». Durante la búsqueda se puede escribir para cancelarla o descartar el borrador. El guardado espera al resultado o la edición manual. La interfaz identifica OpenStreetMap y advierte que se debe usar la ubicación actual solo en el local.

`businessLocation.ts` agrupa los cambios durante 1,1 segundos y llama a `POST /admin/business-profile/address-suggestion`. Al quitar el marcador previamente guardado, el PUT de perfil incluye `clearDeliveryOrigin:true`. `businessLocation.test.ts` cubre una calle de Cuenca, ausencia de datos, errores, edición manual, descarte, eliminación y dos selecciones rápidas.

## Configuración de transferencias (2026-12-11)

Configuración → Transferencias muestra a ADMIN la lista de cuentas sin marca de predeterminada. «Agregar cuenta» abre un diálogo con banco elegido del Catálogo, tipo, número, titular, identificación y correo opcionales; cada fila permite editar y eliminar con confirmación. Usa `GET|POST /admin/transfer-accounts` y `PUT|DELETE /admin/transfer-accounts/{id}`. Presenta carga, vacío, error y guardado; si no hay bancos activos, indica crear uno en Catálogo → Bancos. Tras aceptar un pedido de transferencia, Dinia muestra todas las cuentas en un solo mensaje y pide directamente el comprobante. Nunca solicita claves. Las cuentas previas se conservan al migrar y los pagos con cuenta elegida mantienen su copia bancaria.

## Propósito y alcance

Sección «Configuración», solo para ADMIN: editar la información del negocio (nombre, ubicación o dirección y contacto), el color principal y el secundario, subir, reemplazar o quitar el logo, y ver los avisos de contraste. El panel aplica la marca del restaurante del usuario con variables CSS para todos los roles.

## Fuente y dependencias

- Código:
  - `src/features/configuracion/SettingsPage.tsx`, `DeliveryOriginMap.tsx` y `settings.css` (rediseño, etapa 10; selector de ubicación);
  - `src/shared/branding.ts` (`useBranding`, `applyBranding`) y `src/shared/theme.ts` (`ThemeContext`, `useTheme`);
  - `src/App.tsx` y `src/components/AppShell.tsx` (entrada «Configuración», logo en el menú lateral, la barra superior móvil y el menú de pantalla completa, y proveedor del tema);
  - en `src/design/tokens.css`, las variables de marca y su variante de bajo contraste.
- API o estado compartido: `GET` y `PUT /admin/business-profile`; `GET /branding`, `GET /branding/logo`, `PUT /admin/branding`, `POST /admin/branding/logo` y `DELETE /admin/branding/logo`.
- Roles: todos leen y aplican la marca; solo ADMIN ve «Configuración» (el backend responde 403 a los demás).

## Comportamiento visible

- **Tema:** `src/design/tokens.css` define `--brand-primary` (`#0a3165`) y `--brand-secondary` (`#0a5eae`) como marca por defecto, y deriva del principal sus variantes de interacción y contraste (`--brand-primary-hover`, `--brand-primary-soft` y `--brand-primary-line`).
  - Tras iniciar sesión, `useBranding` lee `GET /branding` y fija las dos variables en `document.documentElement`. Al cerrar sesión se quitan.
  - El principal colorea botones y toda la superficie de la barra lateral; el secundario, acciones, acentos, barras y gráficos. La barra usa blanco para su contenido cuando el color principal cumple AA contra blanco y tinta oscura cuando el backend informa contraste insuficiente, sin sustituir el color configurado.
  - Con logo, el menú lateral y la barra superior móvil lo muestran en lugar del logo de la tesis (Inicio ya no muestra el logo desde la etapa 1 del rediseño).
  - Si `contrast` indica que el color principal no cumple AA contra blanco, `applyBranding` pone `data-brand-contrast="low"` y la acción usa el color por defecto (ver `sistema-de-diseno.md`).
- **Configuración** tiene las pestañas **Información del negocio**, **Marca**, **Transferencias** y **Apariencia**. Los ajustes de negocio y marca usan filas con título y explicación; Transferencias muestra una lista con acciones por cuenta y diálogo de edición.
- **Información del negocio:** carga y guarda el perfil del restaurante autenticado. El nombre es obligatorio (hasta 120 caracteres); ubicación o dirección (hasta 300) y contacto (teléfono, WhatsApp o correo; hasta 120) son opcionales. El punto de salida opcional se elige en un mapa navegable: clic, arrastre del marcador o botón «Ubicación actual». Este último solicita permiso de geolocalización al navegador solo al pulsarlo; al recibir coordenadas válidas centra el mapa y mueve el marcador. Mientras busca, muestra progreso; si el permiso se deniega, no hay soporte, falta un contexto seguro, se agota el tiempo o falla la ubicación, informa el motivo y mantiene la selección manual como alternativa. Sin punto guardado el mapa empieza en el centro ficticio de Cuenca, sin seleccionarlo automáticamente. Muestra las coordenadas elegidas con seis decimales, permite quitarlas y solo las persiste al pulsar «Guardar información»; «Descartar cambios» restaura el punto guardado. La tarifa de entrega vigente es fija y se configura en Operación diaria: cambiar este punto no recalcula la tarifa. Muestra carga, cambios pendientes, descarte, error y confirmación; la dirección o el contacto vacíos se guardan como `null`. Dinia puede comunicar la dirección guardada en WhatsApp y Pruebas RAG. El contacto administrativo y las coordenadas quedan fuera de la respuesta.
- `DeliveryOriginMap` carga Leaflet de forma diferida al abrir la pestaña y solicita teselas estándar de OpenStreetMap con atribución visible. Si fallan las teselas, muestra un aviso de conexión. La selección usa el contrato existente `deliveryLatitude`/`deliveryLongitude`; no necesita clave de mapas.
- **Marca → Colores:**
  - cada color tiene una muestra clicable (selector nativo) y un campo hexadecimal con «#» fijo; solo admite 6 dígitos y avisa si el formato no es válido;
  - bajo cada color, el resultado de contraste que calculó el backend para el color **guardado**: «Cumple AA · 12,8:1» en verde o «Contraste insuficiente · 1,95:1» en rojo, con su uso. Mientras hay cambios sin guardar, dice «Guarda para que el sistema verifique el contraste»; el panel no calcula contraste;
  - vista previa en miniatura del panel (menú lateral con elemento activo, botón «Aceptar», enlace secundario y barras) con los colores elegidos. Si el principal guardado no cumple AA, la vista previa usa el color de acción por defecto, igual que el panel;
  - aviso ámbar si algún color guardado no llega a 4,5:1, y botones «Descartar cambios» y «Guardar colores».
- **Marca → Logo:** vista previa de 96 px (o «Sin logo»), «Subir logo» o «Reemplazar logo» (PNG, JPEG o WebP, hasta 2 MB; el servidor valida el contenido y lo guarda como WebP, bloque D) y «Quitar logo» con confirmación en un `<dialog>`. Debajo, la fecha de la última actualización y la nota de auditoría.
- **Apariencia:** tarjetas Claro y Oscuro (dos columnas; «Sistema» se retiró en la segunda ronda, bloque A) con una miniatura, una descripción y una marca de selección (`role="radio"`). Comparten estado con el selector del menú lateral a través de `ThemeContext`; la preferencia es por persona y se guarda solo en el navegador.
- Avisos de éxito o error con icono (6 s).

## Validaciones y errores

- El cliente revisa formato, tipo y tamaño solo para avisar antes; la validación real (formato, tipo por contenido, 2 MB y permisos) la hace el backend, y sus mensajes se muestran en la pestaña.
- El contraste lo calcula el backend; el cliente solo lo muestra (y, si el principal no cumple, aplica el color de acción por defecto). Mientras haya cambios sin guardar, se indica que el informe corresponde a los colores guardados.

## Estados de interfaz

- Carga de la marca, guardado en curso (controles deshabilitados), error en alerta y aviso de éxito («Colores guardados y aplicados al panel», «Logo actualizado», «Logo eliminado»).

## Pruebas

- Desde la interfaz (etapa 10): se guardó `#E0B43A` como principal; el backend devolvió 1,95:1 sin AA, el panel mostró «Contraste insuficiente», puso `data-brand-contrast="low"` y la vista previa usó el color por defecto. Después se restauraron `#0A3165` y `#0A5EAE`. Capturas de Marca en claro y Apariencia en oscuro.

- `npm run build` y `npm run lint`; el detector visual de Impeccable no señaló problemas. En el panel local se verificó que el mapa carga con atribución, que un clic cambia el borrador y activa Guardar, y que Descartar restaura las coordenadas guardadas. Los contratos siguen cubiertos por `BrandingIntegrationTest` y `BusinessProfileIntegrationTest`.
- Pendiente: inspección visual con la marca de Sierra Verde (`#1F5E3B` / `#2E7D4F`) en 1440, 768 y 390 px.

## TBD / exclusiones

- Otras pestañas de configuración (horarios, zonas y control de Dinia) y logo en el login (TBD en el backend).
- **TBD:** si el mapa se ofrece fuera de la demostración, ¿qué proveedor de teselas con disponibilidad garantizada se contratará? Las teselas estándar de OpenStreetMap se usan aquí para navegación manual de baja carga.
