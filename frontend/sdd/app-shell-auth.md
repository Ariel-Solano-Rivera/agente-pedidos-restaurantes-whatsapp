# Shell, autenticación y cliente API

## Propósito y alcance

Inicia React, autentica al usuario de demostración mediante HTTP Basic y muestra navegación limitada por rol. No implementa registro, recuperación de contraseña ni gestión de usuarios.

## Fuente y dependencias

- Código: `index.html`, `src/main.tsx`, `src/App.tsx` (estado de sesión y vistas), `src/shared/routes.ts` (rutas de secciones), `src/features/auth/LoginPage.tsx` y `login.css` (inicio de sesión, etapa 11), `src/components/AppShell.tsx`, `src/components/AppShell.css`, `src/shared/theme.ts`, `src/shared/branding.ts`, `src/shared/api.ts`, `src/shared/Table.tsx`, `nginx.conf` y `public/tesis-logo.png`.
- API: `GET /api/v1/me` y los endpoints definidos por cada pantalla, incluido el canal interno de Pruebas RAG solo para ADMIN.
- Roles: `ADMIN`, `CAJA`, `COCINA` y `PLATFORM_ADMIN`.

## Comportamiento visible

- Guarda el token Basic codificado en `localStorage` solo para la demostración local.
- Cada sección principal tiene una ruta propia: `/inicio`, `/dashboard`, `/pedidos`, `/cocina`, `/operacion`, `/crm`, `/derivaciones`, `/pagos`, `/menu`, `/catalogo`, `/configuracion`, `/usuarios`, `/pruebas-rag` y `/plataforma/{dashboard,negocios,pagos}`. La navegación usa enlaces reales y History API: se puede abrir una sección autorizada directamente, recargarla y usar Atrás/Adelante. El servidor sirve `index.html` para esas rutas y conserva el proxy `/api/`.
- Una ruta desconocida o prohibida se sustituye por `/inicio` para cuentas de restaurante o `/plataforma/dashboard` para `PLATFORM_ADMIN`. El backend sigue validando permisos; tras cerrar sesión se vuelve a `/`, y una ruta directa conserva su destino mientras se inicia sesión.
- El contrato de sesión usa `email`, `restaurantId` y `roles`; los componentes no asumen un campo `username` inexistente.
- Verifica la sesión al arrancar y, si falla, muestra el inicio de sesión rediseñado (etapa 11):
  - en escritorio, un panel de marca (logo de la tesis, «Pedidos por WhatsApp, cocina y caja en un solo lugar», tres beneficios con icono y la nota de datos ficticios) junto a la tarjeta del formulario; en tableta y móvil, la marca pasa a una franja superior;
  - campos «Usuario o correo» y «Contraseña» de 48 px con `autocomplete`, botón para mostrar u ocultar la contraseña (`aria-pressed`), error con icono vinculado por `aria-describedby` y botón «Iniciar sesión» que muestra «Ingresando…»;
  - «Cuentas de demostración»: Plataforma, Administración, Caja y Cocina de Mar Azul, y Administración de Sierra Verde. Un clic rellena correo y contraseña (`password`) y marca la elegida. Son las de `docs/guia-ejecucion.md`, solo para la demostración local.
