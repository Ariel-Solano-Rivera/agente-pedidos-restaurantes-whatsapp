import { useEffect, useMemo, useRef, useState } from 'react';
import { FilterGroup } from '../../design/FilterGroup';
import { Icon, IconName } from '../../design/Icon';
import { EmptyState, PageHeader, Skeleton } from '../../design/States';
import { PaymentBadge, paymentStatuses } from '../../design/StatusBadge';
import { api, useLoad } from '../../shared/api';
import './payments.css';

export type Payment = { id: string; orderId: string; orderCode: string; orderStatus: string; method: string; amount: number; status: string; reference: string | null; verifiedBy: string | null; verifiedAt: string | null; receiptId: string | null; rejectionReason: string | null; notificationStatus: string | null; notificationBody: string | null; conversationId: string | null };
const METHODS: Record<string, { label: string; icon: IconName }> = { UNDECIDED: { label: 'Por elegir', icon: 'wallet' }, CASH: { label: 'En el local', icon: 'coins' }, TRANSFER: { label: 'Transferencia', icon: 'receipt' }, CARD: { label: 'Tarjeta', icon: 'wallet' } };
const STATUS_ORDER = ['PENDING_VERIFICATION', 'PENDING', 'REJECTED', 'CONFIRMED', 'NOT_REQUIRED'];
const money = (value: number) => new Intl.NumberFormat('es-EC', { style: 'currency', currency: 'USD' }).format(value);
const dateTime = (value: string) => new Intl.DateTimeFormat('es-EC', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' }).format(new Date(value));

const receiptExtensions: Record<string, string> = { 'image/jpeg': 'jpg', 'image/png': 'png', 'application/pdf': 'pdf' };

export function ReceiptDialog({ payment, auth, onClose }: { payment: Payment; auth: string; onClose: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [file, setFile] = useState<{ url: string; extension: string }>();
  const [error, setError] = useState('');
  const [expanded, setExpanded] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    if (!dialog.current?.open) dialog.current?.showModal();
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    let url: string | undefined;
    async function loadReceipt() {
      const response = await fetch(`/api/v1/payments/${payment.id}/receipt`, {
        headers: { Authorization: `Basic ${auth}` }, signal: controller.signal,
      });
      if (!response.ok) throw new Error();
      const blob = await response.blob();
      if (controller.signal.aborted) return;
      const extension = receiptExtensions[blob.type];
      if (!extension || !blob.size) throw new Error();
      url = URL.createObjectURL(blob);
      setFile({ url, extension });
    }
    loadReceipt().catch(() => {
      if (!controller.signal.aborted) setError('No se pudo cargar el comprobante.');
    });
    return () => {
      controller.abort();
      if (url) URL.revokeObjectURL(url);
    };
  }, [auth, payment.id, attempt]);

  const title = `Comprobante de ${payment.orderCode}`;
  const pdfFallback = <p>Descarga el PDF para verlo en tu dispositivo.</p>;
  return <dialog className="ds-modal pay-receipt" ref={dialog} aria-labelledby="pay-receipt-title" onClose={onClose}>
    <header className="pay-receipt-head">
      <div><h2 id="pay-receipt-title">Comprobante de pago</h2>
        <p><span className="ds-num">{payment.orderCode}</span> · {money(payment.amount)}</p>
      </div>
      <button type="button" className="ds-icon-btn" aria-label="Cerrar comprobante" onClick={() => dialog.current?.close()}><Icon name="close" /></button>
    </header>
    <div className="pay-receipt-view" data-expanded={expanded}>
      {error ? <p role="alert">{error}</p>
        : !file ? <p role="status">Cargando comprobante…</p>
          : file.extension === 'pdf'
            ? navigator.pdfViewerEnabled
              ? <object data={file.url} type="application/pdf" aria-label={title}>{pdfFallback}</object>
              : pdfFallback
            : <img src={file.url} alt={title} onError={() => setError('No se pudo mostrar la imagen. Puedes descargar el archivo para revisarlo.')} />}
    </div>
    <div className="ds-modal__actions">
      {error && !file && <button type="button" className="ds-btn ds-btn--secondary" onClick={() => { setError(''); setAttempt(value => value + 1); }}><Icon name="refresh" />Reintentar</button>}
      {file && !error && file.extension !== 'pdf' && <button type="button" className="ds-btn ds-btn--secondary" onClick={() => setExpanded(value => !value)}>
        <Icon name="search" />{expanded ? 'Ajustar' : 'Ampliar'}
      </button>}
      {file && <a className="ds-btn ds-btn--primary" href={file.url} download={`comprobante-${payment.orderCode}.${file.extension}`}>Descargar</a>}
    </div>
  </dialog>;
}

