import { FormEvent, useEffect, useRef, useState } from 'react';
import { Icon } from '../../design/Icon';
import { EmptyState, PageHeader, Skeleton } from '../../design/States';
import { api, useLoad } from '../../shared/api';
import '../../design/forms.css';
import './businesses.css';

type Business = { id: string; name: string; address: string | null; contact: string | null; timezone: string; active: boolean; userCount: number; createdAt: string };
type Notice = { tone: 'ok' | 'error'; text: string };
type Draft = { name: string; address: string; contact: string; adminName: string; adminEmail: string; adminPassword: string };
const emptyDraft: Draft = { name: '', address: '', contact: '', adminName: '', adminEmail: '', adminPassword: '' };

function useDialog(open: boolean) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => { if (open) { if (!ref.current?.open) ref.current?.showModal(); } else ref.current?.close(); }, [open]);
  return ref;
}

export function BusinessesPage({ auth }: { auth: string }) {
  const businesses = useLoad<Business[]>('/platform/businesses', auth);
  const [notice, setNotice] = useState<Notice>(); const [draft, setDraft] = useState<Draft>(emptyDraft); const [creating, setCreating] = useState(false); const [saving, setSaving] = useState(false); const [changing, setChanging] = useState<Business>();
  const createDialog = useDialog(creating); const changeDialog = useDialog(Boolean(changing));
  useEffect(() => { if (!notice) return; const timer = setTimeout(() => setNotice(undefined), 6000); return () => clearTimeout(timer); }, [notice]);
  const update = (field: keyof Draft, value: string) => setDraft(current => ({ ...current, [field]: value }));

  async function create(event: FormEvent) {
    event.preventDefault(); if (!draft.name.trim() || !draft.adminName.trim() || !draft.adminEmail.trim() || draft.adminPassword.length < 8) return;
    setSaving(true);
    try {
      await api<Business>('/platform/businesses', auth, { method: 'POST', headers: { 'Idempotency-Key': crypto.randomUUID() }, body: JSON.stringify(draft) });
      await businesses.reload(); setCreating(false); setDraft(emptyDraft); setNotice({ tone: 'ok', text: 'Negocio creado con su primer usuario de administración.' });
    } catch (caught) { setNotice({ tone: 'error', text: caught instanceof Error ? caught.message : 'No se pudo crear el negocio.' }); }
    finally { setSaving(false); }
  }
  async function changeActive() {
    if (!changing) return; setSaving(true);
    try {
      const next = await api<Business>(`/platform/businesses/${changing.id}/active`, auth, { method: 'PUT', body: JSON.stringify({ active: !changing.active }) });
      await businesses.reload(); setChanging(undefined); setNotice({ tone: 'ok', text: next.active ? 'Negocio activado.' : 'Negocio desactivado; su equipo ya no puede iniciar sesión.' });
    } catch (caught) { setNotice({ tone: 'error', text: caught instanceof Error ? caught.message : 'No se pudo cambiar el estado.' }); }
    finally { setSaving(false); }
  }

  return <section className="pb">
    <PageHeader title="Negocios" subtitle="Crea y administra los restaurantes de la plataforma." aside={<button type="button" className="ds-btn ds-btn--primary" onClick={() => setCreating(true)}><Icon name="plus" />Crear negocio</button>} />
    {notice && <p className="orders-notice pb-notice" data-tone={notice.tone} role={notice.tone === 'error' ? 'alert' : 'status'}><Icon name={notice.tone === 'ok' ? 'checkCircle' : 'alert'} size={18} />{notice.text}</p>}
    {businesses.error ? <EmptyState illustration="error" title="No pudimos cargar los negocios" description={businesses.error} action={<button type="button" className="ds-btn ds-btn--primary" onClick={() => void businesses.reload()}><Icon name="refresh" />Reintentar</button>} />
      : !businesses.data ? <div className="pb-loading">{[0, 1, 2].map(item => <Skeleton key={item} height={68} radius="var(--radius-md)" />)}</div>
        : businesses.data.length === 0 ? <EmptyState illustration="empty" title="Aún no hay negocios" description="Crea el primero para iniciar su configuración." action={<button type="button" className="ds-btn ds-btn--primary" onClick={() => setCreating(true)}><Icon name="plus" />Crear negocio</button>} />
          : <div className="ds-table-wrap"><table className="ds-table pb-table"><thead><tr><th scope="col">Negocio</th><th scope="col">Contacto</th><th scope="col">Equipo</th><th scope="col">Estado</th><th scope="col"><span className="ds-sr-only">Acciones</span></th></tr></thead><tbody>
            {businesses.data.map(business => <tr key={business.id}><td><b>{business.name}</b><span>{business.address || 'Sin ubicación'} · {business.timezone}</span></td><td>{business.contact || 'Sin contacto'}</td><td className="is-num">{business.userCount}</td><td>{business.active ? <span className="ds-badge" data-status="READY"><Icon name="checkCircle" size={14} />Activo</span> : <span className="ds-badge" data-status="EXPIRED"><Icon name="minusCircle" size={14} />Inactivo</span>}</td><td className="pb-actions"><button type="button" className="ds-btn ds-btn--secondary" onClick={() => setChanging(business)}>{business.active ? <><Icon name="pause" />Desactivar</> : <><Icon name="play" />Activar</>}</button></td></tr>)}
          </tbody></table></div>}

    <dialog ref={createDialog} className="ds-modal ds-form-dialog pb-dialog" aria-labelledby="pb-create-title" onCancel={event => { event.preventDefault(); if (!saving) setCreating(false); }}>
      {creating && <><div className="dialog-header"><h2 id="pb-create-title">Crear negocio</h2><button type="button" className="ds-btn ds-btn--ghost" disabled={saving} onClick={() => setCreating(false)}>Cancelar</button></div><form className="menu-form pb-form" onSubmit={event => void create(event)}>
        <p className="pb-form__intro">Se crea el negocio, su configuración operativa inicial y su primer usuario ADMIN.</p>
        <label>Nombre del negocio<input value={draft.name} onChange={event => update('name', event.target.value)} maxLength={120} autoFocus required /></label>
        <label>Ubicación o dirección<input value={draft.address} onChange={event => update('address', event.target.value)} maxLength={300} /></label>
        <label>Contacto<input value={draft.contact} onChange={event => update('contact', event.target.value)} maxLength={120} placeholder="Teléfono, WhatsApp o correo" /></label>
        <fieldset><legend>Primer administrador</legend><label>Nombre<input value={draft.adminName} onChange={event => update('adminName', event.target.value)} maxLength={120} required /></label><label>Correo<input type="email" value={draft.adminEmail} onChange={event => update('adminEmail', event.target.value)} maxLength={180} autoComplete="email" required /></label><label>Contraseña<input type="password" value={draft.adminPassword} onChange={event => update('adminPassword', event.target.value)} minLength={8} maxLength={72} autoComplete="new-password" required /></label></fieldset>
        <button type="submit" className="ds-btn ds-btn--primary" disabled={saving}>{saving ? 'Creando…' : 'Crear negocio'}</button>
      </form></>}
    </dialog>
    <dialog ref={changeDialog} className="ds-modal" aria-labelledby="pb-state-title" onCancel={event => { event.preventDefault(); if (!saving) setChanging(undefined); }}>
      {changing && <><div className="ds-modal__body"><h2 id="pb-state-title" style={{ fontSize: 'var(--text-xl)' }}>{changing.active ? `¿Desactivar «${changing.name}»?` : `¿Activar «${changing.name}»?`}</h2><p className="ds-muted" style={{ margin: 0 }}>{changing.active ? 'El equipo de este negocio no podrá iniciar sesión, pero sus datos y auditoría se conservarán.' : 'El equipo podrá volver a iniciar sesión con sus mismas credenciales.'}</p></div><div className="ds-modal__actions"><button type="button" className="ds-btn ds-btn--secondary" disabled={saving} onClick={() => setChanging(undefined)}>Volver</button><button type="button" className={`ds-btn ${changing.active ? 'ds-btn--danger' : 'ds-btn--primary'}`} disabled={saving} onClick={() => void changeActive()}>{saving ? 'Guardando…' : changing.active ? 'Desactivar negocio' : 'Activar negocio'}</button></div></>}
    </dialog>
  </section>;
}
