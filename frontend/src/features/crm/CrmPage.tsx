import { FormEvent, useCallback, useEffect, useRef, useState } from 'react';
import { Icon, IconName } from '../../design/Icon';
import { EmptyState, PageHeader, Skeleton } from '../../design/States';
import { StatusBadge } from '../../design/StatusBadge';
import { api } from '../../shared/api';
import { actionLabels, ConversationCart, LinkedOrder, OrderPanel } from './OrderPanel';
import './crm.css';

/** Contrato de `GET /crm/conversations`, `GET /crm/conversations/{id}` y derivaciones (docs/contratos-api.md). */
type Handoff = { id: string; status: 'OPEN' | 'IN_PROGRESS' | 'RESOLVED'; reason: string; context: string; assignee: string | null; mine: boolean };
type Conversation = { id: string; pendingAction: LinkedOrder['pendingAction']; customerId: string | null; customerName: string; phone: string | null; controlMode: 'AGENT' | 'HUMAN'; externalChannel: 'WHATSAPP' | null; awaitingReply: boolean; lastAuthor: string | null; lastMessage: string | null; lastMessageAt: string; handoff: Handoff | null };
type Page = { items: Conversation[]; page: number; size: number; total: number };
type Metrics = { total: number; mine: number; requiresAttention: number; attendedByAi: number; humanControl: number; resolvedHandoffs: number };
type Message = { id: string; authorType: 'CUSTOMER' | 'AGENT' | 'STAFF'; authorEmail: string | null; body: string; createdAt: string; deliveryStatus: 'PENDING' | 'SENT' | 'FAILED' | null; mediaType: string | null };
type Customer = { id: string; name: string; phone: string; since: string; history: { orders: number; completed: number; completedAmount: number; recent: Array<{ id: string; publicCode: string; status: string; total: number; createdAt: string }> } };
type Detail = { linkedOrders: LinkedOrder[]; cart: ConversationCart | null; conversation: Conversation; canReply: boolean; botEnabled: boolean; messages: Message[]; customer: Customer | null };
type Pane = 'list' | 'thread' | 'customer';


const authorLabels: Record<Message['authorType'], string> = { CUSTOMER: 'Cliente', AGENT: 'Dinia', STAFF: 'Personal' };
const handoffMeta: Record<Handoff['status'], { label: string; icon: IconName }> = { OPEN: { label: 'Derivación abierta', icon: 'alert' }, IN_PROGRESS: { label: 'En atención', icon: 'user' }, RESOLVED: { label: 'Resuelta', icon: 'checkCircle' } };
const REFRESH_MS = 20_000;
const THREAD_REFRESH_MS = 8_000;
const money = (value: number) => new Intl.NumberFormat('es-EC', { style: 'currency', currency: 'USD' }).format(value);
const clock = (value: string) => new Intl.DateTimeFormat('es-EC', { hour: '2-digit', minute: '2-digit' }).format(new Date(value));
const shortDate = (value: string) => new Intl.DateTimeFormat('es-EC', { day: 'numeric', month: 'short', year: 'numeric' }).format(new Date(value));
const initials = (name: string) => name.split(/\s+/).filter(Boolean).slice(0, 2).map(part => part[0]?.toUpperCase()).join('') || '?';
const relative = new Intl.RelativeTimeFormat('es', { numeric: 'auto' });
function ago(value: string) {
  const minutes = Math.round((Date.now() - new Date(value).getTime()) / 60_000);
  if (minutes < 1) return 'ahora';
  if (minutes < 60) return `${minutes} min`;
  if (minutes < 1440) return `${Math.round(minutes / 60)} h`;
  return new Intl.DateTimeFormat('es-EC', { day: 'numeric', month: 'short' }).format(new Date(value));
}
function dayLabel(value: string) {
  const day = new Date(value); const today = new Date();
  const diff = Math.round((new Date(today.toDateString()).getTime() - new Date(day.toDateString()).getTime()) / 86_400_000);
  if (diff === 0 || diff === 1) return relative.format(-diff, 'day').replace(/^./, letter => letter.toUpperCase());
  return new Intl.DateTimeFormat('es-EC', { weekday: 'long', day: 'numeric', month: 'long' }).format(day).replace(/^./, letter => letter.toUpperCase());
}

