import { FormEvent, useEffect, useRef, useState } from 'react';
import { Icon } from '../../design/Icon';
import { EmptyState, PageHeader, Skeleton } from '../../design/States';
import { api, useLoad } from '../../shared/api';
import '../../design/forms.css';
import './users.css';

type StaffUser = { id: string; name: string; email: string; role: 'ADMIN' | 'CAJA' | 'COCINA'; active: boolean; createdAt: string };
type Draft = { name: string; email: string; role: StaffUser['role']; password: string };
type Notice = { tone: 'ok' | 'error'; text: string };
const blank: Draft = { name: '', email: '', role: 'CAJA', password: '' };
const roleText: Record<StaffUser['role'], string> = { ADMIN: 'Administración', CAJA: 'Caja', COCINA: 'Cocina' };

function useDialog(open: boolean) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => { if (open) { if (!ref.current?.open) ref.current?.showModal(); } else ref.current?.close(); }, [open]);
  return ref;
}

export function UsersPage({ auth }: { auth: string }) {
  const users = useLoad<StaffUser[]>('/admin/users', auth);
  const [notice, setNotice] = useState<Notice>(); const [creating, setCreating] = useState(false); const [editing, setEditing] = useState<StaffUser>(); const [changing, setChanging] = useState<StaffUser>(); const [draft, setDraft] = useState<Draft>(blank); const [saving, setSaving] = useState(false);
  const formDialog = useDialog(creating || Boolean(editing)); const stateDialog = useDialog(Boolean(changing));
  useEffect(() => { if (!notice) return; const timer = setTimeout(() => setNotice(undefined), 6000); return () => clearTimeout(timer); }, [notice]);
  const set = (field: keyof Draft, value: string) => setDraft(current => ({ ...current, [field]: value }));
  function openCreate() { setDraft(blank); setCreating(true); }
  function openEdit(user: StaffUser) { setDraft({ name: user.name, email: user.email, role: user.role, password: '' }); setEditing(user); }
  function closeForm() { if (saving) return; setCreating(false); setEditing(undefined); setDraft(blank); }

  async function save(event: FormEvent) {
    event.preventDefault(); if (!draft.name.trim() || !draft.email.trim() || (creating && draft.password.length < 8)) return;
    setSaving(true);
    try {
      if (creating) await api<StaffUser>('/admin/users', auth, { method: 'POST', headers: { 'Idempotency-Key': crypto.randomUUID() }, body: JSON.stringify(draft) });
      else if (editing) await api<StaffUser>(`/admin/users/${editing.id}`, auth, { method: 'PUT', headers: { 'Idempotency-Key': crypto.randomUUID() }, body: JSON.stringify(draft) });
      await users.reload(); closeForm(); setNotice({ tone: 'ok', text: creating ? 'Usuario creado y listo para iniciar sesión.' : 'Datos del usuario actualizados.' });
    } catch (caught) { setNotice({ tone: 'error', text: caught instanceof Error ? caught.message : 'No se pudo guardar el usuario.' }); }
    finally { setSaving(false); }
  }
  async function changeActive() {
    if (!changing) return; setSaving(true);
    try {
      const result = await api<StaffUser>(`/admin/users/${changing.id}/active`, auth, { method: 'PUT', headers: { 'Idempotency-Key': crypto.randomUUID() }, body: JSON.stringify({ active: !changing.active }) });
      await users.reload(); setChanging(undefined); setNotice({ tone: 'ok', text: result.active ? 'Usuario activado.' : 'Usuario desactivado; ya no podrá iniciar sesión.' });
    } catch (caught) { setNotice({ tone: 'error', text: caught instanceof Error ? caught.message : 'No se pudo cambiar el estado.' }); }
    finally { setSaving(false); }
  }

  return <section className="users">
    <PageHeader title="Usuarios" subtitle="Administra quién puede acceder a este negocio y con qué rol." aside={<button type="button" className="ds-btn ds-btn--primary" onClick={openCreate}><Icon name="plus" />Crear usuario</button>} />
    {notice && <p className="orders-notice users-notice" data-tone={notice.tone} role={notice.tone === 'error' ? 'alert' : 'status'}><Icon name={notice.tone === 'ok' ? 'checkCircle' : 'alert'} size={18} />{notice.text}</p>}
    {users.error ? <EmptyState illustration="error" title="No pudimos cargar el equipo" description={users.error} action={<button type="button" className="ds-btn ds-btn--primary" onClick={() => void users.reload()}><Icon name="refresh" />Reintentar</button>} />
      : !users.data ? <div className="users-loading">{[0, 1, 2].map(item => <Skeleton key={item} height={70} radius="var(--radius-md)" />)}</div>
        : users.data.length === 0 ? <EmptyState illustration="empty" title="Todavía no hay usuarios" description="Crea una cuenta para que una persona pueda acceder al negocio." action={<button type="button" className="ds-btn ds-btn--primary" onClick={openCreate}><Icon name="plus" />Crear usuario</button>} />
          : <div className="ds-table-wrap"><table className="ds-table users-table"><thead><tr><th scope="col">Persona</th><th scope="col">Rol</th><th scope="col">Estado</th><th scope="col"><span className="ds-sr-only">Acciones</span></th></tr></thead><tbody>
            {users.data.map(user => <tr key={user.id}><td><b>{user.name}</b><span>{user.email}</span></td><td>{roleText[user.role]}</td><td>{user.active ? <span className="ds-badge" data-status="READY"><Icon name="checkCircle" size={14} />Activo</span> : <span className="ds-badge" data-status="EXPIRED"><Icon name="minusCircle" size={14} />Inactivo</span>}</td><td className="users-actions"><button type="button" className="ds-icon-btn" aria-label={`Editar ${user.name}`} title="Editar usuario" onClick={() => openEdit(user)}><Icon name="edit" /></button><button type="button" className={`ds-icon-btn ${user.active ? 'ds-icon-btn--danger' : ''}`} aria-label={user.active ? `Desactivar ${user.name}` : `Activar ${user.name}`} title={user.active ? 'Desactivar usuario' : 'Activar usuario'} onClick={() => setChanging(user)}><Icon name={user.active ? 'pause' : 'play'} /></button></td></tr>)}
          </tbody></table></div>}

    <dialog ref={formDialog} className="ds-modal ds-form-dialog users-dialog" aria-labelledby="users-form-title" onCancel={event => { event.preventDefault(); closeForm(); }}>
      {(creating || editing) && <><div className="dialog-header"><h2 id="users-form-title">{creating ? 'Crear usuario' : 'Editar usuario'}</h2><button type="button" className="ds-btn ds-btn--ghost" disabled={saving} onClick={closeForm}>Cancelar</button></div><form className="menu-form users-form" onSubmit={event => void save(event)}>
        <label>Nombre<input value={draft.name} onChange={event => set('name', event.target.value)} maxLength={120} autoFocus required /></label>
        <label>Correo<input type="email" value={draft.email} onChange={event => set('email', event.target.value)} maxLength={180} autoComplete="email" required /></label>
        <label>Rol<select value={draft.role} onChange={event => set('role', event.target.value)}><option value="ADMIN">Administración</option><option value="CAJA">Caja</option><option value="COCINA">Cocina</option></select><span>Determina las secciones y acciones que verá en el panel.</span></label>
        <label>Contraseña<input type="password" value={draft.password} onChange={event => set('password', event.target.value)} minLength={creating ? 8 : undefined} maxLength={72} autoComplete="new-password" required={creating} /><span>{creating ? 'Mínimo 8 caracteres.' : 'Déjala vacía para conservar la contraseña actual.'}</span></label>
        <button type="submit" className="ds-btn ds-btn--primary" disabled={saving}>{saving ? 'Guardando…' : creating ? 'Crear usuario' : 'Guardar cambios'}</button>
      </form></>}
    </dialog>
    <dialog ref={stateDialog} className="ds-modal" aria-labelledby="users-state-title" onCancel={event => { event.preventDefault(); if (!saving) setChanging(undefined); }}>
      {changing && <><div className="ds-modal__body"><h2 id="users-state-title">{changing.active ? `¿Desactivar a ${changing.name}?` : `¿Activar a ${changing.name}?`}</h2><p className="ds-muted">{changing.active ? 'Esta persona dejará de poder iniciar sesión, pero su historial se conserva.' : 'Esta persona podrá volver a iniciar sesión con sus mismas credenciales.'}</p></div><div className="ds-modal__actions"><button type="button" className="ds-btn ds-btn--secondary" disabled={saving} onClick={() => setChanging(undefined)}>Volver</button><button type="button" className={`ds-btn ${changing.active ? 'ds-btn--danger' : 'ds-btn--primary'}`} disabled={saving} onClick={() => void changeActive()}>{saving ? 'Guardando…' : changing.active ? 'Desactivar usuario' : 'Activar usuario'}</button></div></>}
    </dialog>
  </section>;
}
