import { FormEvent, ReactNode, useEffect, useRef, useState } from 'react';
import { Icon } from '../../design/Icon';
import { EmptyState, PageHeader, Skeleton } from '../../design/States';
import { api, User, useLoad } from '../../shared/api';
import '../../design/forms.css';
import './operation.css';

/** Contratos de operación (docs/contratos-api.md). El panel no calcula saldos, reservas ni tarifas: muestra lo que devuelve el backend. */
type BotSettings = { enabled: boolean };
type Availability = { variantId: string; dish: string; variant: string; onHand: number; reserved: number; soldOut: boolean };
type DeliveryFee = { fee: string | null };
type Schedule = { id: string; dayOfWeek: number; opensAt: string; closesAt: string; closed: boolean };
type Tab = 'bot' | 'availability' | 'schedules' | 'delivery';
type Notice = { tone: 'ok' | 'error'; text: string };

const TABS: Array<{ id: Tab; label: string; icon: 'chat' | 'utensilsOff' | 'calendar' | 'moto' }> = [
  { id: 'bot', label: 'Atención', icon: 'chat' }, { id: 'availability', label: 'Disponibilidad', icon: 'utensilsOff' },
  { id: 'schedules', label: 'Horarios', icon: 'calendar' }, { id: 'delivery', label: 'Entrega', icon: 'moto' },
];
/** `day_of_week`: 0 = domingo … 6 = sábado (confirmado; igual que EXTRACT(DOW) y Date.getDay()). Se listan de lunes a domingo. */
const DAYS = [1, 2, 3, 4, 5, 6, 0].map(day => ({ day, label: ['Domingo', 'Lunes', 'Martes', 'Miércoles', 'Jueves', 'Viernes', 'Sábado'][day] }));
const ADJUST_REASONS = ['Venta presencial', 'Reposición de porciones', 'Corrección de conteo', 'Otro'];
const money = (value: string) => new Intl.NumberFormat('es-EC', { style: 'currency', currency: 'USD' }).format(Number(value));
const hhmm = (value: string) => value?.slice(0, 5) ?? '';
const errorText = (caught: unknown, fallback: string) => caught instanceof Error ? caught.message : fallback;

function Dialog({ open, title, onClose, children, busy }: { open: boolean; title: string; onClose: () => void; children: ReactNode; busy?: boolean }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => { if (open) { if (!ref.current?.open) ref.current?.showModal(); } else ref.current?.close(); }, [open]);
  return <dialog ref={ref} className="ds-modal ds-form-dialog op-dialog" aria-label={title} onCancel={event => { event.preventDefault(); if (!busy) onClose(); }}>
    {open && <><div className="dialog-header"><h2>{title}</h2><button type="button" className="ds-btn ds-btn--ghost" disabled={busy} onClick={onClose}>Cancelar</button></div>{children}</>}
  </dialog>;
}

function BotControl({ auth, admin, say }: { auth: string; admin: boolean; say: (notice: Notice) => void }) {
  const settings = useLoad<BotSettings>('/operation/bot', auth);
  const [open, setOpen] = useState(false); const [busy, setBusy] = useState(false); const [error, setError] = useState('');
  if (settings.error) return <EmptyState illustration="error" title="No pudimos cargar la atención" description={settings.error} />;
  if (!settings.data) return <Skeleton height={140} radius="var(--radius-lg)" />;
  const enabled = settings.data.enabled;
  async function submit(event: FormEvent) {
    event.preventDefault();
    setBusy(true); setError('');
    try {
      await api('/admin/operation/bot', auth, { method: 'PUT', body: JSON.stringify({ enabled: !enabled }) });
      await settings.reload(); setOpen(false); say({ tone: 'ok', text: enabled ? 'Dinia está desactivada. El equipo atenderá los mensajes desde CRM.' : 'Dinia volvió a responder automáticamente.' });
    } catch (caught) { setError(errorText(caught, 'No se pudo cambiar la atención.')); }
    finally { setBusy(false); }
  }
  return <>
    <div className="op-reception" data-paused={!enabled}>
      <span className="op-reception__icon"><Icon name={enabled ? 'chat' : 'user'} size={32} /></span>
      <div className="op-reception__text">
        <h2>{enabled ? 'Dinia responde automáticamente' : 'Atención manual activa'}</h2>
        <p>{enabled ? 'Dinia atiende los mensajes de WhatsApp. El personal puede tomar una conversación desde CRM.'
          : 'Dinia no responde. Los mensajes nuevos quedan en CRM para que el equipo los atienda.'}</p>
      </div>
      {admin ? <button type="button" className={`ds-btn ds-btn--lg ${enabled ? 'ds-btn--secondary' : 'ds-btn--primary'}`} onClick={() => { setError(''); setOpen(true); }}>
        <Icon name={enabled ? 'pause' : 'play'} />{enabled ? 'Desactivar Dinia' : 'Activar Dinia'}</button>
        : <p className="op-hint">Solo administración cambia el modo de atención.</p>}
    </div>
    <Dialog open={open} title={enabled ? 'Pasar a atención manual' : 'Activar a Dinia'} busy={busy} onClose={() => setOpen(false)}>
      <form className="menu-form" onSubmit={submit}>
        <p className="op-hint">{enabled ? 'Los mensajes seguirán llegando al CRM. El equipo deberá tomar cada conversación para responder por WhatsApp.'
          : 'Dinia volverá a responder en los chats sin responsable. Las conversaciones que una persona ya tomó continuarán bajo su control.'}</p>
        {error && <p className="error" role="alert">{error}</p>}
        <button type="submit" className="ds-btn ds-btn--primary" disabled={busy}>{busy ? 'Guardando…' : enabled ? 'Pasar a atención manual' : 'Activar Dinia'}</button>
      </form>
    </Dialog>
  </>;
}