const filters: { tab: string; label: string; count: keyof Metrics; icon: IconName }[] = [
  { tab: 'ALL', label: 'Todas', count: 'total', icon: 'chat' },
  { tab: 'PENDING', label: 'Pendientes', count: 'requiresAttention', icon: 'clock' },
  { tab: 'HUMAN', label: 'Control humano', count: 'humanControl', icon: 'user' },
  { tab: 'MINE', label: 'Mis chats', count: 'mine', icon: 'phone' },
  { tab: 'AI', label: 'Atiende Dinia', count: 'attendedByAi', icon: 'monitor' },
  { tab: 'RESOLVED', label: 'Resueltas', count: 'resolvedHandoffs', icon: 'checkCircle' },
];

function MessageMedia({ auth, conversationId, message }: { auth: string; conversationId: string; message: Message }) {
  const [url, setUrl] = useState('');
  const [error, setError] = useState(false);
  const [expanded, setExpanded] = useState(false);
  useEffect(() => {
    const controller = new AbortController();
    let objectUrl = '';
    fetch(`/api/v1/crm/conversations/${conversationId}/messages/${message.id}/media`,
      { headers: { Authorization: `Basic ${auth}` }, signal: controller.signal })
      .then(response => { if (!response.ok) throw new Error(); return response.blob(); })
      .then(blob => { if (!controller.signal.aborted) { objectUrl = URL.createObjectURL(blob); setUrl(objectUrl); } })
      .catch(() => { if (!controller.signal.aborted) setError(true); });
    return () => { controller.abort(); if (objectUrl) URL.revokeObjectURL(objectUrl); };
  }, [auth, conversationId, message.id]);
  if (error) return <span className="crm-media-error">No se pudo cargar el archivo.</span>;
  if (!url) return <span className="crm-media-loading">Cargando imagen…</span>;
  if (message.mediaType === 'application/pdf') return <a href={url} target="_blank" rel="noreferrer">Ver documento recibido</a>;
  return <button type="button" className="crm-media-button" onClick={() => setExpanded(true)} aria-label="Ampliar imagen recibida">
    <img src={url} alt="Imagen enviada por el cliente" />
    {expanded && <span className="crm-media-overlay" role="presentation" onClick={event => { event.stopPropagation(); setExpanded(false); }}>
      <img src={url} alt="Imagen enviada por el cliente ampliada" />
      <span>Cerrar imagen</span>
    </span>}
  </button>;
}

export function ConversationFilters({ metrics, active, onSelect }: { metrics?: Metrics; active: string; onSelect: (tab: string) => void }) {
  return <div className="crm-filters" role="group" aria-label="Filtrar conversaciones">
    {filters.map(({ tab, label, count, icon }) => <button key={tab} type="button" className="ds-chip" data-filter={tab}
      aria-pressed={active === tab} onClick={() => onSelect(tab)}>
      <Icon name={icon} size={16} />
      {label}
      <span className="ds-chip__count">{metrics?.[count] ?? '–'}</span>
    </button>)}
  </div>;
}

function ConversationState({ item }: { item: Conversation }) {
  if (item.pendingAction) return <span className="crm-conversation-state" data-tone="attention"><i aria-hidden="true" />{actionLabels[item.pendingAction]}</span>;
  const state = item.awaitingReply
    ? { tone: 'attention', label: 'Por responder' }
    : item.handoff?.status === 'OPEN'
      ? { tone: 'handoff', label: 'Derivación abierta' }
      : item.controlMode === 'HUMAN'
        ? { tone: 'human', label: 'Control humano' }
        : item.handoff?.status === 'RESOLVED'
          ? { tone: 'resolved', label: 'Derivación resuelta' }
          : { tone: 'agent', label: 'Atiende IA' };
  return <span className="crm-conversation-state" data-tone={state.tone}><i aria-hidden="true" />{state.label}</span>;
}

