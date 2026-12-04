# Administración de plataforma

## Propósito y alcance

Permite a `PLATFORM_ADMIN` administrar restaurantes, consultar su actividad agregada y llevar el control manual de la suscripción mensual de cada negocio, sin acceder a datos internos tenant.

## Fuente y dependencias

- Código: `src/features/plataforma/BusinessesPage.tsx`, `PlatformDashboardPage.tsx`, `PlatformBillingPage.tsx`, `businesses.css`, `platform.css`, `App.tsx` y `components/AppShell.tsx`.
- API: `GET|POST /api/v1/platform/businesses`, `PUT /api/v1/platform/businesses/{id}/active`, `GET /api/v1/platform/dashboard`, `GET /api/v1/platform/billing`, `PUT /api/v1/platform/businesses/{id}/billing` y `POST /api/v1/platform/billing/{id}/payments`.
- Rol: solo `PLATFORM_ADMIN`.

## Comportamiento visible

- Navegación exclusiva de plataforma: «Dashboard», «Negocios» y «Pagos mensuales». No muestra Inicio, marca, menú, CRM, pedidos ni configuración de un restaurante.
- Dashboard: filtro Hoy/7/30 días, negocios activos, mensajes totales, mensajes atendidos por IA, derivaciones abiertas y tabla por negocio con conteos de cliente, IA, personal y derivaciones. No muestra cuerpo de mensajes, conversaciones, teléfonos, clientes, pedidos ni importes tenant.
- Negocios: lista nombre, ubicación, contacto, zona horaria, cantidad de usuarios y estado. «Crear negocio» registra información básica y el primer ADMIN; activar o desactivar conserva datos y bloquea o permite el acceso de su equipo.
- Pagos mensuales: selecciona período y muestra tarifa, vencimiento y estado Pendiente/Vencido/Pagado por negocio. «Configurar» edita monto, moneda y vencimiento; «Registrar pago» genera una constancia manual. No procesa tarjetas, transferencias, comprobantes ni pasarelas.

## Validaciones y estados

- La tarifa admite monto no negativo con hasta dos decimales, moneda ISO de tres letras y día 1–31. Si ese día no existe en un mes, el vencimiento se ajusta al último día.
- No se registra un pago cuando la tarifa es cero. Solo existe una constancia por `(negocio, período)`; repetir el registro no duplica el efecto.
- Las vistas muestran carga, error y confirmación. Crear negocio usa una clave de idempotencia generada por el cliente.

## Pruebas

- `npm run lint` y `npm run build`.
- `PlatformBusinessIntegrationTest` y `PlatformAnalyticsBillingIntegrationTest` cubren autorización, agregados sin PII, configuración y pago manual idempotente.

## TBD / exclusiones

- Factura inmutable o historial de tarifa por período: la configuración vigente se aplica a períodos que aún no tienen un pago registrado.
- Pasarela, comprobante, impuestos, crédito, reembolso y conciliación.
