# Pagos conversacionales

Las imágenes y PDF entrantes de WhatsApp se guardan primero por mensaje en `conversation_media`; cuando hay un único pedido elegible (o el cliente indica su código), `PaymentWorkflowService.receipt` conserva además el comprobante del intento en `payment_receipt` y pasa la transferencia a revisión. Si no puede asociarlo, el personal aún puede ver el archivo en CRM. Ninguna imagen confirma el pago automáticamente.

## Propósito y fuente

`PaymentWorkflowService`, `PaymentController` y `TransferAccountController` conectan el pago de solicitudes conversacionales con Pedidos, Pruebas RAG y WhatsApp. El informe exige separar confirmación del cliente, aceptación del restaurante y verificación del pago. La decisión de aceptación permanece en `PENDING_DECISION → ACCEPTED|REJECTED`; solo `ACCEPTED` aparece en Cocina.

## Contratos y permisos

- `GET|POST /admin/transfer-accounts` y `PUT|DELETE /admin/transfer-accounts/{id}` son solo ADMIN. Listan, crean, editan y eliminan cuentas del restaurante. El cuerpo usa `bankId` activo de `bank_catalog`, tipo `AHORROS|CORRIENTE`, número, titular e identificación/correo opcionales; las mutaciones se auditan. Un banco ajeno o inactivo devuelve `TRANSFER_BANK_INVALID`; una cuenta ajena o inexistente devuelve `TRANSFER_ACCOUNT_NOT_FOUND`. Las rutas antiguas de cuenta única y predeterminada se retiran.
- `GET /payments?orderId` es ADMIN/CAJA y devuelve medio, importe, estado, último comprobante, motivo del último rechazo, estado/texto de aviso pendiente y conversación enlazada. Filtra por restaurante.
- `GET /payments/{id}/receipt` es ADMIN/CAJA y descarga el último comprobante privado con `Cache-Control: no-store`.
- `POST /payments/{id}/confirm` exige `Idempotency-Key`. Efectivo pendiente puede confirmarse manualmente tras aceptación; transferencia solo desde `PENDING_VERIFICATION`, con el comprobante del intento vigente. Actualiza `customer_order.payment_status`, audita y no modifica el estado operativo.
- `POST /payments/{id}/reject` exige `Idempotency-Key` y `{reason}` de 1–300 caracteres. Solo transferencia pendiente de verificación; conserva el comprobante anterior, abre un nuevo intento y notifica al cliente para repetirlo.

## Estados y efectos

- Mientras un pedido aceptado siga sin pago confirmado, cada respuesta automática de Dinia en esa conversación termina con un recordatorio del estado real del pago. En revisión no pide transferir ni reenviar archivo; al confirmarse desaparece el recordatorio. Ver `conversacion-agente.md`.

- Al confirmar un carrito se crea un pago `PENDING` y un enlace permanente pedido/conversación en la misma transacción. Domicilio usa `TRANSFER`; retiro empieza `UNDECIDED` y admite `TRANSFER` o `CASH`. Una entrega exige cuenta bancaria configurada antes de crear la solicitud.
- La confirmación del cliente **no** envía el pedido a Cocina ni pide transferir. Tras aceptación del personal, el aviso de retiro pregunta el medio si falta; efectivo indica pagar en local; transferencia presenta en un solo mensaje importe, bancos, tipos, números, titulares y los datos opcionales registrados, con la instrucción de adjuntar directamente el comprobante. Un rechazo del pedido avisa no transferir.
- El agente consulta o cambia el medio con `consultar_pago`/`elegir_pago`. En transferencia aceptada, `bankOptions` contiene las cuentas ofrecidas. El filtro opcional `banco` limita esa consulta sin cambiar el pago. Si no coincide devuelve `TRANSFER_BANK_NOT_FOUND`. Se retira `elegir_cuenta`. Basta un comprobante PNG, JPEG o PDF válido de hasta 5 MB para pasar a `PENDING_VERIFICATION`. `avisar_pago` es opcional y el texto solo no acredita el pago.
- ADMIN/CAJA confirma o rechaza; ningún texto del cliente ni archivo confirma automáticamente. Un rechazo incrementa el intento; basta otro comprobante para volver a revisión. Los avisos al cliente se registran; si el bot está apagado, el hilo está tomado o falla el envío, quedan `STAFF` y se derivan para envío manual.
- El comprobante queda en `payment_receipt.content` (BYTEA), aislado por restaurante y descargable solo por roles autorizados. El servicio busca pedidos por el vínculo con la conversación y el restaurante. Al aceptar una transferencia o elegir ese medio después de la aceptación guarda una copia de todas las cuentas ofrecidas. Conserva las copias antiguas de una sola cuenta.
- V27 conserva las cuentas V26, crea `bank_catalog` con sus bancos actuales, enlaza cada cuenta por `bank_catalog_id` y elimina `is_default`. Si se elimina la última cuenta, nuevos pedidos a domicilio requieren configurar otra. Editar o borrar cuentas y renombrar un banco no altera los pagos que ya tienen una cuenta elegida y congelada.

## Pruebas

`ConversationPaymentIntegrationTest` cubre retiro en efectivo, oferta de varias cuentas, filtro por banco, copias antiguas y nuevas, revisión directa con archivo, aviso opcional, rechazo, nuevo intento, verificación, archivo multipart, catálogo/CRUD y aislamiento. `PaymentsIntegrationTest` conserva casos de pagos anteriores.

## TBD

La reserva de inventario, caducidad, reembolsos y conciliación bancaria automática continúan fuera del MVP. La notificación WhatsApp fuera de la ventana permitida requiere intervención del personal.


## Pago durante el envío (2026-12-14)

La verificación de cobros conversacionales admite `DISPATCHED` como pedido ya aceptado. El cambio operativo a Enviado no confirma ni modifica automáticamente el pago.
