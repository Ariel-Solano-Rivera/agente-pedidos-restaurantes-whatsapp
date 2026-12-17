import { useEffect, useRef, useState } from 'react';
import { PaymentBadge, StatusBadge } from '../../design/StatusBadge';
import { Skeleton } from '../../design/States';
import { api } from '../../shared/api';
import { Payment, ReceiptDialog } from '../pagos/PaymentsPage';
import { dateTime, methodLabels, money, OrderDetail } from '../pedidos/orderTypes';
import { PaymentConfirmDialog } from '../pedidos/PaymentConfirmDialog';
import { PendingAction, TransitionDialog } from '../pedidos/TransitionDialog';

export type LinkedOrder = { id: string; status: string; pendingAction: 'ORDER' | 'TRANSFER' | 'CASH' | null };
export const actionLabels = { ORDER: 'Pedido por aceptar', TRANSFER: 'Pago por verificar', CASH: 'Cobro en el local' };
export type ConversationCart = {
  status: string; fulfillmentMode: string | null; customerName: string | null; pickupTime: string | null;
  deliveryAddress: string | null; deliveryReference: string | null; subtotal: number; deliveryFee: number; total: number;
  items: { id: string; dish: string; variant: string; subtotal: number; options: { type: string; name: string }[] }[];
};
type Props = { auth: string; conversationId: string; links: LinkedOrder[]; cart: ConversationCart | null; onChanged: () => void };
type Snapshot = { order: OrderDetail; payment?: Payment };

export function OrderPanel({ links, cart, ...props }: Props) {
  const activeCart = cart?.status !== 'SUBMITTED' ? cart : null;
  const selected = links.find(link => link.pendingAction)
    ?? (activeCart ? undefined : links.find(link => !['COMPLETED', 'REJECTED', 'CANCELLED'].includes(link.status)));
  return <>
    {activeCart && <CartPreview cart={activeCart} />}
    {!selected && !activeCart && <p className="crm-muted">No hay un carrito ni un pedido activo. Consulta el historial para ver pedidos anteriores.</p>}
    {selected && <LinkedOrderView key={selected.id} link={selected} {...props} onChanged={props.onChanged} />}
  </>;
}

export function CartPreview({ cart }: { cart: ConversationCart }) {
  return <div className="crm-detail crm-cart-preview" aria-label="Carrito en preparación">
    <div className="crm-between"><strong>Carrito en preparación</strong><span className="crm-cart-preview__badge">Sin confirmar</span></div>
    {cart.items.length ? <>
      <ul className="crm-units">{cart.items.map(item => <li key={item.id}>
        <div className="crm-between"><span>1 × {item.dish}</span><span className="ds-num">{money(item.subtotal)}</span></div>
        {item.variant && item.variant !== item.dish && <small>{item.variant}</small>}
        {item.options.map((option, index) => <small key={`${option.type}-${option.name}-${index}`}>{option.type === 'REMOVED_INGREDIENT' ? 'Sin ' : option.type === 'EXTRA' ? '+ ' : ''}{option.name}</small>)}
      </li>)}</ul>
      {(cart.customerName || cart.fulfillmentMode) && <div className="crm-fulfillment">
        {cart.customerName && <strong>{cart.customerName}</strong>}
        {cart.fulfillmentMode === 'DELIVERY' ? <>A domicilio{cart.deliveryAddress && <> · {cart.deliveryAddress}</>}{cart.deliveryReference && <><br />Referencia: {cart.deliveryReference}</>}</>
          : cart.fulfillmentMode === 'PICKUP' ? <>Retiro en el local{cart.pickupTime && <> · {dateTime(cart.pickupTime)}</>}</> : null}
      </div>}
      <div className="crm-between"><span>Subtotal</span><span className="ds-num">{money(cart.subtotal)}</span></div>
      {cart.fulfillmentMode === 'DELIVERY' && <div className="crm-between"><span>Envío</span><span className="ds-num">{money(cart.deliveryFee)}</span></div>}
      <strong className="crm-between crm-total">Total<span className="ds-num">{money(cart.total)}</span></strong>
      <p className="crm-muted">El cliente aún puede cambiar este carrito. No se ha creado un pedido.</p>
    </> : <p className="crm-muted">El cliente aún no ha agregado platos.</p>}
  </div>;
}

