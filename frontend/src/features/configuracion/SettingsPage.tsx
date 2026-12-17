import { CSSProperties, FormEvent, ReactNode, Suspense, lazy, useEffect, useRef, useState } from 'react';
import { Icon, IconName } from '../../design/Icon';
import { PageHeader, Skeleton } from '../../design/States';
import { api, useLoad } from '../../shared/api';
import { Branding, ContrastCheck } from '../../shared/branding';
import { ThemePreference, useTheme } from '../../shared/theme';
import '../../design/forms.css';
import { editAddress, locationDraft, requestStreet, resolveStreet, selectPoint } from './businessLocation';
import './settings.css';

const DeliveryOriginMap = lazy(() => import('./DeliveryOriginMap').then(module => ({ default: module.DeliveryOriginMap })));

const HEX = /^#[0-9A-Fa-f]{6}$/;
const LOGO_TYPES = ['image/png', 'image/jpeg', 'image/webp'];
type Tab = 'business' | 'brand' | 'transfer' | 'appearance';
type Notice = { tone: 'ok' | 'error'; text: string };
type BusinessProfile = { name: string; address: string | null; contact: string | null; deliveryLatitude: number | null; deliveryLongitude: number | null };
type TransferDraft = { bankId: string; accountType: 'AHORROS' | 'CORRIENTE'; accountNumber: string; holderName: string; holderDocument: string; contactEmail: string };
type TransferAccount = TransferDraft & { id: string; bankName: string };
type CatalogBank = { id: string; name: string; active: boolean };
const emptyTransfer: TransferDraft = { bankId: '', accountType: 'AHORROS', accountNumber: '', holderName: '', holderDocument: '', contactEmail: '' };

/** Fila de ajustes: título y explicación a la izquierda, control a la derecha (referencia marca-01). */
function Row({ title, hint, children, id }: { title: string; hint: string; children: ReactNode; id?: string }) {
  return <div className="st-row"><div className="st-row__label"><h3 id={id}>{title}</h3><p>{hint}</p></div><div className="st-row__control">{children}</div></div>;
}

/** Resultado de contraste calculado por el backend (`contrast[]`); el panel no lo recalcula. */
function ContrastResult({ check, pending }: { check?: ContrastCheck; pending: boolean }) {
  if (pending) return <p className="st-contrast" data-state="pending"><Icon name="clock" size={16} />Guarda para que el sistema verifique el contraste.</p>;
  if (!check) return null;
  const ratio = Number(check.ratio).toLocaleString('es-EC', { maximumFractionDigits: 2 });
  return <p className="st-contrast" data-state={check.passesAA ? 'ok' : 'warn'}>
    <Icon name={check.passesAA ? 'checkCircle' : 'alert'} size={16} />
    <span><b>{check.passesAA ? 'Cumple AA' : 'Contraste insuficiente'} · {ratio}:1</b><small>{check.usage}</small></span>
  </p>;
}

function ColorControl({ id, label, value, onChange }: { id: string; label: string; value: string; onChange: (value: string) => void }) {
  const valid = HEX.test(value);
  return <div className="st-color">
    <label className="st-color__swatch" style={{ background: valid ? value : 'transparent' }}>
      <span className="ds-sr-only">{label}: selector de color</span>
      <input type="color" value={valid ? value : '#000000'} onChange={event => onChange(event.target.value.toUpperCase())} />
    </label>
    <label className="st-color__hex"><span className="ds-sr-only">{label}: código hexadecimal</span>
      <span aria-hidden="true">#</span><input id={id} className="ds-input" value={value.replace('#', '')} maxLength={6} spellCheck={false} aria-invalid={!valid}
        onChange={event => onChange(`#${event.target.value.replace(/[^0-9a-fA-F]/g, '').toUpperCase()}`)} /></label>
    {!valid && <span className="ds-field__error"><Icon name="alert" size={14} />Usa 6 dígitos hexadecimales.</span>}
  </div>;
}