function ReleaseDialog({ open, busy, onCancel, onConfirm }: { open: boolean; busy: boolean; onCancel: () => void; onConfirm: () => void }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => { if (open) { if (!ref.current?.open) ref.current?.showModal(); } else ref.current?.close(); }, [open]);
  return <dialog ref={ref} className="ds-modal" aria-labelledby="crm-release-title" onCancel={event => { event.preventDefault(); if (!busy) onCancel(); }}>
    <div className="ds-modal__body"><h2 id="crm-release-title" style={{ fontSize: 'var(--text-xl)' }}>¿Devolver el control a IA?</h2>
      <p className="ds-muted" style={{ margin: 0 }}>La derivación quedará resuelta y la conversación volverá al agente. Queda registrado en la auditoría.</p></div>
    <div className="ds-modal__actions"><button type="button" className="ds-btn ds-btn--secondary" disabled={busy} onClick={onCancel}>Volver</button><button type="button" className="ds-btn ds-btn--primary" disabled={busy} onClick={onConfirm}>{busy ? 'Devolviendo…' : 'Devolver a IA'}</button></div>
  </dialog>;
}

export function CustomerCard({ customer, onOpenOrder }: { customer: Customer | null; onOpenOrder: (id: string, code: string) => void }) {
  if (!customer) return null;
  return <>
    <details className="crm-section crm-activity" open>
      <summary><span>Actividad reciente</span><Icon name="chevronDown" size={18} /></summary>
      <div className="crm-activity__body">
        <span className="crm-line"><Icon name="calendar" size={16} />Cliente desde {shortDate(customer.since)}</span>
        <dl className="crm-stats">
          <div><dt>Pedidos</dt><dd className="ds-num">{customer.history.orders}</dd></div>
          <div><dt>Completados</dt><dd className="ds-num">{customer.history.completed}</dd></div>
          <div className="crm-stats__wide"><dt>Ventas completadas</dt><dd className="ds-num">{money(customer.history.completedAmount)}</dd></div>
        </dl>
        {customer.phone && !customer.phone.startsWith('RAG-') && <span className="crm-line"><Icon name="phone" size={16} />{customer.phone}</span>}
      </div>
    </details>
    <details className="crm-section crm-history" open>
      <summary><span>Historial de pedidos</span><Icon name="chevronDown" size={18} /></summary>
      {customer.history.recent.length ? <ul className="crm-orders">{customer.history.recent.map(order => <li key={order.id}>
        <div className="crm-order">
          <span className="crm-order__top"><b className="crm-order__code">{order.publicCode}</b><span className="ds-num">{money(order.total)}</span></span>
          <span className="crm-order__bottom"><StatusBadge status={order.status} /><span>{shortDate(order.createdAt)}</span></span>
          <button type="button" className="ds-btn ds-btn--secondary crm-order__view" onClick={() => onOpenOrder(order.id, order.publicCode)} aria-label={`Ver pedido ${order.publicCode}`}>Ver pedido</button>
        </div>
      </li>)}</ul> : <p className="crm-muted">Sin pedidos anteriores.</p>}
    </details>
  </>;
}

