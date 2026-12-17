import { useEffect, useState } from 'react';
import { AppShell, canSee, View } from './components/AppShell';
import { LoginPage } from './features/auth/LoginPage';
import { CatalogPage } from './features/catalogo/CatalogPage';
import { CrmPage } from './features/crm/CrmPage';
import { SettingsPage } from './features/configuracion/SettingsPage';
import { KitchenBoard } from './features/cocina/KitchenBoard';
import { OperationPage } from './features/operacion/OperationPage';
import { PaymentsPage } from './features/pagos/PaymentsPage';
import { HandoffsPage } from './features/derivaciones/HandoffsPage';
import { DashboardPage } from './features/dashboard/DashboardPage';
import { HomePage } from './features/inicio/HomePage';
import { MenuPage } from './features/menu/MenuPage';
import { OrdersPage } from './features/pedidos/OrdersPage';
import { BusinessesPage } from './features/plataforma/BusinessesPage';
import { PlatformBillingPage } from './features/plataforma/PlatformBillingPage';
import { PlatformDashboardPage } from './features/plataforma/PlatformDashboardPage';
import { UsersPage } from './features/usuarios/UsersPage';
import { RagTestPage } from './features/pruebas-rag/RagTestPage';
import { NotificationsPage } from './features/notificaciones/NotificationsPage';
import { Notice, useNotifications } from './features/notificaciones/useNotifications';
import { Filters } from './features/pedidos/orderTypes';
import { api, User } from './shared/api';
import { useBranding } from './shared/branding';
import { pathForView, viewFromPath } from './shared/routes';

const initialAuth = localStorage.getItem('restaurant.auth') || '';

export default function App() {
  const [auth, setAuth] = useState(initialAuth); const [user, setUser] = useState<User | null>(null);
  const [view, setView] = useState<View>(() => viewFromPath(window.location.pathname) ?? 'inicio');
  /** Filtros con los que Inicio abre Pedidos (p. ej., «Por aceptar»); el menú lateral los descarta. */
  const [ordersPreset, setOrdersPreset] = useState<Partial<Filters>>();
  const [ordersTarget, setOrdersTarget] = useState<string>();
  /** Conversación con la que Derivaciones abre el CRM. */
  const [crmConversation, setCrmConversation] = useState<string>();
  const defaultView = (account: User): View => account.roles.includes('ROLE_PLATFORM_ADMIN') ? 'plataforma-dashboard' : 'inicio';
  const navigate = (next: View, preset?: Partial<Filters>, conversation?: string) => {
    const target = user && canSee(user, next) ? next : user ? defaultView(user) : next;
    setOrdersPreset(preset); setOrdersTarget(undefined); setCrmConversation(conversation); setView(target);
    const path = pathForView(target);
    if (window.location.pathname !== path) window.history.pushState(null, '', path);
  };
  const brand = useBranding(auth, Boolean(auth && user?.restaurantId));
  const notifications = useNotifications(auth, user);
  const openNotification = (notice: Notice) => {
    if (notice.targetView === 'crm' && notice.targetId) navigate('crm', undefined, notice.targetId);
    else if (notice.targetView === 'pedidos' && notice.targetId) { navigate('pedidos', { q: `PED-${notice.targetId.slice(0, 8).toUpperCase()}` }); setOrdersTarget(notice.targetId); }
    else navigate(notice.targetView);
  };
  useEffect(() => { if (auth) api<User>('/me', auth).then(setUser).catch(() => { setAuth(''); localStorage.removeItem('restaurant.auth'); }); }, [auth]);
  useEffect(() => {
    const onPopState = () => {
      setOrdersPreset(undefined);
      setOrdersTarget(undefined);
      setCrmConversation(undefined);
      setView(viewFromPath(window.location.pathname) ?? 'inicio');
    };
    window.addEventListener('popstate', onPopState);
    return () => window.removeEventListener('popstate', onPopState);
  }, []);
  useEffect(() => {
    if (!user) return;
    const permitted = canSee(user, view) ? view : defaultView(user);
    const path = pathForView(permitted);
    if (window.location.pathname !== path) window.history.replaceState(null, '', path);
    if (permitted !== view) setView(permitted);
  }, [user, view]);
  if (!auth || !user) return <LoginPage onLogin={(nextAuth, nextUser) => { localStorage.setItem('restaurant.auth', nextAuth); setAuth(nextAuth); setUser(nextUser); }} />;
  const current: View = canSee(user, view) ? view : defaultView(user);
  const content = current === 'plataforma-dashboard' ? <PlatformDashboardPage auth={auth} />
    : current === 'plataforma-pagos' ? <PlatformBillingPage auth={auth} />
    : current === 'negocios' ? <BusinessesPage auth={auth} />
    : current === 'inicio' ? <HomePage auth={auth} user={user} onNavigate={navigate} />
    : current === 'dashboard' ? <DashboardPage auth={auth} onNavigate={view => navigate(view)} />
    : current === 'cocina' ? <KitchenBoard auth={auth} user={user} />
    : current === 'notificaciones' ? <NotificationsPage {...notifications} onRefresh={() => void notifications.refresh()} onLoadMore={() => void notifications.loadMore()} onMarkRead={notifications.markRead} onMarkAllRead={notifications.markAllRead} onDeleteRead={notifications.deleteRead} onOpen={openNotification} />
      : current === 'catalogo' ? <CatalogPage auth={auth} user={user} />
        : current === 'operacion' ? <OperationPage auth={auth} user={user} />
        : current === 'menu' ? <MenuPage auth={auth} user={user} />
          : current === 'crm' ? <CrmPage key={crmConversation ?? 'crm'} auth={auth} initialConversation={crmConversation} onOpenOrder={(id, code) => { navigate('pedidos', { q: code }); setOrdersTarget(id); }} />
          : current === 'derivaciones' ? <HandoffsPage auth={auth} user={user} onOpenConversation={id => navigate('crm', undefined, id)} />
          : current === 'pagos' ? <PaymentsPage auth={auth} onOpenOrder={code => navigate('pedidos', { q: code })} onOpenConversation={id => navigate('crm', undefined, id)} />
            : current === 'configuracion' ? <SettingsPage auth={auth} branding={brand.branding} logoUrl={brand.logoUrl} onBrandingChanged={brand.reload} />
              : current === 'usuarios' ? <UsersPage auth={auth} />
              : current === 'pruebas-rag' ? <RagTestPage auth={auth} sessionKey={`${user.restaurantId}.${user.email}`} onOpenCrm={id => navigate('crm', undefined, id)} />
              : <OrdersPage key={JSON.stringify(ordersPreset ?? {}) + (ordersTarget ?? '')} auth={auth} user={user} preset={ordersPreset} initialOrderId={ordersTarget} />;
  return <AppShell user={user} logoUrl={brand.logoUrl} view={current} unreadCount={notifications.unreadCount} onViewChange={next => navigate(next)} onLogout={() => { localStorage.removeItem('restaurant.auth'); setAuth(''); setUser(null); setView('inicio'); window.history.replaceState(null, '', '/'); }}>{content}</AppShell>;
}
