# Seguridad, identidad y aislamiento por restaurante

## Propósito y alcance

Autentica usuarios ficticios con HTTP Basic y propaga el `restaurante_id` del usuario autenticado para que cada consulta y mutación quede aislada.

## Fuente y dependencias

- Código: `security/AppPrincipal.java`, `AppUserDetailsService.java`, `SecurityConfig.java`, `Tenant.java`, `administracion/MeController.java` y `administracion/RestaurantUserController.java`.
- Tablas: `app_user`, `restaurant`, `platform_user`.
- Consumidor: todas las rutas `/api/v1/**`.

## Contratos y permisos

- `GET /api/v1/me` devuelve id, correo, rol y restaurante de la sesión. Para `PLATFORM_ADMIN`, `restaurantId` es `null`: es la única identidad global y solo puede usar rutas `/platform/**` protegidas por su rol.
- `/actuator/health` y `GET|POST /webhooks/whatsapp` son públicos; `/api/**` exige autenticación; autorización específica se declara por endpoint. El webhook sustituye HTTP Basic por desafío/token en GET y firma HMAC de Meta en POST (ver `whatsapp.md`). Un 401 del panel devuelve JSON `{ "code":"UNAUTHORIZED", "message":"Usuario o contraseña incorrectos." }` sin `WWW-Authenticate`, para que el cliente web controle la recuperación en su formulario. Esto vale también para credenciales incorrectas: `httpBasic` usa el mismo punto de entrada, que no envía `WWW-Authenticate: Basic`, para que el navegador no abra su diálogo nativo (corregido en la etapa 11 del rediseño; antes solo se cumplía sin credenciales). Prueba: `LoginErrorIntegrationTest`.
- El rol se expone como `ROLE_ADMIN`, `ROLE_CAJA`, `ROLE_COCINA` o `ROLE_PLATFORM_ADMIN`.

## Validaciones y efectos de estado

- `Tenant.restaurantId()` obtiene el restaurante desde el principal, nunca desde cuerpo o URL del cliente, y rechaza explícitamente una identidad global para que `PLATFORM_ADMIN` no pueda llegar a datos tenant. La excepción aprobada es `PlatformDashboardController`: usa consultas globales propias y devuelve exclusivamente conteos agregados por negocio, sin PII, cuerpo de mensajes, conversaciones, pedidos ni datos de menú.
- Las consultas documentadas de los módulos filtran `restaurante_id`; las FKs y claves del esquema refuerzan la pertenencia.
- Las contraseñas de demostración se almacenan con hash BCrypt y solo corresponden a datos sintéticos.
- La carga de usuarios tenant exige `app_user.active AND restaurant.active`; desactivar un negocio bloquea nuevos accesos de sus cuentas sin borrar datos.
- Solo `ADMIN` usa `GET|POST /admin/users`, `PUT /admin/users/{id}` y `PUT /admin/users/{id}/active`. Las consultas y mutaciones incluyen siempre `restaurante_id` del principal; nunca admiten uno por URL o cuerpo. Se permiten únicamente roles `ADMIN`, `CAJA` y `COCINA`; correo único entre `app_user` y `platform_user`, contraseñas BCrypt de 8 a 72 caracteres e idempotencia por operación. Cada creación, edición o cambio de estado se audita.
- Se conserva al menos un ADMIN activo. Una persona no puede desactivar su propia cuenta ni cambiar su propio rol; no hay borrado físico de usuarios.

## Pruebas

- `scripts/smoke.ps1` valida acceso de ADMIN, acceso de COCINA a pedidos, 403 de COCINA a pagos y 404 entre restaurantes. `RestaurantUserIntegrationTest` cubre usuarios, roles, idempotencia, auditoría, desactivación y el último ADMIN.

## TBD / exclusiones

- Reemplazar HTTP Basic/localStorage por autenticación de producción, gestión de usuarios, rotación de credenciales y auditoría de inicio de sesión.