function Thread({ auth, id, onChanged, onBack, onShowCustomer, onOpenOrder, pane }: { auth: string; id: string; pane: Pane; onChanged: () => void; onBack: () => void; onShowCustomer: () => void; onOpenOrder: (id: string, code: string) => void }) {
  const [detail, setDetail] = useState<Detail>(); const [error, setError] = useState(''); const [draft, setDraft] = useState(''); const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<{ tone: 'ok' | 'error'; text: string }>(); const [releasing, setReleasing] = useState(false);
  const retry = useRef<{ body: string; key: string } | null>(null);
  const list = useRef<HTMLOListElement>(null);
  const request = useRef(0);
  const load = useCallback(async () => {
    const version = ++request.current;
    try {
      const next = await api<Detail>(`/crm/conversations/${id}`, auth);
      if (request.current === version) { setDetail(next); setError(''); }
    } catch (caught) {
      if (request.current === version) setError(caught instanceof Error ? caught.message : 'No se pudo cargar la conversación.');
    }
  }, [auth, id]);
  useEffect(() => { void load(); const timer = setInterval(() => { if (document.visibilityState === 'visible') void load(); }, THREAD_REFRESH_MS); return () => clearInterval(timer); }, [load]);
  // Solo se desplaza la lista de mensajes: el último queda visible sin mover la página.
  useEffect(() => { if (list.current) list.current.scrollTop = list.current.scrollHeight; }, [detail?.messages.length, pane]);
  useEffect(() => { if (!notice) return; const timer = setTimeout(() => setNotice(undefined), 6000); return () => clearTimeout(timer); }, [notice]);

  async function control(action: 'claim' | 'release') {
    if (!detail?.conversation.handoff) return;
    setBusy(true);
    try {
      await api(`/handoffs/${detail.conversation.handoff.id}/${action}`, auth, { method: 'POST' }); setReleasing(false); await load(); onChanged();
      setNotice({ tone: 'ok', text: action === 'claim' ? 'Tienes el control: el agente no responderá en esta conversación.' : 'Control liberado: la conversación vuelve al agente.' });
    } catch (caught) { setReleasing(false); setNotice({ tone: 'error', text: caught instanceof Error ? caught.message : 'No se pudo cambiar el control.' }); }
    finally { setBusy(false); }
  }
  async function send(event: FormEvent) {
    event.preventDefault(); if (!draft.trim()) return;
    const body = draft.trim();
    if (retry.current?.body !== body) retry.current = { body, key: crypto.randomUUID() };
    setBusy(true);
    try {
      await api(`/crm/conversations/${id}/messages`, auth, { method: 'POST', headers: { 'Idempotency-Key': retry.current.key }, body: JSON.stringify({ body }) });
      retry.current = null; setDraft(''); await load(); onChanged();
      setNotice({ tone: 'ok', text: detail?.conversation.externalChannel === 'WHATSAPP' ? 'Respuesta enviada por WhatsApp.' : 'Respuesta registrada en la conversación de prueba.' });
    } catch (caught) { setNotice({ tone: 'error', text: caught instanceof Error ? caught.message : 'No se pudo registrar la respuesta.' }); }
    finally { setBusy(false); }
  }

  const back = <button type="button" className="ds-btn ds-btn--ghost crm-back" onClick={onBack}><Icon name="arrowLeft" size={18} />Conversaciones</button>;
  if (error && !detail) return <><section className="crm-pane crm-thread">{back}<EmptyState illustration="error" title="No pudimos abrir la conversación" description={error} action={<button type="button" className="ds-btn ds-btn--primary" onClick={() => void load()}><Icon name="refresh" />Reintentar</button>} /></section><aside className="crm-pane crm-side" /></>;
  if (!detail) return <><section className="crm-pane crm-thread" aria-busy="true"><div className="crm-thread__loading"><Skeleton width="40%" height={24} /><Skeleton width="60%" height={60} radius="var(--radius-lg)" /><Skeleton width="50%" height={60} radius="var(--radius-lg)" /></div></section><aside className="crm-pane crm-side" aria-busy="true"><Skeleton height={120} radius="var(--radius-lg)" /></aside></>;

  const { conversation, messages, customer, canReply, botEnabled } = detail;
  const handoff = conversation.handoff;
  let lastDay = '';
  return <>
    <section className="crm-pane crm-thread" aria-label={`Conversación con ${conversation.customerName}`}>
      <header className="crm-thread__head">
        {back}
        <div className="crm-thread__who">
          <span className="crm-avatar" aria-hidden="true">{initials(conversation.customerName)}</span>
          <div><h2>{conversation.customerName}</h2><span className="crm-line"><Icon name={conversation.controlMode === 'HUMAN' || !botEnabled ? 'user' : 'chat'} size={16} />{conversation.controlMode === 'HUMAN' ? `Control humano${handoff?.mine ? ': tú' : handoff?.assignee ? `: ${handoff.assignee}` : ''}` : botEnabled ? 'Atiende Dinia' : 'Atención manual'}</span></div>
        </div>
        <div className="crm-thread__actions">
          <button type="button" className="ds-btn ds-btn--secondary crm-customer-toggle" aria-pressed={pane === 'customer'} onClick={onShowCustomer}><Icon name="receipt" size={18} />Pedido y pago</button>
          {handoff?.status === 'OPEN' && <button type="button" className="ds-btn ds-btn--primary" disabled={busy} onClick={() => void control('claim')}><Icon name="user" size={18} />Tomar control</button>}
          {botEnabled && handoff?.status === 'IN_PROGRESS' && handoff.mine && <button type="button" className="ds-btn ds-btn--secondary" disabled={busy} onClick={() => setReleasing(true)}>Devolver a IA</button>}
        </div>
      </header>

      {handoff && handoff.status !== 'RESOLVED' && <div className="crm-handoff" data-status={handoff.status}>
        <Icon name={handoffMeta[handoff.status].icon} size={18} />
        <div><b>{handoffMeta[handoff.status].label}: {handoff.reason}</b><span>{handoff.context}</span>{handoff.assignee && <span>Responsable: {handoff.mine ? 'tú' : handoff.assignee}</span>}</div>
      </div>}
      {error && <p className="ds-field__error" role="alert">{error}</p>}
      {notice && <p className="orders-notice crm-notice" data-tone={notice.tone} role={notice.tone === 'error' ? 'alert' : 'status'}><Icon name={notice.tone === 'ok' ? 'checkCircle' : 'alert'} size={18} />{notice.text}</p>}

      <ol ref={list} className="crm-messages" aria-label="Mensajes">
        {messages.length === 0 && <li className="crm-muted">Sin mensajes.</li>}
        {messages.map(message => {
          const day = dayLabel(message.createdAt); const showDay = day !== lastDay; lastDay = day;
          return [showDay && <li key={`d-${message.id}`} className="crm-day" aria-hidden="true"><span>{day}</span></li>,
            <li key={message.id} className="crm-msg" data-author={message.authorType}>
              <p className="crm-msg__meta"><b>{authorLabels[message.authorType]}</b>{message.authorEmail ? ` · ${message.authorEmail}` : ''} · <time dateTime={message.createdAt}>{clock(message.createdAt)}</time></p>
              <div className="crm-msg__body">
                {message.mediaType ? <MessageMedia auth={auth} conversationId={id} message={message} /> : message.body}
              </div>
              {message.authorType === 'STAFF' && message.deliveryStatus && <p className="crm-msg__meta">WhatsApp: {message.deliveryStatus === 'SENT' ? 'enviado' : message.deliveryStatus === 'FAILED' ? 'no enviado; reintenta desde el cuadro de respuesta' : 'enviando'}</p>}
            </li>];
        })}
      </ol>

      {canReply && <form className="crm-reply" onSubmit={send}>
        <label htmlFor="crm-reply" className="ds-sr-only">Responder como personal</label>
        <textarea id="crm-reply" className="ds-input" rows={2} maxLength={2000} value={draft} disabled={!canReply || busy}
          onChange={event => setDraft(event.target.value)} onKeyDown={event => { if (event.key === 'Enter' && !event.shiftKey) { event.preventDefault(); event.currentTarget.form?.requestSubmit(); } }}
          placeholder={conversation.externalChannel === 'WHATSAPP' ? 'Responder por WhatsApp…' : 'Responder en este chat de prueba…'} />
        <button type="submit" className="ds-btn ds-btn--primary" disabled={busy || !draft.trim()}>{busy ? 'Enviando…' : 'Enviar'}<Icon name="arrowRight" size={18} /></button>
      </form>}
    </section>
    <aside className="crm-pane crm-side" aria-label="Pedido y pago">
      <header className="crm-side__head"><button type="button" className="ds-btn ds-btn--ghost crm-back" onClick={onShowCustomer}><Icon name="arrowLeft" size={18} />Conversación</button></header>
      <details className="crm-section crm-current" open>
        <summary><span>Pedido y pago</span><Icon name="chevronDown" size={18} /></summary>
        <OrderPanel auth={auth} conversationId={id} links={detail.linkedOrders} cart={detail.cart} onChanged={() => { void load(); onChanged(); }} />
      </details>
      <CustomerCard customer={customer} onOpenOrder={onOpenOrder} />
    </aside>
    <ReleaseDialog open={releasing} busy={busy} onCancel={() => setReleasing(false)} onConfirm={() => void control('release')} />
  </>;
}