/** Vista previa en miniatura del panel con los colores elegidos (aún sin guardar). */
/** `fallback`: el backend marcó el principal guardado sin AA contra blanco; las acciones usan el color por defecto, como en el panel. */
function Preview({ primary, secondary, logoUrl, fallback }: { primary: string; secondary: string; logoUrl: string; fallback: boolean }) {
  return <div className="st-preview" aria-hidden="true" style={{ '--p': primary, '--s': secondary, '--action': fallback ? '#0a3165' : primary } as CSSProperties}>
    <div className="st-preview__side"><span className="st-preview__logo">{logoUrl ? <img src={logoUrl} alt="" /> : 'R'}</span><span className="st-preview__item is-active" /><span className="st-preview__item" /><span className="st-preview__item" /></div>
    <div className="st-preview__main"><span className="st-preview__title" /><span className="st-preview__line" /><div className="st-preview__row"><span className="st-preview__btn">Aceptar</span><span className="st-preview__link">Ver detalle</span></div>
      <div className="st-preview__bars"><span style={{ height: '40%' }} /><span style={{ height: '70%' }} /><span style={{ height: '55%' }} /><span style={{ height: '90%' }} /></div></div>
  </div>;
}

function BusinessTab({ auth, say }: { auth: string; say: (notice: Notice) => void }) {
  const [saved, setSaved] = useState<BusinessProfile>();
  const [name, setName] = useState('');
  const [contact, setContact] = useState('');
  const [saving, setSaving] = useState(false);
  const [mapVersion, setMapVersion] = useState(0);
  const [location, setLocation] = useState(() => locationDraft({ address: null, deliveryLatitude: null, deliveryLongitude: null }));
  const { latitude, longitude, address, pending } = location;

  function restore(profile: BusinessProfile) {
    setName(profile.name);
    setContact(profile.contact ?? '');
    setLocation(locationDraft(profile));
  }

  useEffect(() => {
    if (pending) return requestStreet(auth, pending, street => setLocation(current => resolveStreet(current, pending, street)));
  }, [auth, pending]);
  useEffect(() => {
    let active = true;
    void api<BusinessProfile>('/admin/business-profile', auth).then(profile => {
      if (!active) return;
      setSaved(profile); restore(profile);
    }).catch(caught => { if (active) say({ tone: 'error', text: caught instanceof Error ? caught.message : 'No se pudo cargar la información del negocio.' }); });
    return () => { active = false; };
  }, [auth, say]);
  if (!saved) return <div className="st-loading"><Skeleton height={64} radius="var(--radius-md)" /><Skeleton height={64} radius="var(--radius-md)" /><Skeleton height={64} radius="var(--radius-md)" /></div>;

  const dirty = name !== saved.name || address !== (saved.address ?? '') || contact !== (saved.contact ?? '')
    || (latitude === '' ? null : Number(latitude)) !== saved.deliveryLatitude
    || (longitude === '' ? null : Number(longitude)) !== saved.deliveryLongitude;
  const valid = Boolean(name.trim()) && ((latitude === '' && longitude === '') || (latitude !== '' && longitude !== '' && Number(latitude) >= -90 && Number(latitude) <= 90 && Number(longitude) >= -180 && Number(longitude) <= 180));
  async function save(event: FormEvent) {
    event.preventDefault(); if (!valid || pending || saving || !dirty) return;
    setSaving(true);
    try {
      const updated = await api<BusinessProfile>('/admin/business-profile', auth, { method: 'PUT', body: JSON.stringify({ name, address, contact, deliveryLatitude: latitude === '' ? null : Number(latitude), deliveryLongitude: longitude === '' ? null : Number(longitude), clearDeliveryOrigin: latitude === '' && saved?.deliveryLatitude != null }) });
      setSaved(updated); restore(updated); say({ tone: 'ok', text: 'Información del negocio guardada.' });
    } catch (caught) { say({ tone: 'error', text: caught instanceof Error ? caught.message : 'No se pudo guardar la información del negocio.' }); }
    finally { setSaving(false); }
  }
  return <form className="st-section" onSubmit={event => void save(event)} aria-labelledby="st-business">
    <h2 id="st-business" className="ds-eyebrow">Información del negocio</h2>
    <Row title="Nombre del negocio" hint="Es el nombre que identifica a tu restaurante dentro del panel." id="st-business-name">
      <label className="ds-field" htmlFor="business-name"><span className="ds-sr-only">Nombre del negocio</span><input id="business-name" className="ds-input" value={name} maxLength={120} autoComplete="organization" disabled={saving} aria-invalid={!valid} onChange={event => setName(event.target.value)} /></label>
      {!valid && <p className="ds-field__error"><Icon name="alert" size={16} />Escribe el nombre del negocio.</p>}
    </Row>
    <Row title="Contacto" hint="Teléfono, WhatsApp o correo principal del negocio.">
      <label className="ds-field" htmlFor="business-contact"><span className="ds-sr-only">Contacto</span><input id="business-contact" className="ds-input" value={contact} maxLength={120} autoComplete="tel" disabled={saving} onChange={event => setContact(event.target.value)} /></label>
    </Row>
    <div className="st-row" role="group" aria-labelledby="st-location">
      <div className="st-row__label st-location">
        <h3 id="st-location">Ubicación</h3>
        <p id="st-map-instructions">Marca el local en el mapa o arrastra el marcador. Puedes corregir la dirección que Dinia dará a los clientes para retirar sus pedidos.</p>
        <label className="ds-field" htmlFor="business-address">Dirección del local
          <input id="business-address" className="ds-input" value={address} maxLength={300}
            placeholder="Calle, número y ciudad" autoComplete="street-address" disabled={saving}
            aria-describedby="st-address-status" onChange={event => setLocation(editAddress(location, event.target.value))} />
        </label>
        <div id="st-address-status" role="status">
          {pending ? 'Buscando la calle…' : location.suggestion ? <>Dirección sugerida<br /><strong>{location.suggestion}</strong></> : location.notice}
        </div>
        {location.suggestion ? <button type="button" className="ds-btn ds-btn--secondary" disabled={saving}
          onClick={() => setLocation(editAddress(location, location.suggestion ?? address))}>Usar dirección sugerida</button>
          : latitude && !pending && <button type="button" className="ds-btn ds-btn--secondary" disabled={saving}
            onClick={() => setLocation(selectPoint(location, latitude, longitude))}>Buscar dirección del punto</button>}
        <p>Al elegir un punto se consulta su dirección en <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener noreferrer">OpenStreetMap</a>. Usa «Ubicación actual» solo si estás en el local.</p>
      </div>
      <div className="st-row__control">
        <Suspense fallback={<Skeleton height={320} radius="var(--radius-lg)" />}>
          <DeliveryOriginMap key={mapVersion} latitude={latitude} longitude={longitude} disabled={saving}
            onChange={(lat, lon) => setLocation(current => selectPoint(current, lat, lon))}
            onClear={() => setLocation(current => selectPoint(current, '', ''))} />
        </Suspense>
      </div>
    </div>
    <div className="st-actions">
      <button type="button" className="ds-btn ds-btn--secondary" disabled={(!dirty && !pending) || saving}
        onClick={() => { restore(saved); setMapVersion(version => version + 1); }}>Descartar cambios</button>
      <button type="submit" className="ds-btn ds-btn--primary" disabled={!dirty || !valid || saving || !!pending}>{saving ? 'Guardando…' : 'Guardar información'}</button>
    </div>
  </form>;
}