function AvailabilityTab({ auth, canAdjust, say }: { auth: string; canAdjust: boolean; say: (notice: Notice) => void }) {
  const rows = useLoad<Availability[]>('/availability', auth);
  const [editing, setEditing] = useState<Availability>(); const [delta, setDelta] = useState(0); const [reason, setReason] = useState(ADJUST_REASONS[0]); const [detail, setDetail] = useState('');
  const [busy, setBusy] = useState(false); const [error, setError] = useState('');
  function open(row: Availability) { setEditing(row); setDelta(-1); setReason(ADJUST_REASONS[0]); setDetail(''); setError(''); }
  async function submit(event: FormEvent) {
    event.preventDefault(); if (!editing) return;
    if (!Number.isInteger(delta) || delta === 0) { setError('El ajuste debe ser un número entero distinto de cero.'); return; }
    if (reason === 'Otro' && !detail.trim()) { setError('Describe el motivo cuando eliges «Otro».'); return; }
    setBusy(true); setError('');
    try {
      const fullReason = reason === 'Otro' ? detail.trim() : detail.trim() ? `${reason}: ${detail.trim()}` : reason;
      await api('/availability/adjustments', auth, { method: 'POST', headers: { 'Idempotency-Key': crypto.randomUUID() }, body: JSON.stringify({ variantId: editing.variantId, delta, reason: fullReason }) });
      await rows.reload(); setEditing(undefined); say({ tone: 'ok', text: `Ajuste de ${delta > 0 ? '+' : ''}${delta} registrado en «${editing.dish} · ${editing.variant}».` });
    } catch (caught) { setError(errorText(caught, 'No se pudo registrar el ajuste.')); }
    finally { setBusy(false); }
  }
  if (rows.error) return <EmptyState illustration="error" title="No pudimos cargar la disponibilidad" description={rows.error} />;
  if (!rows.data) return <div className="op-loading">{[0, 1, 2].map(index => <Skeleton key={index} height={52} radius="var(--radius-md)" />)}</div>;
  if (!rows.data.length) return <EmptyState title="Sin disponibilidad registrada" description="Los platos sin control de cantidad no aparecen aquí." />;
  return <>
    <p className="op-hint">Porciones por variante. Ajusta por ventas presenciales o reposición; cada ajuste guarda motivo, autor y fecha. Para marcar un plato agotado usa el interruptor del Menú.</p>
    <div className="ds-table-wrap"><table className="ds-table op-table">
      <thead><tr><th scope="col">Plato y variante</th><th scope="col" className="is-num">En existencia</th><th scope="col" className="is-num">Reservadas</th><th scope="col">Estado</th>{canAdjust && <th scope="col"><span className="ds-sr-only">Acciones</span></th>}</tr></thead>
      <tbody>{rows.data.map(row => <tr key={row.variantId}>
        <td data-label="Plato"><b>{row.dish}</b> <span className="op-muted">· {row.variant}</span></td>
        <td data-label="En existencia" className="is-num"><b>{row.onHand}</b></td>
        <td data-label="Reservadas" className="is-num">{row.reserved}</td>
        <td data-label="Estado">{row.soldOut ? <span className="ds-badge" data-status="REJECTED"><Icon name="utensilsOff" size={14} />Agotado</span> : <span className="ds-badge" data-status="READY"><Icon name="checkCircle" size={14} />Disponible</span>}</td>
        {canAdjust && <td className="op-actions"><button type="button" className="ds-btn ds-btn--secondary" onClick={() => open(row)}>Ajustar</button></td>}
      </tr>)}</tbody>
    </table></div>
    <Dialog open={Boolean(editing)} title={editing ? `Ajustar ${editing.dish} · ${editing.variant}` : 'Ajustar'} busy={busy} onClose={() => setEditing(undefined)}>
      {editing && <form className="menu-form" onSubmit={submit}>
        <p className="op-hint">En existencia: <b>{editing.onHand}</b> · Reservadas: <b>{editing.reserved}</b>. El backend rechaza ajustes que dejen menos unidades que las reservadas.</p>
        <div className="op-stepper" role="group" aria-label="Cantidad del ajuste">
          {[-5, -1].map(step => <button key={step} type="button" className="ds-btn ds-btn--secondary" aria-label={`Restar ${Math.abs(step)}`} onClick={() => setDelta(value => value + step)}>−{Math.abs(step)}</button>)}
          <label className="op-stepper__value"><span className="ds-sr-only">Ajuste</span><input type="number" step={1} value={delta} onChange={event => setDelta(Math.trunc(Number(event.target.value)))} /></label>
          {[1, 5].map(step => <button key={step} type="button" className="ds-btn ds-btn--secondary" aria-label={`Sumar ${step}`} onClick={() => setDelta(value => value + step)}>+{step}</button>)}
        </div>
        <p className="op-hint">{delta === 0 ? 'Elige una cantidad distinta de cero.' : `Se ${delta < 0 ? (Math.abs(delta) === 1 ? 'descontará' : 'descontarán') : (delta === 1 ? 'sumará' : 'sumarán')} ${Math.abs(delta)} ${Math.abs(delta) === 1 ? 'porción' : 'porciones'}.`}</p>
        <fieldset className="ds-filter-group"><legend className="ds-eyebrow">Motivo</legend>
          {ADJUST_REASONS.map(item => <button key={item} type="button" className="ds-chip" aria-pressed={reason === item} onClick={() => setReason(item)}><Icon name="check" size={16} className="ds-chip__check" />{item}</button>)}</fieldset>
        <label>Detalle {reason === 'Otro' ? '(obligatorio)' : '(opcional)'}<input maxLength={200} value={detail} onChange={event => setDetail(event.target.value)} /></label>
        {error && <p className="error" role="alert">{error}</p>}
        <button type="submit" className="ds-btn ds-btn--primary" disabled={busy || delta === 0}>{busy ? 'Guardando…' : 'Registrar ajuste'}</button>
      </form>}
    </Dialog>
  </>;
}

