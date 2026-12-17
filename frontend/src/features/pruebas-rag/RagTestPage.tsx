import { FormEvent, KeyboardEvent, useEffect, useRef, useState } from 'react';
import { Icon } from '../../design/Icon';
import { PageHeader } from '../../design/States';
import { api } from '../../shared/api';
import './rag-test.css';

type ToolCall = { name: string; code: string; ok: boolean; durationMs: number };
type Trace = { model: string; rounds: number; calls: ToolCall[]; inputTokens: number; cachedTokens: number; outputTokens: number; reasoningTokens: number };
type Message = { id: string; authorType: 'CUSTOMER' | 'AGENT' | 'STAFF'; body: string; createdAt: string; trace?: Trace | null };
type Variant = { id: string; name: string; price: number; available: boolean };
type Dish = { id: string; name: string; description: string; variants: Variant[] };
type CartItem = { id: string; dish: string; variant: string; subtotal: number; options: { type: string; name: string }[] };
type Cart = { status: 'ACTIVE' | 'CHECKOUT' | 'SUBMITTED'; fulfillmentMode?: 'PICKUP' | 'DELIVERY'; customerName?: string; customerPhone?: string; pickupTime?: string; deliveryZoneId?: string; deliveryAddress?: string; deliveryReference?: string; items: CartItem[]; subtotal: number; deliveryFee: number; total: number };
type ChatState = { id: string; controlMode: 'AGENT' | 'HUMAN'; messages: Message[]; cart: Cart; menu: Dish[]; confirmationMessageId?: string | null };
type Checkout = { fulfillmentMode: 'PICKUP' | 'DELIVERY'; customerName: string; customerPhone: string; pickupTime: string; deliveryAddress: string; deliveryReference: string };

const labels: Record<Message['authorType'], string> = { CUSTOMER: 'Cliente de prueba', AGENT: 'Dinia · Mesera virtual', STAFF: 'Personal' };
const money = (value: number) => new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' }).format(value || 0);
const time = (value: string) => new Intl.DateTimeFormat('es-EC', { hour: '2-digit', minute: '2-digit' }).format(new Date(value));
const count = (value: number) => new Intl.NumberFormat('es-EC').format(value || 0);

/** Detalle técnico solo de este canal: funciones pedidas por el modelo, su código, duración y tokens del mensaje. */
export function TraceDetail({ trace }: { trace: Trace }) {
  return <details className="rag-test-trace"><summary>Detalle técnico · {trace.calls.length} {trace.calls.length === 1 ? 'función' : 'funciones'} · {count(trace.inputTokens + trace.outputTokens)} tokens</summary>
    {trace.calls.length > 0 && <ol>{trace.calls.map((call, index) => <li key={`${call.name}-${index}`}><code>{call.name}</code><span>{call.ok ? 'Correcta' : 'Con error'}: {call.code}</span><small>{count(call.durationMs)} ms</small></li>)}</ol>}
    <p>Entrada {count(trace.inputTokens)} (en caché {count(trace.cachedTokens)}) · salida {count(trace.outputTokens)} (razonamiento {count(trace.reasoningTokens)}) · {trace.rounds} {trace.rounds === 1 ? 'vuelta' : 'vueltas'} · {trace.model}</p>
  </details>;
}

const blank: Checkout = { fulfillmentMode: 'PICKUP', customerName: '', customerPhone: '', pickupTime: '', deliveryAddress: '', deliveryReference: '' };