function BrandTab({ auth, branding, logoUrl, onChanged, say }: { auth: string; branding?: Branding; logoUrl: string; onChanged: () => Promise<void>; say: (notice: Notice) => void }) {
  const [primary, setPrimary] = useState(''); const [secondary, setSecondary] = useState(''); const [saving, setSaving] = useState(false); const [removing, setRemoving] = useState(false);
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => { if (branding) { setPrimary(branding.primaryColor); setSecondary(branding.secondaryColor); } }, [branding]);
  useEffect(() => { if (removing) { if (!dialog.current?.open) dialog.current?.showModal(); } else dialog.current?.close(); }, [removing]);
  if (!branding) return <div className="st-loading"><Skeleton height={64} radius="var(--radius-md)" /><Skeleton height={64} radius="var(--radius-md)" /><Skeleton height={140} radius="var(--radius-lg)" /></div>;

  const primaryDirty = primary.toUpperCase() !== branding.primaryColor.toUpperCase(); const secondaryDirty = secondary.toUpperCase() !== branding.secondaryColor.toUpperCase();
  const dirty = primaryDirty || secondaryDirty; const valid = HEX.test(primary) && HEX.test(secondary);
  const checkFor = (color: string) => branding.contrast.find(check => check.color.toUpperCase() === color.toUpperCase());

  async function run(action: () => Promise<unknown>, success: string) {
    setSaving(true);
    try { await action(); await onChanged(); say({ tone: 'ok', text: success }); return true; }
    catch (caught) { say({ tone: 'error', text: caught instanceof Error ? caught.message : 'No se pudo guardar la marca.' }); return false; }
    finally { setSaving(false); }
  }
  function save(event: FormEvent) {
    event.preventDefault(); if (!valid) return;
    void run(() => api('/admin/branding', auth, { method: 'PUT', body: JSON.stringify({ primaryColor: primary, secondaryColor: secondary }) }), 'Colores guardados y aplicados al panel. El contraste se volvió a calcular.');
  }
  function upload(file?: File) {
    if (!file) return;
    if (!LOGO_TYPES.includes(file.type) || file.size > 2 * 1024 * 1024) { say({ tone: 'error', text: 'El logo debe ser PNG, JPEG o WebP y pesar como máximo 2 MB.' }); return; }
    const form = new FormData(); form.append('file', file);
    void run(() => api('/admin/branding/logo', auth, { method: 'POST', body: form }), 'Logo actualizado.');
  }

  return <>
    <form className="st-section" onSubmit={save} aria-labelledby="st-colors">
      <h2 id="st-colors" className="ds-eyebrow">Colores</h2>
      <Row title="Color principal" hint="Botones principales, elemento activo del menú y acentos de marca." id="st-primary">
        <ColorControl id="brand-primary" label="Color principal" value={primary} onChange={setPrimary} />
        <ContrastResult check={checkFor(branding.primaryColor)} pending={primaryDirty} />
      </Row>
      <Row title="Color secundario" hint="Acciones secundarias, enlaces y acentos." id="st-secondary">
        <ColorControl id="brand-secondary" label="Color secundario" value={secondary} onChange={setSecondary} />
        <ContrastResult check={checkFor(branding.secondaryColor)} pending={secondaryDirty} />
      </Row>
      <Row title="Vista previa" hint="Así se verá el panel con los colores elegidos. Si el principal no tiene contraste suficiente con el texto blanco, los botones usarán el color por defecto.">
        <Preview primary={HEX.test(primary) ? primary : branding.primaryColor} secondary={HEX.test(secondary) ? secondary : branding.secondaryColor} logoUrl={logoUrl} fallback={!primaryDirty && checkFor(branding.primaryColor)?.passesAA === false} />
      </Row>
      {branding.contrast.some(check => !check.passesAA) && !dirty && <p className="st-warning"><Icon name="alert" size={18} />Algún color guardado no alcanza 4,5:1 contra el texto blanco. Puedes mantenerlo, pero se recomienda un tono más oscuro.</p>}
      <div className="st-actions">
        <button type="button" className="ds-btn ds-btn--secondary" disabled={!dirty || saving} onClick={() => { setPrimary(branding.primaryColor); setSecondary(branding.secondaryColor); }}>Descartar cambios</button>
        <button type="submit" className="ds-btn ds-btn--primary" disabled={!dirty || !valid || saving}>{saving ? 'Guardando…' : 'Guardar colores'}</button>
      </div>
    </form>

    <section className="st-section" aria-labelledby="st-logo">
      <h2 id="st-logo" className="ds-eyebrow">Logo</h2>
      <Row title="Logo o foto del local" hint="Aparece en el menú lateral y en la barra superior del móvil. PNG, JPEG o WebP de hasta 2 MB; el servidor valida el contenido real del archivo y lo guarda como WebP.">
        <div className="st-logo">
          <span className="st-logo__preview">{logoUrl ? <img src={logoUrl} alt="Logo actual del restaurante" /> : <span className="st-logo__empty"><Icon name="image" size={28} />Sin logo</span>}</span>
          <div className="st-logo__actions">
            <label className={`ds-btn ds-btn--secondary st-upload ${saving ? 'is-disabled' : ''}`}><Icon name="plus" size={18} />{branding.hasLogo ? 'Reemplazar logo' : 'Subir logo'}
              <input type="file" accept="image/png,image/jpeg,image/webp" disabled={saving} onChange={event => { upload(event.target.files?.[0]); event.target.value = ''; }} /></label>
            {branding.hasLogo && <button type="button" className="ds-btn ds-btn--ghost st-remove" disabled={saving} onClick={() => setRemoving(true)}><Icon name="trash" size={18} />Quitar logo</button>}
            {!branding.hasLogo && <p className="st-hint">Sin logo se usa el de la tesis.</p>}
          </div>
        </div>
      </Row>
    </section>
    {branding.updatedAt && <p className="st-hint">Última actualización: {new Intl.DateTimeFormat('es-EC', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(branding.updatedAt))} · Cada cambio queda en la auditoría.</p>}

    <dialog ref={dialog} className="ds-modal" aria-labelledby="st-remove-title" onCancel={event => { event.preventDefault(); if (!saving) setRemoving(false); }}>
      {removing && <><div className="ds-modal__body"><h2 id="st-remove-title" style={{ fontSize: 'var(--text-xl)' }}>¿Quitar el logo?</h2><p className="ds-muted" style={{ margin: 0 }}>El panel volverá a mostrar el logo de la tesis. Puedes subir otro cuando quieras.</p></div>
        <div className="ds-modal__actions"><button type="button" className="ds-btn ds-btn--secondary" disabled={saving} onClick={() => setRemoving(false)}>Volver</button>
          <button type="button" className="ds-btn ds-btn--danger" disabled={saving} onClick={() => void run(() => api('/admin/branding/logo', auth, { method: 'DELETE' }), 'Logo eliminado.').then(() => setRemoving(false))}>Quitar logo</button></div></>}
    </dialog>
  </>;
}