export function CrmPage({ auth, onOpenOrder, initialConversation }: { auth: string; onOpenOrder: (id: string, code: string) => void; initialConversation?: string }) {
  // Abierta desde Derivaciones: «Todas» para que la conversación elegida aparezca en la lista.
  const [tab, setTab] = useState(initialConversation ? 'ALL' : 'PENDING'); const [search, setSearch] = useState(''); const [q, setQ] = useState('');
  const [data, setData] = useState<Page>(); const [metrics, setMetrics] = useState<Metrics>(); const [error, setError] = useState('');
  const [selected, setSelected] = useState<string | undefined>(initialConversation); const [pane, setPane] = useState<Pane>(initialConversation ? 'thread' : 'list');
  useEffect(() => { const timer = setTimeout(() => setQ(search.trim()), 300); return () => clearTimeout(timer); }, [search]);

  const listRequest = useRef(0);
  const load = useCallback(async () => {
    const version = ++listRequest.current;
    const params = (forTab: string, size: number) => { const query = new URLSearchParams({ tab: forTab, size: String(size) }); if (q) query.set('q', q); return query; };
    try {
      const [list, nextMetrics] = await Promise.all([api<Page>(`/crm/conversations?${params(tab, 50)}`, auth), api<Metrics>('/crm/conversations/metrics', auth)]);
      if (version === listRequest.current) { setData(list); setMetrics(nextMetrics); setError(''); }
    } catch (caught) {
      if (version === listRequest.current) setError(caught instanceof Error ? caught.message : 'No se pudieron cargar las conversaciones.');
    }
  }, [auth, tab, q]);
  useEffect(() => { void load(); const timer = setInterval(() => { if (document.visibilityState === 'visible') void load(); }, REFRESH_MS); return () => clearInterval(timer); }, [load]);

  function open(id: string) { setSelected(id); setPane('thread'); }

  return <section className="crm">
    <PageHeader title="Conversaciones" aside={<ConversationFilters metrics={metrics} active={tab} onSelect={next => {
      setTab(next);
      setPane('list');
    }} />} />
    <div className="crm-layout ds-card" data-pane={pane} data-selected={Boolean(selected)}>
      <nav className="crm-pane crm-list" aria-label="Conversaciones">
        <div className="crm-search">
          <label className="ds-search"><span className="ds-sr-only">Buscar conversaciones por nombre o teléfono</span><Icon name="search" />
            <input className="ds-input" type="search" value={search} maxLength={80} placeholder="Nombre o teléfono" onChange={event => setSearch(event.target.value)} /></label>
        </div>
        {error && <p className="ds-field__error crm-list__error" role="alert"><Icon name="alert" size={16} />{error}</p>}
        {!data ? <div className="crm-list__loading">{[0, 1, 2, 3].map(index => <Skeleton key={index} height={64} radius="var(--radius-md)" />)}</div>
          : data.items.length === 0 ? <EmptyState compact illustration="done" title={q ? 'Sin resultados' : tab === 'PENDING' ? 'Todo al día' : 'Sin conversaciones'} description={q ? 'Prueba con otro nombre o teléfono.' : tab === 'PENDING' ? 'No hay mensajes, pedidos ni cobros pendientes.' : 'No hay conversaciones para este filtro.'} />
            : <ul className="crm-items">{data.items.map(item => <li key={item.id}>
              <button type="button" className="crm-item" aria-current={selected === item.id ? 'true' : undefined} onClick={() => open(item.id)}>
                <span className="crm-item__body">
                  <span className="crm-item__top"><b>{item.customerName}</b><time dateTime={item.lastMessageAt}>{ago(item.lastMessageAt)}</time></span>
                  <ConversationState item={item} />
                </span>
              </button>
            </li>)}</ul>}
      </nav>
      {selected ? <Thread key={selected} auth={auth} id={selected} pane={pane} onChanged={() => void load()} onBack={() => setPane('list')} onShowCustomer={() => setPane(current => current === 'customer' ? 'thread' : 'customer')} onOpenOrder={onOpenOrder} />
        : <section className="crm-pane crm-thread crm-thread--empty"><EmptyState title="Elige una conversación" description="Aquí podrás leer los mensajes y gestionar el pedido." /></section>}
    </div>
  </section>;
}
