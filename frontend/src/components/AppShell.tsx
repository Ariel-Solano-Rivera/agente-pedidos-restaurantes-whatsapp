import { MouseEvent, ReactNode, useEffect, useRef, useState } from 'react';
import { Icon, IconName } from '../design/Icon';
import { User } from '../shared/api';
import { ThemeContext, ThemePreference, useThemePreference } from '../shared/theme';
import { pathForView } from '../shared/routes';
import { Toaster } from 'sileo';
import './AppShell.css';

export type View = 'inicio' | 'dashboard' | 'pedidos' | 'cocina' | 'operacion' | 'crm' | 'derivaciones' | 'pagos' | 'notificaciones' | 'menu' | 'catalogo' | 'configuracion' | 'usuarios' | 'pruebas-rag' | 'negocios' | 'plataforma-dashboard' | 'plataforma-pagos';
type NavItem = { id: View; label: string; icon: IconName; roles?: string[] };

/** `roles` solo oculta secciones que el backend negaría con 403; la autorización sigue en el backend. */
const homeItem: NavItem = { id: 'inicio', label: 'Inicio', icon: 'home', roles: ['ROLE_ADMIN', 'ROLE_CAJA', 'ROLE_COCINA'] };
const groups: Array<{ label: string; items: NavItem[] }> = [
  { label: 'Plataforma', items: [{ id: 'plataforma-dashboard', label: 'Dashboard', icon: 'chart', roles: ['ROLE_PLATFORM_ADMIN'] }, { id: 'negocios', label: 'Negocios', icon: 'bag', roles: ['ROLE_PLATFORM_ADMIN'] }, { id: 'plataforma-pagos', label: 'Pagos mensuales', icon: 'wallet', roles: ['ROLE_PLATFORM_ADMIN'] }] },
  { label: 'Operación', items: [{ id: 'pedidos', label: 'Pedidos', icon: 'receipt' }, { id: 'cocina', label: 'Cocina', icon: 'flame' }, { id: 'notificaciones', label: 'Notificaciones', icon: 'bell' }, { id: 'operacion', label: 'Operación diaria', icon: 'calendar', roles: ['ROLE_ADMIN', 'ROLE_CAJA'] }, { id: 'pagos', label: 'Pagos', icon: 'wallet', roles: ['ROLE_ADMIN', 'ROLE_CAJA'] }] },
  { label: 'CRM', items: [{ id: 'crm', label: 'Mensajes', icon: 'chat', roles: ['ROLE_ADMIN', 'ROLE_CAJA'] }, { id: 'derivaciones', label: 'Derivaciones', icon: 'alert', roles: ['ROLE_ADMIN', 'ROLE_CAJA'] }] },
  { label: 'Carta', items: [{ id: 'menu', label: 'Menú', icon: 'book' }, { id: 'catalogo', label: 'Catálogo', icon: 'tag' }] },
  { label: 'Administrador', items: [{ id: 'dashboard', label: 'Dashboard', icon: 'chart', roles: ['ROLE_ADMIN'] }, { id: 'usuarios', label: 'Usuarios', icon: 'user', roles: ['ROLE_ADMIN'] }, { id: 'pruebas-rag', label: 'Pruebas RAG', icon: 'chat', roles: ['ROLE_ADMIN'] }, { id: 'configuracion', label: 'Configuración', icon: 'sliders', roles: ['ROLE_ADMIN'] }] },
];
const roleLabels: Record<string, string> = { ROLE_PLATFORM_ADMIN: 'Plataforma', ROLE_ADMIN: 'Administración', ROLE_CAJA: 'Caja', ROLE_COCINA: 'Cocina' };
const themes: Array<{ id: ThemePreference; label: string; icon: IconName }> = [{ id: 'light', label: 'Claro', icon: 'sun' }, { id: 'dark', label: 'Oscuro', icon: 'moon' }];
const collapsedKey = (email: string) => `restaurant.nav.collapsed.${email.toLowerCase()}`;

const navItems = [homeItem, ...groups.flatMap(group => group.items)];

