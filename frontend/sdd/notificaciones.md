# Notificaciones

## Propósito y alcance

Bandeja de actividad importante y avisos emergentes de Sileo mientras se usa el panel.

## Fuente y dependencias

- Código: `src/features/notificaciones/`, `src/App.tsx`, `src/components/AppShell.tsx`, `src/shared/routes.ts`, `nginx.conf`.
- API: feed, stream SSE y marcado de lectura.
- Roles: ADMIN, CAJA y COCINA.

## Comportamiento visible

- `/notificaciones` lista avisos, carga anteriores y permite marcar uno o todos como leídos. «Eliminar leídas» borra de la bandeja personal todas las ya vistas, incluidas las de páginas anteriores; se desactiva si el conteo `readCount` es cero. Los no leídos y las bandejas de otros usuarios permanecen. La navegación y la campana móvil muestran el contador.
- El stream autenticado añade avisos nuevos y muestra un toast Sileo a la izquierda del contenido, fuera del menú lateral (256 px en escritorio, 96 px en tableta y sin menú lateral en móvil). El aviso usa fondo claro con el tema Claro y fondo oscuro con Oscuro. Los avisos previos no reaparecen como toast al recargar. Se reconecta desde el último ID.
- El título y la descripción del toast usan texto ligeramente mayor que el valor base de Sileo para facilitar la lectura.
- Pulsar el cuerpo del aviso solo lo marca como leído y permanece en la bandeja. Un botón independiente abre el destino: «Revisar pedido», «Revisar pago», «Abrir chat», «Ver pedido» o «Ver pago» según el evento. Los avisos de pedido abren su detalle para decidir o consultar su estado; los de chat abren esa conversación y los de pago abren Pagos. Pulsar la acción también marca el aviso como leído. Los datos y la lectura sobreviven a la recarga.
- Los eventos visibles son pedido creado `PENDING_DECISION` (azul); derivación abierta y mensaje nuevo bajo control humano (rojo); pago por verificar (ámbar); pago confirmado (verde); pago rechazado (rojo). Los avisos Sileo usan los tonos equivalentes. Los cambios de estado del pedido y las tareas manuales de aviso al cliente no generan notificaciones. Estas tareas permanecen en CRM. ADMIN y CAJA reciben los eventos actuales; COCINA conserva la bandeja, pero no recibe estos eventos de oficina.

## Validaciones y errores

- El servidor controla permisos y restaurante. El cliente ofrece reintento ante error. Nginx desactiva el buffering para SSE.

## Estados de interfaz

- Cargando, sin novedades, lista, error, leído, sin leer y eliminación de leídas; temas claro y oscuro.

## Pruebas

- `npm run build`, `npm run lint` y comprobación visual manual del usuario.

## TBD / exclusiones

- Sin push del navegador ni avisos a URLs externas.
