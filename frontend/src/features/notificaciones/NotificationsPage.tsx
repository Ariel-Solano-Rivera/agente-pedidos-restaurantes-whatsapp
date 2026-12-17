import { Icon } from '../../design/Icon';
import { Notice, noticeTone } from './useNotifications';
import './notifications.css';

type Props = {
  items: Notice[]; unreadCount: number; readCount: number; loading: boolean; error: string; hasMore: boolean;
  onRefresh: () => void; onLoadMore: () => void; onMarkRead: (id: number) => Promise<void>;
  onMarkAllRead: () => Promise<void>; onDeleteRead: () => Promise<void>; onOpen: (notice: Notice) => void;
};

export function NotificationsPage({ items, unreadCount, readCount, loading, error, hasMore, onRefresh, onLoadMore, onMarkRead, onMarkAllRead, onDeleteRead, onOpen }: Props) {
  const openAction = async (notice: Notice) => {
    if (!notice.read) await onMarkRead(notice.id);
    onOpen(notice);
  };
  const actionLabel = (notice: Notice) => {
    if (notice.kind === 'ORDER_CREATED') return 'Revisar pedido';
    if (notice.kind === 'HANDOFF_OPENED' || notice.kind === 'CUSTOMER_WAITING') return 'Abrir chat';
    if (notice.kind === 'PAYMENT_REVIEW') return 'Revisar pago';
    if (notice.targetView === 'pedidos') return 'Ver pedido';
    if (notice.targetView === 'pagos') return 'Ver pago';
    return 'Abrir chat';
  };
  return <section className="notifications-page">
    <div className="notifications-head">
      <div><h1>Notificaciones</h1><p>Pedidos, derivaciones y pagos que requieren seguimiento.</p></div>
      <div className="notifications-actions">
        <button type="button" className="ds-btn ds-btn--secondary" onClick={onRefresh}>Actualizar</button>
        <button type="button" className="ds-btn ds-btn--secondary" onClick={() => void onMarkAllRead()} disabled={unreadCount === 0}>Marcar todas como leídas</button>
        <button type="button" className="ds-btn ds-btn--secondary" onClick={() => void onDeleteRead()} disabled={readCount === 0}>Eliminar leídas</button>
      </div>
    </div>
    <div className="notifications-feed">
      <div className="notifications-feed__heading"><strong>Actividad reciente</strong><span>{unreadCount} sin leer</span></div>
      {error && <p role="alert" className="notifications-error">{error}</p>}
      {loading ? <p className="notifications-empty">Cargando notificaciones…</p>
        : items.length === 0 ? <div className="notifications-empty"><Icon name="bell" size={32} /><strong>Todo al día</strong><span>Las novedades del restaurante aparecerán aquí.</span></div>
        : <ul className="notifications-list">{items.map(notice => <li key={notice.id} className={`notification-item notification-item--${noticeTone(notice.kind)}${notice.read ? '' : ' notification-item--unread'}`}>
          <button type="button" className="notification-item__read" onClick={() => void onMarkRead(notice.id)} aria-label={`${notice.title}. ${notice.read ? 'Leída' : 'Marcar como leída'}`}>
            <span className="notification-item__icon"><Icon name={notice.targetView === 'pedidos' ? 'receipt' : notice.targetView === 'pagos' ? 'wallet' : 'chat'} size={20} /></span>
            <span className="notification-item__content"><strong>{notice.title}</strong><span>{notice.body}</span><small>{new Date(notice.createdAt).toLocaleString('es-EC', { dateStyle: 'medium', timeStyle: 'short' })}</small></span>
            {!notice.read && <span className="notification-item__dot" aria-label="Sin leer" />}
          </button>
          <button type="button" className="notification-item__action ds-btn ds-btn--secondary" onClick={() => void openAction(notice)}>{actionLabel(notice)}</button>
        </li>)}</ul>}
      {hasMore && <button type="button" className="ds-btn ds-btn--secondary notifications-more" onClick={onLoadMore}>Ver anteriores</button>}
    </div>
  </section>;
}