export const viewLabel = (view: View) => navItems.find(item => item.id === view)?.label ?? '';
export const canSee = (user: User, view: View) => {
  // La plataforma no es un restaurante: aunque una entrada tenant no declare roles,
  // esta identidad solo puede abrir los módulos globales de plataforma.
  if (user.roles.includes('ROLE_PLATFORM_ADMIN')) return view === 'plataforma-dashboard' || view === 'negocios' || view === 'plataforma-pagos';
  const item = navItems.find(entry => entry.id === view);
  return Boolean(item && (!item.roles || item.roles.some(role => user.roles.includes(role))));
};

function visibleGroups(user: User) {
  return groups.map(group => ({ ...group, items: group.items.filter(item => canSee(user, item.id)) })).filter(group => group.items.length);
}

/** Grupos contraídos por persona, recordados solo en este navegador. */
function useCollapsedGroups(user: User) {
  const [collapsed, setCollapsed] = useState<string[]>(() => {
    try { const stored = JSON.parse(localStorage.getItem(collapsedKey(user.email)) ?? '[]'); return Array.isArray(stored) ? stored.filter((item): item is string => typeof item === 'string') : []; } catch { return []; }
  });
  function toggle(label: string) {
    setCollapsed(current => {
      const next = current.includes(label) ? current.filter(item => item !== label) : [...current, label];
      try { localStorage.setItem(collapsedKey(user.email), JSON.stringify(next)); } catch { /* se mantiene solo en memoria */ }
      return next;
    });
  }
  return { collapsed, toggle };
}

function Navigation({ user, view, onSelect, variant, collapsed, onToggle, unreadCount }: { user: User; view: View; onSelect: (view: View) => void; variant: 'side' | 'sheet'; collapsed: string[]; onToggle: (label: string) => void; unreadCount: number }) {
  function selectLink(event: MouseEvent<HTMLAnchorElement>, next: View) {
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    onSelect(next);
  }
  return <nav className={`shell-nav shell-nav--${variant}`} aria-label="Secciones principales">
    {canSee(user, homeItem.id) && <ul className="shell-nav__home"><li>
      <a href={pathForView(homeItem.id)} className="shell-nav__item" aria-current={view === homeItem.id ? 'page' : undefined} onClick={event => selectLink(event, homeItem.id)}>
        <Icon name={homeItem.icon} size={variant === 'sheet' ? 24 : 20} /><span>{homeItem.label}</span>
      </a>
    </li></ul>}
    {visibleGroups(user).map(group => {
      const open = !collapsed.includes(group.label);
      const listId = `nav-${variant}-${group.label.toLowerCase().normalize('NFD').replace(/[^a-z]/g, '')}`;
      return <div className="shell-nav__group" key={group.label} data-open={open}>
        <button type="button" className="shell-nav__label shell-nav__toggle" aria-expanded={open} aria-controls={listId} onClick={() => onToggle(group.label)}>
          <span>{group.label}</span><Icon name="chevronDown" size={16} className="shell-nav__chevron" />
        </button>
        <ul id={listId} hidden={!open}>{group.items.map(item => <li key={item.id}>
          <a href={pathForView(item.id)} className="shell-nav__item" aria-current={view === item.id ? 'page' : undefined} onClick={event => selectLink(event, item.id)}>
            <Icon name={item.icon} size={variant === 'sheet' ? 24 : 20} /><span>{item.label}</span>{item.id === 'notificaciones' && unreadCount > 0 && <span className="shell-nav__count" aria-label={`${unreadCount} sin leer`}>{unreadCount > 99 ? '99+' : unreadCount}</span>}
          </a>
        </li>)}</ul>
      </div>;
    })}
  </nav>;
}

function ThemeControl({ preference, onChange }: { preference: ThemePreference; onChange: (next: ThemePreference) => void }) {
  return <fieldset className="shell-theme">
    <legend className="shell-nav__label">Tema</legend>
    <div className="shell-theme__options">{themes.map(theme => <button key={theme.id} type="button" title={`Tema ${theme.label.toLowerCase()}`} aria-pressed={preference === theme.id} onClick={() => onChange(theme.id)}>
      <Icon name={theme.icon} size={16} /><span>{theme.label}</span>
    </button>)}</div>
  </fieldset>;
}

