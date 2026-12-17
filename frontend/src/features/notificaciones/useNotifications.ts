import { useCallback, useEffect, useRef, useState } from 'react';
import { sileo } from 'sileo';
import { api, User } from '../../shared/api';

export type Notice = { id: number; kind: string; title: string; body: string; targetView: 'pedidos' | 'pagos' | 'crm'; targetId: string | null; createdAt: string; read: boolean };
type Feed = { items: Notice[]; unreadCount: number; readCount: number; latestId: number };

export function noticeTone(kind: string): 'order' | 'urgent' | 'payment' | 'success' {
  if (kind === 'ORDER_CREATED') return 'order';
  if (kind === 'HANDOFF_OPENED' || kind === 'CUSTOMER_WAITING' || kind === 'PAYMENT_REJECTED') return 'urgent';
  if (kind === 'PAYMENT_CONFIRMED') return 'success';
  return 'payment';
}

function showNotice(notice: Notice) {
  const content = { title: notice.title, description: notice.body };
  switch (noticeTone(notice.kind)) {
    case 'urgent': sileo.error(content); break;
    case 'payment': sileo.warning(content); break;
    case 'success': sileo.success(content); break;
    default: sileo.info(content);
  }
}

export function useNotifications(auth: string, user: User | null) {
  const [items, setItems] = useState<Notice[]>([]);
  const [unreadCount, setUnreadCount] = useState(0);
  const [readCount, setReadCount] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [hasMore, setHasMore] = useState(false);
  const cursor = useRef(0);
  const seen = useRef(new Set<number>());
  const enabled = Boolean(auth && user?.restaurantId && !user.roles.includes('ROLE_PLATFORM_ADMIN'));

  const refresh = useCallback(async () => {
    if (!enabled) return;
    try {
      const feed = await api<Feed>('/notifications', auth);
      setItems(feed.items);
      setUnreadCount(feed.unreadCount);
      setReadCount(feed.readCount);
      setHasMore(feed.items.length === 50);
      cursor.current = Math.max(cursor.current, feed.latestId);
      feed.items.forEach(item => seen.current.add(item.id));
      setError('');
    } catch (caught) { setError(caught instanceof Error ? caught.message : 'No se pudieron cargar las notificaciones'); }
    finally { setLoading(false); }
  }, [auth, enabled]);

  useEffect(() => {
    if (!enabled) { setItems([]); setUnreadCount(0); setReadCount(0); setLoading(false); return; }
    let stopped = false;
    let abort: AbortController | undefined;
    let retry: ReturnType<typeof setTimeout> | undefined;
    seen.current.clear(); cursor.current = 0;
    setLoading(true);
    const start = async () => {
      try {
        const feed = await api<Feed>('/notifications', auth);
        if (stopped) return;
        setItems(feed.items); setUnreadCount(feed.unreadCount); setReadCount(feed.readCount); setHasMore(feed.items.length === 50);
        cursor.current = feed.latestId;
        feed.items.forEach(item => seen.current.add(item.id));
        setError(''); setLoading(false);
        void connect();
      } catch (caught) {
        if (stopped) return;
        setError(caught instanceof Error ? caught.message : 'No se pudieron cargar las notificaciones');
        setLoading(false); retry = setTimeout(start, 5000);
      }
    };
    const connect = async () => {
      abort = new AbortController();
      try {
        const response = await fetch(`/api/v1/notifications/stream?after=${cursor.current}`, {
          headers: { Authorization: `Basic ${auth}`, Accept: 'text/event-stream' }, signal: abort.signal,
        });
        if (!response.ok || !response.body) throw new Error('No se pudo abrir el canal de notificaciones');
        const reader = response.body.getReader(); const decoder = new TextDecoder(); let buffer = '';
        while (!stopped) {
          const { value, done } = await reader.read();
          if (done) break;
          buffer += decoder.decode(value, { stream: true });
          const blocks = buffer.split(/\r?\n\r?\n/); buffer = blocks.pop() ?? '';
          for (const block of blocks) {
            const data = block.split(/\r?\n/).filter(line => line.startsWith('data:')).map(line => line.slice(5).trimStart()).join('\n');
            if (!data) continue;
            const notice = JSON.parse(data) as Notice;
            cursor.current = Math.max(cursor.current, notice.id);
            if (seen.current.has(notice.id)) continue;
            seen.current.add(notice.id);
            setItems(current => [notice, ...current].slice(0, 100));
            if (!notice.read) setUnreadCount(count => count + 1);
            showNotice(notice);
          }
        }
      } catch { /* Se reanuda desde el último ID recibido. */ }
      if (!stopped) retry = setTimeout(connect, 3000);
    };
    void start();
    return () => { stopped = true; abort?.abort(); if (retry) clearTimeout(retry); };
  }, [auth, enabled]);

  const loadMore = async () => {
    const last = items.at(-1)?.id;
    if (!last) return;
    try {
      const feed = await api<Feed>(`/notifications?before=${last}`, auth);
      setItems(current => [...current, ...feed.items.filter(item => !current.some(old => old.id === item.id))]);
      setHasMore(feed.items.length === 50);
      setError('');
    } catch (caught) { setError(caught instanceof Error ? caught.message : 'No se pudieron cargar más notificaciones'); }
  };
  const markRead = async (id: number) => {
    try {
      await api<void>(`/notifications/${id}/read`, auth, { method: 'POST' });
      const wasUnread = items.some(item => item.id === id && !item.read);
      setItems(current => current.map(item => item.id === id ? { ...item, read: true } : item));
      if (wasUnread) setUnreadCount(count => Math.max(0, count - 1));
      if (wasUnread) setReadCount(count => count + 1);
      setError('');
    } catch (caught) { setError(caught instanceof Error ? caught.message : 'No se pudo marcar la notificación'); }
  };
  const markAllRead = async () => {
    try {
      await api<void>('/notifications/read-all', auth, { method: 'POST' });
      setItems(current => current.map(item => ({ ...item, read: true })));
      setUnreadCount(0); setError('');
      setReadCount(count => count + unreadCount);
    } catch (caught) { setError(caught instanceof Error ? caught.message : 'No se pudieron marcar las notificaciones'); }
  };
  const deleteRead = async () => {
    try {
      await api<void>('/notifications/read', auth, { method: 'DELETE' });
      setReadCount(0);
      await refresh();
    } catch (caught) { setError(caught instanceof Error ? caught.message : 'No se pudieron eliminar las notificaciones leídas'); }
  };
  return { items, unreadCount, readCount, loading, error, hasMore, refresh, loadMore, markRead, markAllRead, deleteRead };
}