function LinkedOrderView({ auth, conversationId, link, onChanged }: Pick<Props, 'auth' | 'conversationId' | 'onChanged'> & { link: LinkedOrder }) {
  const [snapshot, setSnapshot] = useState<Snapshot>();
  const [error, setError] = useState('');
  const [revision, setRevision] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    const init = { signal: controller.signal };
    Promise.all([
      api<OrderDetail>(`/orders/${link.id}`, auth, init),
      api<Payment[]>(`/payments?orderId=${link.id}`, auth, init),
    ]).then(([order, payments]) => {
      if (controller.signal.aborted) return;
      const payment = payments.find(item => item.orderId === order.id && item.conversationId === conversationId);
      if (order.id !== link.id || (payments.length && !payment) || (payment && order.status !== payment.orderStatus)) {
        throw new Error('El pedido cambió. Vuelve a cargarlo.');
      }
      setSnapshot({ order, payment });
      setError('');
    }).catch(caught => {
      if (!controller.signal.aborted) setError(caught instanceof Error ? caught.message : 'No se pudo consultar el pedido.');
    });
    return () => controller.abort();
  }, [auth, conversationId, link, revision]);

  if (error) return <div role="alert">{error} <button className="ds-btn ds-btn--secondary" onClick={() => setRevision(n => n + 1)}>Reintentar</button></div>;
  if (!snapshot) return <Skeleton height={120} />;
  const { order, payment } = snapshot;
  return <OrderActions key={`${order.status}-${payment?.status}-${payment?.method}-${payment?.receiptId}`}
    {...snapshot} auth={auth} onChanged={() => { setSnapshot(undefined); setRevision(n => n + 1); onChanged(); }} />;
}