function TransferTab({ auth, say }: { auth: string; say: (notice: Notice) => void }) {
  const accounts = useLoad<TransferAccount[]>('/admin/transfer-accounts', auth);
  const banks = useLoad<CatalogBank[]>('/menu/catalog/banks', auth);
  const [editing, setEditing] = useState<TransferAccount | 'new'>();
  const [removing, setRemoving] = useState<TransferAccount>();
  const [form, setForm] = useState<TransferDraft>(emptyTransfer);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const formDialog = useRef<HTMLDialogElement>(null);
  const removeDialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    if (editing) { if (!formDialog.current?.open) formDialog.current?.showModal(); }
    else formDialog.current?.close();
  }, [editing]);
  useEffect(() => {
    if (removing) { if (!removeDialog.current?.open) removeDialog.current?.showModal(); }
    else removeDialog.current?.close();
  }, [removing]);
  const valid = Boolean(banks.data?.some(bank => bank.id === form.bankId && bank.active) && form.holderName.trim() && /^[0-9 -]{4,60}$/.test(form.accountNumber.trim())
    && (!form.contactEmail.trim() || /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(form.contactEmail.trim())));
  function change(field: keyof TransferDraft, value: string) { setForm(current => ({ ...current, [field]: value })); }
  function openNew() { setForm(emptyTransfer); setError(''); setEditing('new'); }
  function openEdit(account: TransferAccount) {
    const { bankId, accountType, accountNumber, holderName, holderDocument, contactEmail } = account;
    setForm({ bankId, accountType, accountNumber, holderName, holderDocument: holderDocument ?? '', contactEmail: contactEmail ?? '' });
    setError(''); setEditing(account);
  }
  function closeForm() { if (!saving) { setEditing(undefined); setError(''); } }
  async function save(event: FormEvent) {
    event.preventDefault(); if (!valid) return;
    setSaving(true);
    try {
      const creating = editing === 'new';
      await api<TransferAccount>(creating ? '/admin/transfer-accounts' : `/admin/transfer-accounts/${(editing as TransferAccount).id}`, auth,
        { method: creating ? 'POST' : 'PUT', body: JSON.stringify(form) });
      await accounts.reload(); setEditing(undefined); setError('');
      say({ tone: 'ok', text: creating ? 'Cuenta agregada.' : 'Cuenta actualizada.' });
    } catch (caught) { setError(caught instanceof Error ? caught.message : 'No se pudo guardar la cuenta.'); }
    finally { setSaving(false); }
  }
  async function remove() {
    if (!removing) return;
    setSaving(true); setError('');
    try {
      await api(`/admin/transfer-accounts/${removing.id}`, auth, { method: 'DELETE' });
      await accounts.reload(); setRemoving(undefined);
      say({ tone: 'ok', text: 'Cuenta eliminada.' });
    } catch (caught) { setError(caught instanceof Error ? caught.message : 'No se pudo eliminar la cuenta.'); }
    finally { setSaving(false); }
  }
  return <section className="st-section" aria-labelledby="st-transfer">
    <div className="st-transfer-head"><div><h2 id="st-transfer">Cuentas para transferencias</h2><p className="st-hint">Al aceptar un pedido por transferencia, Dinia enviará estas cuentas y solicitará el comprobante en el mismo mensaje. Los pedidos anteriores conservan los datos que recibieron.</p></div><button type="button" className="ds-btn ds-btn--primary" onClick={openNew}><Icon name="plus" />Agregar cuenta</button></div>
    {accounts.error ? <div className="st-transfer-empty" role="alert"><p>{accounts.error}</p><button type="button" className="ds-btn ds-btn--secondary" onClick={() => void accounts.reload()}>Reintentar</button></div>
      : !accounts.data ? <Skeleton height={84} radius="var(--radius-md)" />
        : accounts.data.length === 0 ? <p className="st-transfer-empty">Todavía no hay cuentas. Agrega una para poder recibir transferencias en pedidos a domicilio.</p>
          : <ul className="st-transfer-list">{accounts.data.map(account => <li key={account.id} className="st-transfer-item"><div className="st-transfer-info"><div className="st-transfer-title"><strong>{account.bankName}</strong></div><span>{account.accountType === 'AHORROS' ? 'Ahorros' : 'Corriente'} · {account.accountNumber}</span><small>{account.holderName}</small></div><div className="st-transfer-controls"><button type="button" className="ds-btn ds-btn--secondary" disabled={saving} onClick={() => openEdit(account)}><Icon name="edit" size={16} />Editar</button><button type="button" className="ds-btn ds-btn--ghost st-transfer-delete" disabled={saving} onClick={() => { setError(''); setRemoving(account); }}><Icon name="trash" size={16} />Eliminar</button></div></li>)}</ul>}
    <dialog ref={formDialog} className="ds-modal ds-form-dialog st-transfer-dialog" aria-labelledby="st-transfer-dialog-title" onCancel={event => { event.preventDefault(); closeForm(); }}>
      {editing && <><div className="dialog-header"><h2 id="st-transfer-dialog-title">{editing === 'new' ? 'Agregar cuenta' : 'Editar cuenta'}</h2><button type="button" className="ds-btn ds-btn--ghost" disabled={saving} onClick={closeForm}>Cerrar</button></div><form className="menu-form" onSubmit={event => void save(event)}>
        <div className="form-grid"><label>Banco<select required autoFocus value={form.bankId} disabled={saving || !banks.data} onChange={event => change('bankId', event.target.value)}><option value="">Selecciona un banco</option>{banks.data?.filter(bank => bank.active || bank.id === form.bankId).map(bank => <option key={bank.id} value={bank.id} disabled={!bank.active}>{bank.name}{bank.active ? '' : ' (inactivo)'}</option>)}</select></label><label>Tipo de cuenta<select value={form.accountType} disabled={saving} onChange={event => change('accountType', event.target.value)}><option value="AHORROS">Ahorros</option><option value="CORRIENTE">Corriente</option></select></label></div>
        {!banks.data?.some(bank => bank.active) && <p className="st-hint">Agrega un banco activo en <a href="/catalogo">Catálogo → Bancos</a> antes de registrar la cuenta.</p>}
        {banks.error && <p className="error" role="alert">{banks.error}</p>}
        <label>Número de cuenta<input required inputMode="numeric" maxLength={60} pattern="[0-9 -]{4,60}" value={form.accountNumber} disabled={saving} onChange={event => change('accountNumber', event.target.value)} /><span>Solo números, espacios o guiones.</span></label>
        <label>Titular<input required maxLength={120} value={form.holderName} disabled={saving} onChange={event => change('holderName', event.target.value)} /></label>
        <div className="form-grid"><label>Identificación (opcional)<input maxLength={40} value={form.holderDocument} disabled={saving} onChange={event => change('holderDocument', event.target.value)} /></label><label>Correo (opcional)<input type="email" maxLength={120} value={form.contactEmail} disabled={saving} onChange={event => change('contactEmail', event.target.value)} /></label></div>
        <p className="st-hint">Ingresa solo los datos necesarios para recibir la transferencia; nunca claves bancarias.</p>
        {error && <p className="error" role="alert">{error}</p>}
        <button type="submit" className="ds-btn ds-btn--primary" disabled={saving || !valid}>{saving ? 'Guardando…' : editing === 'new' ? 'Agregar cuenta' : 'Guardar cambios'}</button>
      </form></>}
    </dialog>
    <dialog ref={removeDialog} className="ds-modal" aria-labelledby="st-transfer-delete-title" onCancel={event => { event.preventDefault(); if (!saving) setRemoving(undefined); }}>
      {removing && <><div className="ds-modal__body"><h2 id="st-transfer-delete-title">¿Eliminar esta cuenta?</h2><p className="ds-muted">{removing.bankName} · {removing.accountNumber}. Los pedidos anteriores conservarán los datos con los que se solicitaron. {(accounts.data?.length ?? 0) === 1 && 'Sin cuentas no podrán confirmarse nuevos pedidos a domicilio.'}</p>{error && <p className="error" role="alert">{error}</p>}</div><div className="ds-modal__actions"><button type="button" className="ds-btn ds-btn--secondary" disabled={saving} onClick={() => setRemoving(undefined)}>Volver</button><button type="button" className="ds-btn ds-btn--danger" disabled={saving} onClick={() => void remove()}>{saving ? 'Eliminando…' : 'Eliminar cuenta'}</button></div></>}
    </dialog>
  </section>;
}

