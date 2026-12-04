import { FormEvent, useEffect, useRef, useState } from 'react';
import { Icon } from '../../design/Icon';
import { EmptyState, PageHeader, Skeleton } from '../../design/States';
import { api, useLoad } from '../../shared/api';
import '../../design/forms.css';
import './platform.css';

type Billing = { businessId: string; businessName: string; businessActive: boolean; monthlyAmount: number; currency: string; dueDay: number; dueDate: string; status: 'PENDING' | 'OVERDUE' | 'PAID'; paidAt: string | null };
type Draft = { monthlyAmount: string; currency: string; dueDay: string };
type Notice = { tone: 'ok' | 'error'; text: string };
const currentPeriod = new Date().toISOString().slice(0, 7);
const money = (amount: number, currency: string) => { try { return new Intl.NumberFormat('es-EC', { style: 'currency', currency }).format(amount); } catch { return `${currency} ${amount.toFixed(2)}`; } };

function useDialog(open: boolean) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => { if (open) { if (!ref.current?.open) ref.current?.showModal(); } else ref.current?.close(); }, [open]);
  return ref;
}
function status(item: Billing) {
  const map = { PAID: { label: 'Pagado', icon: 'checkCircle' as const, data: 'READY' }, PENDING: { label: 'Pendiente', icon: 'clock' as const, data: 'PENDING_DECISION' }, OVERDUE: { label: 'Vencido', icon: 'alert' as const, data: 'EXPIRED' } };
  return map[item.status];
}