export function PaymentsPage({ auth, onOpenOrder, onOpenConversation }: { auth: string; onOpenOrder: (code: string) => void; onOpenConversation: (id: string) => void }) {
  const payments = useLoad<Payment[]>('/payments', auth);
  const [preview, setPreview] = useState<Payment>();
  const [status, setStatus] = useState(''); const [method, setMethod] = useState(''); const [q, setQ] = useState('');
  const [busy, setBusy] = useState(''); const [rejecting, setRejecting] = useState(''); const [reason, setReason] = useState(''); const [notice, setNotice] = useState('');
  const all = useMemo(() => [...(payments.data ?? [])].sort((a, b) => STATUS_ORDER.indexOf(a.status) - STATUS_ORDER.indexOf(b.status)), [payments.data]);
  const match = (item: Payment, skip?: 'status' | 'method') => (skip === 'status' || !status || item.status === status) && (skip === 'method' || !method || item.method === method)
    && (!q.trim() || item.orderCode.toLowerCase().includes(q.trim().toLowerCase()) || (item.reference ?? '').toLowerCase().includes(q.trim().toLowerCase()));
  const visible = all.filter(item => match(item));
  const count = (skip: 'status' | 'method', test: (item: Payment) => boolean) => all.filter(item => match(item, skip) && test(item)).length;
  const methods = [...new Set(all.map(item => item.method))];
  const filtering = Boolean(status || method || q.trim());

  async function review(item: Payment, action: 'confirm' | 'reject') {
    if (action === 'reject' && !reason.trim()) { setNotice('Escribe el motivo del rechazo.'); return; }
    setBusy(item.id); setNotice('');
    try {
      await api<Payment>(`/payments/${item.id}/${action}`, auth, { method: 'POST', headers: { 'Idempotency-Key': crypto.randomUUID() }, ...(action === 'reject' ? { body: JSON.stringify({ reason: reason.trim() }) } : {}) });
      setRejecting(''); setReason(''); setNotice(action === 'confirm' ? 'Pago confirmado.' : 'Comprobante rechazado; el cliente podrá enviar otro.');
      await payments.reload();
    } catch (caught) { setNotice(caught instanceof Error ? caught.message : 'No se pudo revisar el pago.'); }
    finally { setBusy(''); }
  }

  return <section className="pay">
    <PageHeader title="Pagos" subtitle="Pagos registrados por pedido. Un comprobante o una declaración del cliente no confirma el pago: lo confirma el personal." />
    <p className="pay-note" role="note"><Icon name="alert" size={18} /><span>Al recibir el comprobante, la transferencia pasa a revisión. El personal verifica el pago.</span></p>
    {notice && <p className="pay-note" role="status">{notice}</p>}

    <label className="ds-search pay-search"><span className="ds-sr-only">Buscar pagos</span><Icon name="search" />
      <input className="ds-input" type="search" value={q} maxLength={80} onChange={event => setQ(event.target.value)} placeholder="Número de pedido o referencia" /></label>
    <div className="ds-card pay-filters">
      <FilterGroup legend="Estado" value={status} onChange={setStatus}
        options={[{ value: '', label: 'Todos', count: count('status', () => true) }, ...STATUS_ORDER.filter(code => code !== 'NOT_REQUIRED').map(code => ({ value: code, label: paymentStatuses[code].label, count: count('status', item => item.status === code) }))]} />
      <FilterGroup legend="Medio" value={method} onChange={setMethod}
        options={[{ value: '', label: 'Todos', count: count('method', () => true) }, ...methods.map(code => ({ value: code, label: METHODS[code]?.label ?? code, count: count('method', item => item.method === code) }))]} />
    </div>
    <div className="pay-summary"><p aria-live="polite">{payments.data ? <><b className="ds-num">{visible.length}</b> {filtering ? `de ${all.length} pagos` : visible.length === 1 ? 'pago' : 'pagos'}</> : 'Cargando pagos…'}</p>
      {filtering && <button type="button" className="ds-btn ds-btn--ghost" onClick={() => { setStatus(''); setMethod(''); setQ(''); }}><Icon name="close" size={16} />Limpiar filtros</button>}</div>

    {payments.error ? <div className="ds-card"><EmptyState illustration="error" title="No pudimos cargar los pagos" description={payments.error} action={<button type="button" className="ds-btn ds-btn--primary" onClick={() => void payments.reload()}><Icon name="refresh" />Reintentar</button>} /></div>
      : !payments.data ? <div className="ds-card pay-loading">{[0, 1, 2, 3].map(index => <Skeleton key={index} height={48} radius="var(--radius-md)" />)}</div>
        : visible.length === 0 ? <div className="ds-card"><EmptyState title={filtering ? 'Ningún pago coincide' : 'Sin pagos registrados'} description={filtering ? 'Prueba con otro filtro o búsqueda.' : 'Los pagos aparecerán cuando los clientes elijan cómo pagar sus pedidos.'} /></div>
          : <div className="ds-table-wrap"><table className="ds-table pay-table">
            <thead><tr><th scope="col">Pedido</th><th scope="col">Medio</th><th scope="col" className="is-num">Importe</th><th scope="col">Estado</th><th scope="col">Comprobante o referencia</th><th scope="col">Verificado por</th><th scope="col">Acciones</th></tr></thead>
            <tbody>{visible.map(item => <tr key={item.id} data-status={item.status}>
              <td data-label="Pedido"><button type="button" className="pay-order" onClick={() => onOpenOrder(item.orderCode)} aria-label={`Abrir ${item.orderCode} en Pedidos`}>{item.orderCode}<Icon name="arrowRight" size={14} /></button></td>
              <td data-label="Medio"><span className="pay-method"><Icon name={METHODS[item.method]?.icon ?? 'wallet'} size={16} />{METHODS[item.method]?.label ?? item.method}</span></td>
              <td data-label="Importe" className="is-num"><b>{money(item.amount)}</b></td>
              <td data-label="Estado"><PaymentBadge status={item.status} /></td>
              <td data-label="Referencia">
                {item.receiptId && <button type="button" className="ds-btn ds-btn--ghost" disabled={busy === item.id} aria-haspopup="dialog" aria-label={`Ver comprobante de ${item.orderCode}`} onClick={() => setPreview(item)}>
                  <Icon name="eye" />Ver comprobante
                </button>}
                {item.reference && <span className="pay-ref">{item.reference}</span>}
                {!item.receiptId && !item.reference && <span className="pay-muted">Sin comprobante</span>}
                {item.rejectionReason && <small className="pay-muted">Último rechazo: {item.rejectionReason}</small>}
                {item.notificationStatus === 'STAFF' && <small className="pay-muted">Aviso pendiente de envío manual: {item.notificationBody}</small>}
                {item.notificationStatus === 'STAFF' && item.conversationId && <button type="button" className="ds-btn ds-btn--ghost" onClick={() => onOpenConversation(item.conversationId!)}>Abrir conversación</button>}
              </td>
              <td data-label="Verificado por">{item.verifiedBy ? <span className="pay-verified"><b>{item.verifiedBy}</b>{item.verifiedAt && <span>{dateTime(item.verifiedAt)}</span>}</span> : <span className="pay-muted">Sin verificar</span>}</td>
              <td data-label="Acciones"><div className="pay-actions">{['ACCEPTED', 'PREPARING', 'READY', 'DISPATCHED', 'COMPLETED'].includes(item.orderStatus) && (item.method === 'CASH' && item.status === 'PENDING' || item.method === 'TRANSFER' && item.status === 'PENDING_VERIFICATION') && <button type="button" className="ds-btn ds-btn--primary" disabled={busy === item.id} onClick={() => void review(item, 'confirm')}>Confirmar pago</button>}{item.method === 'TRANSFER' && item.status === 'PENDING_VERIFICATION' && <button type="button" className="ds-btn ds-btn--secondary" disabled={busy === item.id} onClick={() => setRejecting(rejecting === item.id ? '' : item.id)}>Rechazar</button>}{rejecting === item.id && <div className="pay-reject"><label>Motivo del rechazo<textarea className="ds-input" maxLength={300} value={reason} onChange={event => setReason(event.target.value)} /></label><button type="button" className="ds-btn ds-btn--danger" disabled={busy === item.id || !reason.trim()} onClick={() => void review(item, 'reject')}>Enviar rechazo</button></div>}</div></td>
            </tr>)}</tbody>
          </table></div>}
    {preview && <ReceiptDialog payment={preview} auth={auth} onClose={() => setPreview(undefined)} />}
  </section>;
}