- Permite cerrar sesión desde el menú.
- Estructura general (rediseño, etapa 1), con el sistema de diseño (`sistema-de-diseno.md`):
  - Menú lateral con fondo del color principal configurado en la marca (`--brand-primary`), logo (el del restaurante si existe; ver `marca.md`) e **Inicio** como acceso raíz separado, sin divisor visual con los grupos que siguen: **Operación** (Pedidos, Cocina, Operación diaria y Pagos; los dos últimos solo ADMIN y CAJA), **CRM** (Mensajes y Derivaciones, solo ADMIN y CAJA), **Carta** (Menú, Catálogo) y **Administrador** (Dashboard, Usuarios y Configuración, solo ADMIN; Finanzas se añade con su página). No existe el grupo «Ajustes». `PLATFORM_ADMIN` no recibe esas secciones ni una marca de restaurante: solo ve el grupo **Plataforma** con «Dashboard», «Negocios» y «Pagos mensuales». El aislamiento es explícito: aunque una entrada tenant no declare roles, nunca aparece ni puede abrirse desde una sesión de plataforma. Cabecera y pie permanecen fijos dentro de los `100svh`; solo la navegación central se desplaza cuando no cabe. El texto usa blanco sobre una marca que cumple AA contra blanco; si el backend marca contraste insuficiente, usa tinta oscura sobre el mismo color principal. El elemento activo invierte fondo y texto y conserva `aria-current="page"`. Configuración usa el icono `sliders` (tres controles deslizantes) para no confundirse con un engranaje genérico. Cada grupo tiene un encabezado que es un botón con `aria-expanded` y `aria-controls`, usable con teclado, que contrae o expande su lista (chevron que rota; sin movimiento con `prefers-reduced-motion`); el estado se recuerda por persona en `localStorage` (`restaurant.nav.collapsed.<correo>`, con `try/catch`) y se comparte entre el menú lateral y el menú móvil. En la barra compacta de tableta no hay encabezados y los grupos quedan siempre expandidos. `roles` solo oculta secciones que el backend negaría con 403; si se pide una vista no permitida, `App.tsx` muestra Inicio o «Dashboard» para plataforma.
  - Pie fijo del menú: preferencia de tema (Claro u Oscuro; ver `src/shared/theme.ts`; `AppShell` la comparte con Configuración → Apariencia mediante `ThemeContext`) y tarjeta del usuario con correo, rol en español y botón «Cerrar sesión».
  - Escritorio (≥ 1100 px): menú lateral fijo de 256 px. Tableta (768–1099 px): barra compacta de 96 px con icono y etiqueta corta; las opciones de tema quedan solo con icono, con nombre accesible y tooltip. Móvil (< 768 px): barra superior con logo, título de la sección y botón «Menú», que abre un menú de pantalla completa (`<dialog>` modal con foco atrapado y Esc) con elementos de 56 px, tema, usuario y «Cerrar».
  - Enlace «Saltar al contenido»; al cambiar de sección el foco pasa al contenido principal y la vista vuelve arriba.
  - Tema: `useThemePreference` lee la preferencia por persona en `localStorage` (`restaurant.theme.<correo>`, con `try/catch`); por defecto Oscuro para COCINA y Claro para los demás. La opción «Sistema» se retiró (segunda ronda, bloque A): si estaba guardada, se lee como Claro. Pone `data-theme` en `<html>` y lo quita al cerrar sesión. No se envía al backend.
  - Marca: `applyBranding` marca `data-brand-contrast="low"` cuando `contrast` de `GET /branding` dice que el color principal no cumple AA; el panel no calcula contraste.
  - Todas las páginas, incluido el inicio de sesión, usan el sistema de diseño. `styles.css` se retiró en la etapa 11; las reglas base (`box-sizing`, `body`) viven en `design/components.css`.
- `index.html` declara `lang="es"`, `meta viewport` (antes faltaba y el panel se veía como escritorio reducido en móviles), `color-scheme`, título «Panel del restaurante», icono y precarga de Geist.
- Orden de estilos en `main.tsx`: `design/tokens.css`, `design/components.css` y luego los de cada página.
- Centraliza solicitudes JSON, encabezado `Authorization`, carga inicial y presentación de errores de API.

## Validaciones y errores

- El shell ofrece Notificaciones a los roles del restaurante, con contador sin leer y campana móvil. El servidor aplica el aislamiento; el stream se reconecta tras cortes de red.
- Los avisos Sileo se colocan a la izquierda del contenido con un desplazamiento que respeta el ancho del menú lateral en escritorio y tableta. En móvil se alinean con el margen de la pantalla. El fondo del aviso coincide con la preferencia Claro u Oscuro.

- Un HTTP no exitoso se convierte en el mensaje de error de la API o del estado HTTP. Con credenciales incorrectas el backend responde 401 JSON sin `WWW-Authenticate`, así que el navegador no abre su diálogo nativo y el error aparece en el formulario.
- No infiere permisos en el cliente: el backend sigue siendo la autoridad.
- Al cambiar de cuenta, la ruta solicitada se revisa contra las secciones visibles del nuevo rol antes de mostrar contenido; no permite ver una sección tenant con identidad de plataforma.
- `localStorage` no es un mecanismo de autenticación de producción; reemplazarlo cuando se defina el mecanismo definitivo.

## Pruebas

- `npm run build` (comprueba tipos de `src/` y de `vite.config.ts` sin emitir archivos) y `npm run lint` (ESLint con reglas de TypeScript y de hooks de React). Las versiones quedan fijadas por `package-lock.json`.
- Prueba de humo de navegación: abrir `/pruebas-rag` directamente con ADMIN, recargar, volver con Atrás y comprobar la sustitución de una ruta sin permiso; abrir rutas directas servidas por nginx sin 404.
- Prueba de humo: `scripts/smoke.ps1` desde la raíz comprueba acceso, `GET /me` y la carga del panel en `:5173`; llama a la API directamente en `:8080`, no a través del proxy `/api`.
- Verificación visual con Chrome sin interfaz y sesión real: menú lateral a 1440 y 1180 px, barra compacta a 820 px, barra superior y menú de pantalla completa a 390 px, en tema claro y oscuro; sin desbordamiento horizontal. El ajuste del 2026-11-12 comprueba además fondo del color principal, cabecera y pie inmóviles y desplazamiento exclusivo de la navegación. Inicio de sesión a 1440 y 390 px: una cuenta de demostración rellena el formulario, credenciales incorrectas muestran el error en la página y un ingreso como COCINA llega a Inicio en tema oscuro.

## TBD / exclusiones

- Sesiones seguras, renovación, recuperación de contraseña, gestión de usuarios y accesibilidad avanzada.