function UserCard({ user, onLogout }: { user: User; onLogout: () => void }) {
  const role = user.roles.map(item => roleLabels[item] ?? item.replace('ROLE_', '')).join(' · ');
  return <div className="shell-user">
    <span className="shell-user__avatar" aria-hidden="true">{user.email.slice(0, 1).toUpperCase()}</span>
    <div className="shell-user__text"><strong title={user.email}>{user.email}</strong><small>{role}</small></div>
    <button type="button" className="shell-icon-button" onClick={onLogout} aria-label="Cerrar sesión" title="Cerrar sesión"><Icon name="logout" /></button>
  </div>;
}

export function AppShell({ user, logoUrl, view, onViewChange, onLogout, unreadCount = 0, children }: { user: User; logoUrl?: string; view: View; onViewChange: (view: View) => void; onLogout: () => void; unreadCount?: number; children: ReactNode }) {
  const { preference, setPreference } = useThemePreference(user);
  const { collapsed, toggle } = useCollapsedGroups(user);
  const sheet = useRef<HTMLDialogElement>(null);
  const main = useRef<HTMLElement>(null);
  const logo = logoUrl || '/tesis-logo.png';
  const platform = user.roles.includes('ROLE_PLATFORM_ADMIN');

  function select(next: View) {
    sheet.current?.close();
    onViewChange(next);
  }
  // Al cambiar de sección, el foco va al contenido para lectores de pantalla y teclado.
  useEffect(() => { main.current?.focus({ preventScroll: true }); window.scrollTo({ top: 0 }); }, [view]);

  return <ThemeContext.Provider value={{ preference, setPreference }}><div className="shell ds-root">
    {/* Sileo invierte el fondo del tema recibido; se invierte aquí para que coincida con el panel. */}
    <Toaster position="top-left" offset={{ left: 'var(--notification-toast-left)', top: 16 }} theme={preference === 'light' ? 'dark' : 'light'} />
    <a className="shell-skip" href="#contenido">Saltar al contenido</a>

    <aside className="shell-side" aria-label="Navegación">
      <div className="shell-brand"><img src={logo} alt="" /><span>{platform ? <>Administración<br />de plataforma</> : <>Panel del<br />restaurante</>}</span></div>
      <Navigation user={user} view={view} onSelect={select} variant="side" collapsed={collapsed} onToggle={toggle} unreadCount={unreadCount} />
      <div className="shell-side__footer">
        <ThemeControl preference={preference} onChange={setPreference} />
        <UserCard user={user} onLogout={onLogout} />
      </div>
    </aside>

    <header className="shell-topbar">
      <img src={logo} alt="" />
      <span className="shell-topbar__title">{viewLabel(view)}</span>
      {!platform && <button type="button" className="shell-icon-button shell-topbar__notification" onClick={() => select('notificaciones')} aria-label={`Notificaciones${unreadCount ? `, ${unreadCount} sin leer` : ''}`}><Icon name="bell" />{unreadCount > 0 && <span className="shell-nav__count">{unreadCount > 99 ? '99+' : unreadCount}</span>}</button>}
      <button type="button" className="ds-btn ds-btn--secondary" onClick={() => sheet.current?.showModal()} aria-haspopup="dialog"><Icon name="menu" />Menú</button>
    </header>

    <dialog ref={sheet} className="shell-sheet" aria-label="Menú">
      <div className="shell-sheet__head">
        <div className="shell-brand"><img src={logo} alt="" /><span>{platform ? 'Administración de plataforma' : 'Panel del restaurante'}</span></div>
        <button type="button" className="ds-btn ds-btn--secondary" onClick={() => sheet.current?.close()}><Icon name="close" />Cerrar</button>
      </div>
      <Navigation user={user} view={view} onSelect={select} variant="sheet" collapsed={collapsed} onToggle={toggle} unreadCount={unreadCount} />
      <div className="shell-sheet__footer">
        <ThemeControl preference={preference} onChange={setPreference} />
        <UserCard user={user} onLogout={onLogout} />
      </div>
    </dialog>

    <main id="contenido" ref={main} tabIndex={-1} className="shell-main">{children}</main>
  </div></ThemeContext.Provider>;
}