const THEMES: Array<{ id: ThemePreference; title: string; text: string; icon: IconName }> = [
  { id: 'light', title: 'Claro', text: 'Fondo claro, ideal para caja y oficina.', icon: 'sun' },
  { id: 'dark', title: 'Oscuro', text: 'Menos brillo; por defecto en Cocina.', icon: 'moon' },
];

function AppearanceTab() {
  const { preference, setPreference } = useTheme();
  return <section className="st-section" aria-labelledby="st-theme">
    <h2 id="st-theme" className="ds-eyebrow">Tema</h2>
    <Row title="Tema del panel" hint="Se guarda solo para tu usuario en este navegador. También puedes cambiarlo desde el menú lateral.">
      <div className="st-themes" role="radiogroup" aria-label="Tema del panel">
        {THEMES.map(theme => <button key={theme.id} type="button" role="radio" aria-checked={preference === theme.id} className="st-theme" data-theme-card={theme.id} onClick={() => setPreference(theme.id)}>
          <span className="st-theme__art" aria-hidden="true"><span /><span /><span /></span>
          <span className="st-theme__text"><b><Icon name={theme.icon} size={16} />{theme.title}</b><small>{theme.text}</small></span>
          {preference === theme.id && <span className="st-theme__check" aria-hidden="true"><Icon name="check" size={16} /></span>}
        </button>)}
      </div>
    </Row>
  </section>;
}