function Schedules({ auth, admin, say }: { auth: string; admin: boolean; say: (notice: Notice) => void }) {
  const rows = useLoad<Schedule[]>('/operation/schedules', auth);
  const [day, setDay] = useState<number>(); const [editing, setEditing] = useState<Schedule>(); const [removing, setRemoving] = useState<Schedule>();
  const [opens, setOpens] = useState('09:00'); const [closes, setCloses] = useState('17:00'); const [closed, setClosed] = useState(false);
  const [busy, setBusy] = useState(false); const [error, setError] = useState('');
  function add(dayOfWeek: number) { setEditing(undefined); setDay(dayOfWeek); setOpens('09:00'); setCloses('17:00'); setClosed(false); setError(''); }
  function edit(schedule: Schedule) { setEditing(schedule); setDay(schedule.dayOfWeek); setOpens(schedule.closed ? '09:00' : hhmm(schedule.opensAt)); setCloses(schedule.closed ? '17:00' : hhmm(schedule.closesAt)); setClosed(schedule.closed); setError(''); }
  function close() { setDay(undefined); setEditing(undefined); }
  async function submit(event: FormEvent) {
    event.preventDefault(); if (day === undefined) return;
    if (!closed && closes <= opens) { setError('La hora de cierre debe ser posterior a la de apertura.'); return; }
    setBusy(true); setError('');
    try {
      await api(editing ? `/admin/schedules/${editing.id}` : '/admin/schedules', auth, {
        method: editing ? 'PUT' : 'POST',
        body: JSON.stringify({ ...(!editing && { dayOfWeek: day }), opensAt: closed ? '00:00' : opens, closesAt: closed ? '00:00' : closes, closed }),
      });
      await rows.reload(); close(); say({ tone: 'ok', text: editing ? 'Horario actualizado.' : 'Horario guardado.' });
    }
    catch (caught) { setError(errorText(caught, 'No se pudo guardar el horario.')); }
    finally { setBusy(false); }
  }
  async function remove() {
    if (!removing) return;
    setBusy(true); setError('');
    try {
      await api(`/admin/schedules/${removing.id}`, auth, { method: 'DELETE' });
      await rows.reload(); setRemoving(undefined); say({ tone: 'ok', text: 'Horario eliminado.' });
    } catch (caught) { setError(errorText(caught, 'No se pudo eliminar el horario.')); }
    finally { setBusy(false); }
  }
  if (rows.error) return <EmptyState illustration="error" title="No pudimos cargar los horarios" description={rows.error} />;
  if (!rows.data) return <div className="op-loading">{[0, 1, 2].map(index => <Skeleton key={index} height={52} radius="var(--radius-md)" />)}</div>;
  return <>
    <ul className="op-days">{DAYS.map(({ day: number, label }) => {
      const items = rows.data!.filter(item => item.dayOfWeek === number);
      return <li key={number} className="op-day">
        <b>{label}</b>
        <span className="op-day__hours">{items.length ? items.map(item => <span key={item.id} className="op-day__interval">
          {item.closed ? <span className="ds-badge" data-status="EXPIRED"><Icon name="ban" size={14} />Cerrado</span>
            : <span className="ds-num op-day__range">{hhmm(item.opensAt)} – {hhmm(item.closesAt)}</span>}
          {admin && <button type="button" className="ds-btn ds-btn--ghost op-day__edit" onClick={() => edit(item)} aria-label={`Editar horario del ${label.toLowerCase()}${item.closed ? ' cerrado' : ` de ${hhmm(item.opensAt)} a ${hhmm(item.closesAt)}`}`}>Editar</button>}
          {admin && <button type="button" className="ds-btn ds-btn--ghost op-day__remove" onClick={() => { setError(''); setRemoving(item); }} aria-label={`Eliminar horario del ${label.toLowerCase()}${item.closed ? ' cerrado' : ` de ${hhmm(item.opensAt)} a ${hhmm(item.closesAt)}`}`}>Eliminar</button>}
        </span>) : <span className="op-muted">Sin horario</span>}</span>
        {admin && !items.length && <button type="button" className="ds-btn ds-btn--ghost" onClick={() => add(number)}><Icon name="plus" size={16} />Agregar</button>}
      </li>;
    })}</ul>
    <Dialog open={day !== undefined} title={`${editing ? 'Editar' : 'Agregar'} horario del ${DAYS.find(item => item.day === day)?.label.toLowerCase() ?? ''}`} busy={busy} onClose={close}>
      <form className="menu-form" onSubmit={submit}>
        <label className="ds-switch"><input type="checkbox" role="switch" checked={closed} onChange={event => setClosed(event.target.checked)} />Cerrado todo el día</label>
        {!closed && <div className="form-grid"><label>Abre<input type="time" value={opens} onChange={event => setOpens(event.target.value)} required /></label><label>Cierra<input type="time" value={closes} onChange={event => setCloses(event.target.value)} required /></label></div>}
        {error && <p className="error" role="alert">{error}</p>}
        <button type="submit" className="ds-btn ds-btn--primary" disabled={busy}>{busy ? 'Guardando…' : 'Guardar horario'}</button>
      </form>
    </Dialog>
    <Dialog open={Boolean(removing)} title={`Eliminar horario del ${DAYS.find(item => item.day === removing?.dayOfWeek)?.label.toLowerCase() ?? ''}`} busy={busy} onClose={() => setRemoving(undefined)}>
      <div className="menu-form">
        <p className="op-hint">Se quitará este intervalo. Si es el último del día, Dinia no tomará pedidos para ese día. Podrás agregar otro horario después.</p>
        {error && <p className="error" role="alert">{error}</p>}
        <button type="button" className="ds-btn ds-btn--danger" disabled={busy} onClick={() => void remove()}>{busy ? 'Eliminando…' : 'Eliminar horario'}</button>
      </div>
    </Dialog>
  </>;
}

