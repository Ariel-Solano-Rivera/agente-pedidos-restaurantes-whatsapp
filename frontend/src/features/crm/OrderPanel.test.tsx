import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { OrderDetail } from '../pedidos/orderTypes';
import { Payment } from '../pagos/PaymentsPage';
import { ConversationCart, OrderActions, OrderPanel } from './OrderPanel';

const order: OrderDetail = {
  id: '1', publicCode: 'PED-00000001', status: 'ACCEPTED', customerName: 'Cliente de prueba', phone: '',
  fulfillmentType: 'DELIVERY', deliveryAddress: 'Calle de prueba', deliveryReference: '', deliveryZone: '',
  pickupTime: null, subtotal: 5, deliveryFee: 2, total: 7, restaurantDecisionBy: null,
  paymentStatus: 'PENDING', units: [], history: [], createdAt: '', customerConfirmedAt: '', allowedTransitions: [],
};
const payment: Payment = {
  id: '2', orderId: order.id, orderCode: order.publicCode, orderStatus: order.status, method: 'TRANSFER',
  amount: 7, status: 'PENDING', reference: null, verifiedAt: null, verifiedBy: null, receiptId: null,
  rejectionReason: null, notificationBody: null, notificationStatus: null, conversationId: '3',
};
const cart: ConversationCart = {
  status: 'ACTIVE', fulfillmentMode: 'DELIVERY', customerName: 'Ariel Solano', pickupTime: null,
  deliveryAddress: 'Av. Américas y Calle Vieja', deliveryReference: 'Frente a la UPS', subtotal: 7,
  deliveryFee: 2, total: 9, items: [
    { id: 'unit-1', dish: 'Encebollado clásico', variant: 'Clásico grande', subtotal: 5.5,
      options: [{ type: 'REMOVED_INGREDIENT', name: 'Cebolla' }] },
    { id: 'unit-2', dish: 'Limonada', variant: 'Vaso', subtotal: 1.5, options: [] },
  ],
};
function render(changes: Partial<OrderDetail>, paymentChanges: Partial<Payment>) {
  return renderToStaticMarkup(<OrderActions order={{ ...order, ...changes }} payment={{ ...payment, ...paymentChanges }} auth="" onChanged={() => {}} />);
}

describe('Pedido y pago del CRM', () => {
  it('sin vínculo no permite actuar sobre el historial', () => {
    const html = renderToStaticMarkup(<OrderPanel auth="" conversationId="3" links={[]} cart={null} onChanged={() => {}} />);
    expect(html).toContain('No hay un carrito ni un pedido activo');
    expect(html).not.toContain('<button');
  });
  it('muestra el carrito antes de confirmar, con los datos y cambios vigentes', () => {
    const html = renderToStaticMarkup(<OrderPanel auth="" conversationId="3" links={[]} cart={cart} onChanged={() => {}} />);
    expect(html).toContain('Carrito en preparación');
    expect(html).toContain('Sin confirmar');
    expect(html).toContain('Encebollado clásico');
    expect(html).toContain('Sin Cebolla');
    expect(html).toContain('Limonada');
    expect(html).toContain('Av. Américas y Calle Vieja');
    expect(html).toContain('Frente a la UPS');
    expect(html).toContain('9,00');
    expect(html).not.toContain('Aceptar pedido');
    expect(html).not.toContain('<button');
  });
  it('no repite un pedido finalizado junto al carrito; conserva pagos que requieren acción', () => {
    const finished = { id: 'old', status: 'COMPLETED', pendingAction: null } as const;
    const html = renderToStaticMarkup(<OrderPanel auth="" conversationId="3" links={[finished]} cart={cart} onChanged={() => {}} />);
    expect(html).toContain('Carrito en preparación');
    expect(html).not.toContain('Pedidos anteriores de este chat');
    expect(html).not.toContain('PED-OLD');
    const idle = renderToStaticMarkup(<OrderPanel auth="" conversationId="3" links={[finished]} cart={null} onChanged={() => {}} />);
    expect(idle).toContain('Consulta el historial');
  });
  it('solo ofrece la decisión autorizada antes de recibir el pedido en cocina', () => {
    const html = render({ status: 'PENDING_DECISION', allowedTransitions: [
      { targetStatus: 'ACCEPTED', direction: 'FORWARD', destructive: false, requiresReason: false },
    ] }, { method: 'CASH' });
    expect(html).toContain('Aceptar pedido');
    expect(html).not.toContain('Rechazar pedido');
    expect(html).not.toContain('Confirmar cobro');
  });
  it('permite revisar el archivo y espera ambos requisitos antes de verificar', () => {
    const pending = render({}, { receiptId: '4' });
    expect(pending).toContain('Ver comprobante');
    expect(pending).not.toContain('Confirmar pago');
    const ready = render({}, { receiptId: '4', status: 'PENDING_VERIFICATION' });
    expect(ready).toContain('Confirmar pago');
    expect(ready).toContain('Rechazar pago');
    expect(ready).not.toContain('Aceptar pedido');
  });
  it('separa el efectivo de las transferencias y oculta acciones al completar el cobro', () => {
    const html = render({ fulfillmentType: 'PICKUP' }, { method: 'CASH' });
    expect(html).toContain('Confirmar cobro');
    expect(html).not.toContain('Rechazar pago');
    expect(render({}, { status: 'CONFIRMED' })).not.toContain('Confirmar pago');
  });
});
