# Usuarios del negocio

## Propósito y alcance

Permite a `ADMIN` crear y administrar las cuentas internas de su propio restaurante. No administra identidades de plataforma ni usuarios de otro negocio.

## Fuente y dependencias

- Código: `src/features/usuarios/UsersPage.tsx`, `users.css`, `App.tsx` y `components/AppShell.tsx`.
- API: `GET|POST /api/v1/admin/users`, `PUT /api/v1/admin/users/{id}` y `PUT /api/v1/admin/users/{id}/active`.
- Rol: solo `ADMIN`.

## Comportamiento visible

- «Administrador → Usuarios» muestra nombre, correo, rol y estado del equipo del negocio actual.
- Se crea una cuenta con nombre, correo, contraseña y rol `ADMIN`, `CAJA` o `COCINA`.
- La edición permite cambiar nombre, correo, rol y, de forma opcional, contraseña. La activación o desactivación exige confirmación.
- El último ADMIN activo no se puede desactivar ni degradar; cada persona tampoco puede desactivar su propia cuenta o cambiar su propio rol.

## Validaciones y errores

- Nombre, correo válido, rol permitido y contraseña de 8 a 72 caracteres al crear. Un correo no puede coincidir con una cuenta tenant ni de plataforma.
- Cada mutación genera `Idempotency-Key` y los errores de API se muestran como aviso recuperable.

## Pruebas

- `npm run lint` y `npm run build`.
- La autorización, aislamiento, idempotencia, auditoría, cambio de estado y último ADMIN se cubren en `RestaurantUserIntegrationTest`.

## TBD / exclusiones

- Recuperación autónoma de contraseña, invitaciones por correo, borrado definitivo y auditoría visible en la interfaz.
