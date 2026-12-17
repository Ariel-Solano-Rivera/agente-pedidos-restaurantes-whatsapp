# Pagos y derivaciones

## Propósito y fuente

`PaymentsPage.tsx` permite a ADMIN y CAJA revisar los pagos de pedidos; `HandoffsPage.tsx` conserva la atención humana. El contrato está en `backend/sdd/pagos.md` y `docs/contratos-api.md`.

## Pantalla de pagos

- Busca por código o referencia; filtra por estado y medio. Distingue `UNDECIDED`, efectivo en local y transferencia. El importe es el total congelado del pedido.
- Muestra el último comprobante descargable y el motivo de rechazo. Para una transferencia `PENDING_VERIFICATION`, permite confirmar o rechazar con motivo. El efectivo `PENDING` puede confirmarse después de la aceptación del pedido; el botón se oculta antes. El cliente nunca confirma su propio pago.
- Si el aviso automático al cliente requiere atención humana, muestra el texto pendiente y abre la conversación en CRM. El backend valida roles y restaurante.
- «Ver comprobante» abre un diálogo con código e importe del pedido. Solo al abrirlo se solicita el último archivo mediante `GET /payments/{id}/receipt` con autenticación. Revisarlo o descargarlo no cambia el estado del pago.
- El panel «Pedido y pago» del [CRM](crm.md) reutiliza el mismo visor y las operaciones de cobro para el pedido vinculado a la conversación.
- Las imágenes PNG y JPEG se pueden ampliar, recorrer y volver a ajustar. El PDF usa el visor integrado cuando está disponible. «Descargar» guarda el mismo archivo con el código del pedido y su extensión, incluso si el visor no puede mostrarlo.
- El diálogo indica la carga y permite reintentar si falla la solicitud. Al cerrar con la X o Escape se cancela la carga pendiente y se libera la URL temporal. Los datos bancarios se administran en Transferencias.

## Derivaciones

Se mantienen las pestañas Abiertas, En atención y Resueltas, tomar/liberar con dueño y acceso al CRM. Los avisos de pago que no se pudieron enviar automáticamente generan una derivación para que el equipo los atienda.

## Pruebas y límites

`npm run build` y `npm run lint`. La revisión visual incluye abrir sin descarga automática, ampliar, descargar y cerrar sin cambiar el pago. La cobertura del servidor corresponde a `ConversationPaymentIntegrationTest` y `PaymentsIntegrationTest`. Sin pasarela ni conciliación bancaria automática. El comprobante basta para pasar a verificación humana. La selección de cuenta y el aviso textual no son requisitos.


## Pago durante el envío (2026-12-14)

La acción de confirmar o rechazar un pago pendiente continúa disponible si el pedido está Enviado; el estado de pago y el estado de entrega se muestran por separado.