export function PlatformBillingPage({ auth }: { auth: string }) {
  const [period, setPeriod] = useState(currentPeriod); const billing = useLoad<Billing[]>(`/platform/billing?period=${period}`, auth);
  const [editing, setEditing] = useState<Billing>(); const [draft, setDraft] = useState<Draft>({ monthlyAmount: '', currency: 'USD', dueDay: '15' }); const [notice, setNotice] = useState<Notice>(); const [saving, setSaving] = useState(false);
  const dialog = useDialog(Boolean(editing));
  useEffect(() => { if (!notice) return; const timer = setTimeout(() => setNotice(undefined), 6000); return () => clearTimeout(timer); }, [notice]);
  function configure(item: Billing) { setEditing(item); setDraft({ monthlyAmount: String(item.monthlyAmount), currency: item.currency, dueDay: String(item.dueDay) }); }
  async function saveConfig(event: FormEvent) {
    event.preventDefault(); if (!editing) return; setSaving(true);
    try { await api(`/platform/businesses/${editing.businessId}/billing`, auth, { method: 'PUT', body: JSON.stringify({ monthlyAmount: Number(draft.monthlyAmount), currency: draft.currency, dueDay: Number(draft.dueDay) }) }); await billing.reload(); setEditing(undefined); setNotice({ tone: 'ok', text: 'Configuración mensual actualizada.' }); }
    catch (caught) { setNotice({ tone: 'error', text: caught instanceof Error ? caught.message : 'No se pudo actualizar la configuración.' }); }
    finally { setSaving(false); }
  }
  async function markPaid(item: Billing) {
    setSaving(true);
    try { await api(`/platform/billing/${item.businessId}/payments`, auth, { method: 'POST', body: JSON.stringify({ period }) }); await billing.reload(); setNotice({ tone: 'ok', text: `Pago de ${item.businessName} registrado.` }); }
    catch (caught) { setNotice({ tone: 'error', text: caught instanceof Error ? caught.message : 'No se pudo registrar el pago.' }); }
    finally { setSaving(false); }
  }
  return <section className="platform-page">
    <PageHeader title="Pagos mensuales" subtitle="Control manual de la suscripción de cada negocio. No procesa tarjetas ni transferencias." aside={<label className="platform-period">Período<input type="month" value={period} onChange={event => setPeriod(event.target.value || currentPeriod)} /></label>} />
    {notice && <p className="orders-notice platform-notice" data-tone={notice.tone} role={notice.tone === 'error' ? 'alert' : 'status'}><Icon name={notice.tone === 'ok' ? 'checkCircle' : 'alert'} size={18} />{notice.text}</p>}
    {billing.error ? <EmptyState illustration="error" title="No pudimos cargar los pagos" description={billing.error} action={<button type="button" className="ds-btn ds-btn--primary" onClick={() => void billing.reload()}><Icon name="refresh" />Reintentar</button>} />
      : !billing.data ? <div className="platform-loading">{[0, 1, 2].map(item => <Skeleton key={item} height={76} radius="var(--radius-md)" />)}</div>
        : <section className="platform-panel"><div className="ds-table-wrap"><table className="ds-table"><thead><tr><th scope="col">Negocio</th><th scope="col">Tarifa mensual</th><th scope="col">Vence</th><th scope="col">Estado</th><th scope="col"><span className="ds-sr-only">Acciones</span></th></tr></thead><tbody>
          {billing.data.map(item => { const state = status(item); return <tr key={item.businessId}><td><b>{item.businessName}</b><span className="platform-status">{item.businessActive ? 'Negocio activo' : 'Negocio inactivo'}</span></td><td><b className="ds-num">{money(item.monthlyAmount, item.currency)}</b><span>día {item.dueDay} · {item.currency}</span></td><td>{new Intl.DateTimeFormat('es-EC', { dateStyle: 'medium', timeZone: 'UTC' }).format(new Date(`${item.dueDate}T00:00:00Z`))}{item.paidAt && <span>Pagado {new Intl.DateTimeFormat('es-EC', { dateStyle: 'short', timeZone: 'UTC' }).format(new Date(item.paidAt))}</span>}</td><td><span className="ds-badge" data-status={state.data}><Icon name={state.icon} size={14} />{state.label}</span></td><td className="platform-actions"><button type="button" className="ds-btn ds-btn--secondary" disabled={saving} onClick={() => configure(item)}><Icon name="settings" />Configurar</button>{item.status !== 'PAID' && <button type="button" className="ds-btn ds-btn--primary" disabled={saving || item.monthlyAmount <= 0} title={item.monthlyAmount <= 0 ? 'Configura una tarifa antes de registrar el pago' : undefined} onClick={() => void markPaid(item)}><Icon name="check" />Registrar pago</button>}</td></tr>; })}
        </tbody></table></div></section>}
    <dialog ref={dialog} className="ds-modal ds-form-dialog platform-dialog" aria-labelledby="platform-billing-title" onCancel={event => { event.preventDefault(); if (!saving) setEditing(undefined); }}>
      {editing && <><div className="dialog-header"><h2 id="platform-billing-title">Configurar suscripción</h2><button type="button" className="ds-btn ds-btn--ghost" disabled={saving} onClick={() => setEditing(undefined)}>Cancelar</button></div><form className="menu-form platform-form" onSubmit={event => void saveConfig(event)}>
        <p>Los cambios aplican al monto esperado del período seleccionado y a los períodos sin pago registrado.</p>
        <label>Monto mensual<input type="number" min="0" max="9999999999.99" step="0.01" value={draft.monthlyAmount} onChange={event => setDraft(current => ({ ...current, monthlyAmount: event.target.value }))} required autoFocus /></label>
        <label>Moneda (ISO)<input value={draft.currency} onChange={event => setDraft(current => ({ ...current, currency: event.target.value.toUpperCase() }))} pattern="[A-Z]{3}" minLength={3} maxLength={3} required /></label>
        <label>Día de vencimiento<input type="number" min="1" max="31" value={draft.dueDay} onChange={event => setDraft(current => ({ ...current, dueDay: event.target.value }))} required /></label>
        <button type="submit" className="ds-btn ds-btn--primary" disabled={saving}>{saving ? 'Guardando…' : 'Guardar configuración'}</button>
      </form></>}
    </dialog>
  </section>;
}