/** Chat interno: conversa con RAG y crea solicitudes reales solo tras una confirmación explícita. */
export function RagTestPage({ auth, sessionKey, onOpenCrm }: { auth: string; sessionKey: string; onOpenCrm: (conversationId: string) => void }) {
  const [chat, setChat] = useState<ChatState>();
  const [restoring, setRestoring] = useState(true);
  const [restoreError, setRestoreError] = useState(false);
  const [retryRestore, setRetryRestore] = useState(0);
  const [draft, setDraft] = useState('');
  const [checkout, setCheckout] = useState<Checkout>(blank);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const chatRef = useRef<ChatState | undefined>(undefined);
  const sendQueue = useRef<Promise<void>>(Promise.resolve());
  const pendingSends = useRef(0);
  const savedConversationKey = `restaurant.rag-test.conversation.${sessionKey}`;

  useEffect(() => {
    let active = true;
    let id = '';
    try { id = localStorage.getItem(savedConversationKey) ?? ''; } catch { /* Continúa sin persistencia local. */ }
    if (!id) { setRestoreError(false); setRestoring(false); return; }
    setRestoring(true);
    void api<ChatState>(`/admin/rag-test/conversations/${id}`, auth)
      .then(saved => { if (active) { chatRef.current = saved; setChat(saved); setRestoreError(false); } })
      .catch(() => { if (active) { setRestoreError(true); setError('No pude recuperar la conversación. Puedes reintentar o iniciar una nueva.'); } })
      .finally(() => { if (active) setRestoring(false); });
    return () => { active = false; };
  }, [auth, savedConversationKey, retryRestore]);
  useEffect(() => {
    if (!chat?.id || busy) return;
    let active = true;
    const refresh = () => { void api<ChatState>(`/admin/rag-test/conversations/${chat.id}`, auth)
      .then(latest => { if (active && (latest.controlMode !== chatRef.current?.controlMode || latest.messages.length !== chatRef.current?.messages.length)) {
        chatRef.current = latest;
        setChat(latest);
      } }).catch(() => { /* El siguiente sondeo recuperará el estado. */ }); };
    const timer = window.setInterval(refresh, 5000);
    return () => { active = false; window.clearInterval(timer); };
  }, [auth, busy, chat?.id, chat?.controlMode]);
  useEffect(() => { if (chat) setCheckout({ fulfillmentMode: chat.cart.fulfillmentMode || 'PICKUP', customerName: chat.cart.customerName || '', customerPhone: chat.cart.customerPhone || '', pickupTime: chat.cart.pickupTime ? chat.cart.pickupTime.slice(0, 16) : '', deliveryAddress: chat.cart.deliveryAddress || '', deliveryReference: chat.cart.deliveryReference || '' }); }, [chat]);
  function remember(next: ChatState) { chatRef.current = next; setChat(next); try { localStorage.setItem(savedConversationKey, next.id); } catch { /* El hilo sigue disponible mientras la página permanezca abierta. */ } }
  async function run(request: () => Promise<ChatState>, fallback: string) { setBusy(true); setError(''); try { remember(await request()); return true; } catch (caught) { setError(caught instanceof Error ? caught.message : fallback); return false; } finally { setBusy(false); } }
  async function start() { if (await run(() => api<ChatState>('/admin/rag-test/conversations', auth, { method: 'POST' }), 'No se pudo iniciar la prueba')) setRestoreError(false); }
  function send(event: FormEvent) {
    event.preventDefault();
    const body = draft.trim();
    if (!body || restoring || restoreError) return;
    setDraft('');
    setError('');
    pendingSends.current += 1;
    setBusy(true);
    sendQueue.current = sendQueue.current.then(async () => {
      let current = chatRef.current;
      if (!current) { current = await api<ChatState>('/admin/rag-test/conversations', auth, { method: 'POST' }); remember(current); }
      remember(await api<ChatState>(`/admin/rag-test/conversations/${current.id}/messages`, auth, { method: 'POST', body: JSON.stringify({ body }) }));
    }).catch(caught => setError(caught instanceof Error ? caught.message : 'No se pudo enviar el mensaje'))
      .finally(() => { pendingSends.current -= 1; if (pendingSends.current === 0) setBusy(false); });
  }
  async function add(variantId: string) { if (chat) await run(() => api<ChatState>(`/admin/rag-test/conversations/${chat.id}/cart/items`, auth, { method: 'POST', body: JSON.stringify({ variantId, quantity: 1, extraOptionIds: [], removedIngredientIds: [], instructionIds: [] }) }), 'No se pudo agregar la unidad'); }
  async function remove(itemId: string) { if (chat) await run(() => api<ChatState>(`/admin/rag-test/conversations/${chat.id}/cart/items/${itemId}`, auth, { method: 'DELETE' }), 'No se pudo quitar la unidad'); }
  async function review(event: FormEvent) { event.preventDefault(); if (!chat) return; const payload = { ...checkout, pickupTime: checkout.fulfillmentMode === 'PICKUP' && checkout.pickupTime ? new Date(checkout.pickupTime).toISOString() : null, deliveryAddress: checkout.fulfillmentMode === 'DELIVERY' ? checkout.deliveryAddress : null, deliveryReference: checkout.fulfillmentMode === 'DELIVERY' ? checkout.deliveryReference : null }; await run(() => api<ChatState>(`/admin/rag-test/conversations/${chat.id}/cart/checkout`, auth, { method: 'PUT', body: JSON.stringify(payload) }), 'No se pudieron revisar los datos'); }
  async function confirm() { if (chat) await run(() => api<ChatState>(`/admin/rag-test/conversations/${chat.id}/cart/confirm`, auth, { method: 'POST' }), 'No se pudo crear la solicitud'); }
  async function confirmButton(summaryMessageId: string) {
    if (!chat || busy) return;
    await run(() => api<ChatState>(`/admin/rag-test/conversations/${chat.id}/confirm-button`, auth,
      { method: 'POST', body: JSON.stringify({ summaryMessageId }) }), 'No se pudo confirmar el pedido');
  }
  async function uploadReceipt(file?: File) {
    const current = chatRef.current;
    if (!file || !current) return;
    if (!['image/png', 'image/jpeg', 'application/pdf'].includes(file.type) || file.size > 5 * 1024 * 1024) { setError('El comprobante debe ser PNG, JPEG o PDF de hasta 5 MB.'); return; }
    const form = new FormData(); form.append('file', file);
    await run(() => api<ChatState>(`/admin/rag-test/conversations/${current.id}/payment-receipt`, auth, { method: 'POST', body: form }), 'No se pudo subir el comprobante');
  }
  function enter(event: KeyboardEvent<HTMLTextAreaElement>) { if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) { event.preventDefault(); event.currentTarget.form?.requestSubmit(); } }
  const cart = chat?.cart; const human = chat?.controlMode === 'HUMAN';
  return <section className="rag-test-page">
    <PageHeader title="Pruebas RAG" subtitle="Canal privado · conversa, arma un pedido y comprueba cómo llega al panel. No se envían mensajes a WhatsApp ni a Meta." aside={<button className="ds-btn ds-btn--secondary" type="button" disabled={busy || restoring} onClick={() => void start()}><Icon name="plus" />Nueva conversación</button>} />
    <div className="rag-test-layout">
      <aside className="rag-test-guide"><h2>Prueba completa</h2><ul><li>Consulta el menú con RAG.</li><li>Agrega presentaciones disponibles.</li><li>Confirma retiro o entrega.</li></ul><p>Al confirmar, la solicitud aparece en <strong>Pedidos</strong> como pendiente de decisión.</p>{chat && <button type="button" className="ds-btn ds-btn--secondary" onClick={() => onOpenCrm(chat.id)}><Icon name="chat" />Abrir en CRM</button>}</aside>
      <div className="rag-test-main">
        {chat && <section className="rag-test-menu"><div><h2>Carta</h2><p>Elige una presentación disponible para agregarla al carrito.</p></div><div className="rag-test-menu__items">{chat.menu.map(dish => <article className="rag-test-dish" key={dish.id}><div><strong>{dish.name}</strong>{dish.description && <small>{dish.description}</small>}</div><div className="rag-test-dish__actions">{dish.variants.map(variant => <button type="button" key={variant.id} className="ds-btn ds-btn--secondary" disabled={busy || !variant.available || cart?.status === 'SUBMITTED'} onClick={() => void add(variant.id)}>{variant.name} · {money(variant.price)}</button>)}</div></article>)}</div></section>}
        <div className="rag-test-chat" aria-busy={busy}><div className="rag-test-chat__head"><span className="rag-test-avatar"><Icon name="chat" /></span><span><strong>Dinia · Agente de pedidos</strong><small>Canal de prueba interno</small></span></div>{human && <div className="rag-test-handoff" role="status"><Icon name="alert" />El personal está atendiendo esta conversación. Puedes seguir enviando mensajes; Dinia responderá cuando le devuelvan el control.</div>}<div className="rag-test-thread" aria-live="polite">{!chat?.messages.length && <div className="rag-test-empty"><Icon name="chat" size={28} /><p>Pregunta qué ofrece el restaurante o empieza desde la carta.</p><small>Ejemplo: “¿Qué opciones tienen con pescado?”</small></div>}{chat?.messages.map(message => <article className="rag-test-message" data-author={message.authorType} key={message.id}><small>{labels[message.authorType]} · {time(message.createdAt)}</small><p>{message.body}</p>{message.authorType === 'AGENT' && message.id === chat.confirmationMessageId && <button type="button" className="ds-btn ds-btn--primary rag-test-message__confirm" disabled={busy || human} onClick={() => void confirmButton(message.id)}>Confirmar pedido</button>}{message.authorType === 'AGENT' && message.trace && <TraceDetail trace={message.trace} />}</article>)}</div>{error && <p className="ds-inline-error" role="alert">{error}</p>}{restoreError && <button className="ds-btn ds-btn--secondary" type="button" disabled={restoring} onClick={() => { setError(''); setRetryRestore(value => value + 1); }}>Reintentar recuperación</button>}<form className="rag-test-composer" onSubmit={send}><label className="rag-test-attach" title="Adjuntar comprobante"><Icon name="plus" size={18} /><span className="ds-sr-only">Adjuntar comprobante de transferencia</span><input type="file" accept="image/png,image/jpeg,application/pdf" disabled={!chat || busy} onChange={event => { void uploadReceipt(event.target.files?.[0]); event.target.value = ''; }} /></label><label className="ds-sr-only" htmlFor="rag-test-message">Mensaje de prueba</label><textarea id="rag-test-message" value={draft} maxLength={2000} onChange={event => setDraft(event.target.value)} onKeyDown={enter} placeholder="Escribe un mensaje…" rows={1} /><button type="submit" className="ds-btn ds-btn--primary" disabled={restoring || restoreError || !draft.trim()}>{busy ? <><Icon name="arrowRight" />Enviar otro</> : <><Icon name="arrowRight" />Enviar</>}</button></form></div>
      </div>
      <aside className="rag-test-cart"><div className="rag-test-cart__head"><div><h2>Tu pedido</h2><p>{cart?.items.length ? `${cart.items.length} unidad${cart.items.length === 1 ? '' : 'es'} en el carrito` : 'Aún no agregas platos'}</p></div>{cart?.status === 'SUBMITTED' && <span className="rag-test-cart__status">Enviado</span>}</div>{!cart?.items.length && <p className="rag-test-cart__empty">Selecciona una presentación de la carta para comenzar.</p>}{cart?.items.map(item => <div className="rag-test-cart__item" key={item.id}><div><strong>{item.dish}</strong><span>{item.variant}</span>{item.options?.filter(option => option.type === 'EXTRA').map(option => <span key={`extra-${option.name}`}>Con {option.name}</span>)}{item.options?.filter(option => option.type === 'REMOVED_INGREDIENT').map(option => <span key={option.name}>Sin {option.name}</span>)}{item.options?.filter(option => option.type === 'INSTRUCTION').map(option => <span key={`instruction-${option.name}`}>Indicación: {option.name}</span>)}</div><div><b>{money(item.subtotal)}</b>{cart.status !== 'SUBMITTED' && <button type="button" className="ds-btn ds-btn--ghost" disabled={busy} onClick={() => void remove(item.id)}>Quitar</button>}</div></div>)}{cart?.items.length ? <><dl className="rag-test-totals"><div><dt>Subtotal</dt><dd>{money(cart.subtotal)}</dd></div>{cart.fulfillmentMode === 'DELIVERY' && <div><dt>Entrega</dt><dd>{money(cart.deliveryFee)}</dd></div>}<div className="rag-test-totals__total"><dt>Total</dt><dd>{money(cart.total)}</dd></div></dl>{cart.status !== 'SUBMITTED' && <form className="rag-test-checkout" onSubmit={review}><fieldset disabled={busy}><legend>Datos para la solicitud</legend><label>Nombre<input required maxLength={120} value={checkout.customerName} onChange={event => setCheckout({ ...checkout, customerName: event.target.value })} /></label><label>Teléfono<input required maxLength={40} value={checkout.customerPhone} onChange={event => setCheckout({ ...checkout, customerPhone: event.target.value })} /></label><div className="rag-test-mode"><label><input type="radio" checked={checkout.fulfillmentMode === 'PICKUP'} onChange={() => setCheckout({ ...checkout, fulfillmentMode: 'PICKUP' })} /> Retiro</label><label><input type="radio" checked={checkout.fulfillmentMode === 'DELIVERY'} onChange={() => setCheckout({ ...checkout, fulfillmentMode: 'DELIVERY' })} /> Entrega</label></div>{checkout.fulfillmentMode === 'PICKUP' ? <label>Hora acordada de retiro<input required type="datetime-local" value={checkout.pickupTime} onChange={event => setCheckout({ ...checkout, pickupTime: event.target.value })} /></label> : <><p className="op-hint">La tarifa de entrega es fija; indica la dirección para llevar el pedido.</p><label>Dirección<textarea required maxLength={400} value={checkout.deliveryAddress} onChange={event => setCheckout({ ...checkout, deliveryAddress: event.target.value })} /></label><label>Referencia (opcional)<input maxLength={300} value={checkout.deliveryReference} onChange={event => setCheckout({ ...checkout, deliveryReference: event.target.value })} /></label></>}<button className="ds-btn ds-btn--secondary" type="submit">Revisar solicitud</button></fieldset></form>}{cart.status === 'CHECKOUT' && <button type="button" className="ds-btn ds-btn--primary rag-test-confirm" disabled={busy} onClick={() => void confirm()}>Confirmar y enviar solicitud</button>}</> : null}{cart?.status === 'SUBMITTED' && <p className="rag-test-submitted" role="status">Solicitud creada. El restaurante puede atenderla desde Pedidos.</p>}</aside>
    </div>
  </section>;
}