function Delivery({ auth, admin, say }: { auth: string; admin: boolean; say: (notice: Notice) => void }) {
  const current = useLoad<DeliveryFee>('/operation/delivery-fee', auth);
  const [fee, setFee] = useState(''); const [busy, setBusy] = useState(false); const [error, setError] = useState('');
  useEffect(() => { if (current.data) setFee(current.data.fee ?? ''); }, [current.data]);
  async function submit(event: FormEvent) {
    event.preventDefault();
    if (!/^\d+(\.\d{1,2})?$/.test(fee.trim()) || Number(fee) > 100) { setError('Indica una tarifa entre $0 y $100 con hasta dos decimales.'); return; }
    setBusy(true); setError('');
    try { await api('/admin/operation/delivery-fee', auth, { method: 'PUT', body: JSON.stringify({ fee: fee.trim() }) }); await current.reload(); say({ tone: 'ok', text: 'Tarifa fija de entrega guardada.' }); }
    catch (caught) { setError(errorText(caught, 'No se pudo guardar la tarifa.')); }
    finally { setBusy(false); }
  }
  if (current.error) return <EmptyState illustration="error" title="No pudimos cargar la tarifa" description={current.error} />;
  if (!current.data) return <Skeleton height={90} radius="var(--radius-md)" />;
  return <>
    <p className="op-hint">La entrega tiene una tarifa única por restaurante. La dirección se guarda para preparar el envío; no se calcula distancia ni zona.</p>
    <p>Tarifa vigente: <strong>{current.data.fee == null ? 'Sin configurar' : money(current.data.fee)}</strong></p>
    {admin && <form className="op-delivery-form" onSubmit={submit}>
      <label className="ds-field" htmlFor="delivery-flat-fee">
        <span className="ds-field__label">Tarifa fija por entrega (USD)</span>
        <span className="op-delivery-form__amount"><span aria-hidden="true">$</span><input id="delivery-flat-fee" className="ds-input" inputMode="decimal" value={fee} onChange={event => { setFee(event.target.value); setError(''); }} placeholder="2.00" aria-invalid={Boolean(error)} aria-describedby={error ? 'delivery-flat-fee-error' : undefined} /></span>
      </label>
      <button type="submit" className="ds-btn ds-btn--primary" disabled={busy}>{busy ? 'Guardando…' : 'Guardar tarifa'}</button>
      {error && <p id="delivery-flat-fee-error" className="ds-field__error" role="alert"><Icon name="alert" size={16} />{error}</p>}
    </form>}
  </>;
}
export function OperationPage({ auth, user }: { auth: string; user: User }) {
  const admin = user.roles.includes('ROLE_ADMIN'); const canAdjust = admin || user.roles.includes('ROLE_CAJA');
  const [tab, setTab] = useState<Tab>('bot'); const [notice, setNotice] = useState<Notice>();
  useEffect(() => { if (!notice) return; const timer = setTimeout(() => setNotice(undefined), 6000); return () => clearTimeout(timer); }, [notice]);
  return <section className="op">
    <PageHeader title="Operación diaria" subtitle="Atención automática, porciones disponibles, horarios y tarifa de entrega." />
    <div className="ds-tabs op-tabs" role="tablist" aria-label="Secciones de operación">
      {TABS.map(item => <button key={item.id} type="button" role="tab" id={`op-tab-${item.id}`} aria-controls={`op-panel-${item.id}`} className="ds-tab" aria-selected={tab === item.id} onClick={() => setTab(item.id)}><Icon name={item.icon} size={18} />{item.label}</button>)}
    </div>
    {notice && <p className="orders-notice op-notice" data-tone={notice.tone} role={notice.tone === 'error' ? 'alert' : 'status'}><Icon name={notice.tone === 'ok' ? 'checkCircle' : 'alert'} size={18} />{notice.text}</p>}
    <div className="ds-card op-panel" role="tabpanel" id={`op-panel-${tab}`} aria-labelledby={`op-tab-${tab}`}>
      {tab === 'bot' && <BotControl auth={auth} admin={admin} say={setNotice} />}
      {tab === 'availability' && <AvailabilityTab auth={auth} canAdjust={canAdjust} say={setNotice} />}
      {tab === 'schedules' && <Schedules auth={auth} admin={admin} say={setNotice} />}
      {tab === 'delivery' && <Delivery auth={auth} admin={admin} say={setNotice} />}
    </div>
  </section>;
}