export function OrderActions({ order, payment, auth, onChanged }: Snapshot & Pick<Props, 'auth' | 'onChanged'>) {
  const [pending, setPending] = useState<PendingAction>();
  const [confirming, setConfirming] = useState(false);
  const [preview, setPreview] = useState(false);
  const [rejecting, setRejecting] = useState(false);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const retry = useRef<{ operation: string; key: string } | null>(null);
  const delivery = order.fulfillmentType === 'DELIVERY';
  const accepted = ['ACCEPTED', 'PREPARING', 'READY', 'DISPATCHED', 'COMPLETED'].includes(order.status);
  const transfer = payment?.method === 'TRANSFER' && payment.status === 'PENDING_VERIFICATION';
  const cash = payment?.method === 'CASH' && payment.status === 'PENDING';

  async function submit(path: string, payload?: object) {
    if (busy) return;
    const body = JSON.stringify(payload);
    const operation = path + body;
    if (retry.current?.operation !== operation) retry.current = { operation, key: crypto.randomUUID() };
    setBusy(true);
    setError('');
    try {
      await api(path, auth, { method: 'POST', headers: { 'Idempotency-Key': retry.current.key }, body });
      onChanged();
    } catch (caught) {
      setError(caught instanceof Error ? caught.message : 'No se pudo guardar el cambio.');
      setBusy(false);
    }
  }

  return <div className="crm-detail">
    <div className="crm-between"><strong className="crm-order__code">{order.publicCode}</strong><StatusBadge status={order.status} /></div>
    <div className="crm-fulfillment">
      <strong>{delivery ? 'A domicilio' : 'Retiro en el local'} · {order.customerName}</strong>
      {delivery ? <>{order.deliveryAddress}<br />{order.deliveryReference}</> : order.pickupTime && dateTime(order.pickupTime)}
    </div>
    <ul className="crm-units">{order.units.map(unit => <li key={unit.id}>
      <div className="crm-between"><span>{unit.quantity} × {unit.dish}</span><span className="ds-num">{money(unit.lineTotal)}</span></div>
      {unit.variant && unit.variant !== unit.dish && <small>{unit.variant}</small>}
      {unit.options.map((option, i) => <small key={i}>{option.type === 'REMOVED_INGREDIENT' ? 'Sin ' : option.type === 'EXTRA' ? '+ ' : ''}{option.name}</small>)}
    </li>)}</ul>
    {delivery && <div className="crm-between"><span>Envío</span><span className="ds-num">{money(order.deliveryFee)}</span></div>}
    <strong className="crm-between crm-total">Total<span className="ds-num">{money(order.total)}</span></strong>
    {order.status === 'PENDING_DECISION' && <div className="crm-buttons">
      {['ACCEPTED', 'REJECTED'].map(target => {
        const action = order.allowedTransitions.find(item => item.targetStatus === target);
        return action && <button key={target} className={target === 'ACCEPTED' ? 'ds-btn ds-btn--primary' : 'ds-btn ds-btn--secondary'}
          disabled={busy} onClick={() => { setError(''); setPending({ order, transition: action }); }}>{target === 'ACCEPTED' ? 'Aceptar pedido' : 'Rechazar pedido'}</button>;
      })}
    </div>}
    <TransitionDialog pending={pending} busy={busy} error={error} onCancel={() => setPending(undefined)}
      onConfirm={(reasonCode, reason) => pending && void submit(`/orders/${order.id}/transitions`, { targetStatus: pending.transition.targetStatus, reasonCode, reason })} />
    {accepted && payment && <section className="crm-payment" aria-label="Pago del pedido">
      <div className="crm-between"><strong>{methodLabels[payment.method] ?? 'Medio por elegir'}</strong><PaymentBadge status={payment.status} /></div>
      {payment.reference && <span>Referencia bancaria · {payment.reference}</span>}
      {payment.receiptId && <button className="ds-btn ds-btn--secondary" onClick={() => setPreview(true)}>Ver comprobante</button>}
      {preview && <ReceiptDialog payment={payment} auth={auth} onClose={() => setPreview(false)} />}
      {payment.status === 'REJECTED' && <span>{payment.rejectionReason}</span>}
      {payment.method === 'TRANSFER' && payment.status === 'PENDING' && <span className="crm-muted">Esperando el comprobante de transferencia.</span>}
      {payment.notificationStatus === 'FAILED' && <span role="alert">No se pudo enviar el aviso al cliente.</span>}
      {payment.notificationBody && <details><summary>Aviso para el cliente</summary><p>{payment.notificationBody}</p></details>}
      {(cash || transfer) && !rejecting && <div className="crm-buttons">
        <button className="ds-btn ds-btn--primary" disabled={busy} onClick={() => { setError(''); setConfirming(true); }}>{cash ? 'Confirmar cobro' : 'Confirmar pago'}</button>
        {transfer && <button className="ds-btn ds-btn--secondary" disabled={busy} onClick={() => { setError(''); setRejecting(true); }}>Rechazar pago</button>}
      </div>}
      <PaymentConfirmDialog pending={confirming ? { order, paymentId: payment.id, amount: payment.amount } : undefined}
        busy={busy} error={error} onCancel={() => setConfirming(false)} onConfirm={() => void submit(`/payments/${payment.id}/confirm`)} />
      {rejecting && <form className="crm-buttons" onSubmit={event => { event.preventDefault(); if (reason.trim()) void submit(`/payments/${payment.id}/reject`, { reason: reason.trim() }); }}>
        <label>Motivo del rechazo<textarea className="ds-input" required maxLength={300} disabled={busy} value={reason} onChange={event => setReason(event.target.value)} /></label>
        {error && <p role="alert" className="ds-field__error">{error}</p>}
        <button className="ds-btn ds-btn--danger" disabled={busy || !reason.trim()}>Enviar rechazo</button>
        <button type="button" className="ds-btn ds-btn--ghost" disabled={busy} onClick={() => setRejecting(false)}>Cancelar</button>
      </form>}
    </section>}
  </div>;
}