export function SettingsPage({ auth, branding, logoUrl, onBrandingChanged }: { auth: string; branding?: Branding; logoUrl: string; onBrandingChanged: () => Promise<void> }) {
  const [tab, setTab] = useState<Tab>('business'); const [notice, setNotice] = useState<Notice>();
  useEffect(() => { if (!notice) return; const timer = setTimeout(() => setNotice(undefined), 6000); return () => clearTimeout(timer); }, [notice]);
  return <section className="st">
    <PageHeader title="Configuración" subtitle="Ajustes del restaurante. Solo administración puede modificarlos." />
    <div className="ds-tabs st-tabs" role="tablist" aria-label="Secciones de configuración">
      <button type="button" role="tab" id="st-tab-business" aria-controls="st-panel" className="ds-tab" aria-selected={tab === 'business'} onClick={() => setTab('business')}>Información del negocio</button>
      <button type="button" role="tab" id="st-tab-brand" aria-controls="st-panel" className="ds-tab" aria-selected={tab === 'brand'} onClick={() => setTab('brand')}>Marca</button>
      <button type="button" role="tab" id="st-tab-transfer" aria-controls="st-panel" className="ds-tab" aria-selected={tab === 'transfer'} onClick={() => setTab('transfer')}>Transferencias</button>
      <button type="button" role="tab" id="st-tab-appearance" aria-controls="st-panel" className="ds-tab" aria-selected={tab === 'appearance'} onClick={() => setTab('appearance')}>Apariencia</button>
    </div>
    {notice && <p className="orders-notice st-notice" data-tone={notice.tone} role={notice.tone === 'error' ? 'alert' : 'status'}><Icon name={notice.tone === 'ok' ? 'checkCircle' : 'alert'} size={18} />{notice.text}</p>}
    <div id="st-panel" role="tabpanel" aria-labelledby={`st-tab-${tab}`} className="ds-card st-panel">
      {tab === 'business' ? <BusinessTab auth={auth} say={setNotice} /> : tab === 'brand' ? <BrandTab auth={auth} branding={branding} logoUrl={logoUrl} onChanged={onBrandingChanged} say={setNotice} /> : tab === 'transfer' ? <TransferTab auth={auth} say={setNotice} /> : <AppearanceTab />}
    </div>
  </section>;
}
