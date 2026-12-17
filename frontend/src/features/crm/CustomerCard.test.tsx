import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { CustomerCard } from './CrmPage';

const customer = { id: '1', name: 'Cliente de prueba', phone: 'RAG-123', since: '2026-12-10T15:00:00Z' };

describe('Ficha del cliente en CRM', () => {
  it('muestra la actividad y después el historial en dos secciones abiertas independientes', () => {
    const order = { id: '2', publicCode: 'PED-12345678', status: 'COMPLETED', total: 7, createdAt: customer.since };
    const history = { orders: 3, completed: 1, completedAmount: 7, recent: [order] };
    const html = renderToStaticMarkup(<CustomerCard customer={{ ...customer, history }} onOpenOrder={() => {}} />);
    expect(html.match(/<details[^>]* open/g)).toHaveLength(2);
    const [activity, orders] = html.split('</details>');
    expect(activity).toContain('Cliente desde');
    expect(activity).toMatch(/Pedidos<\/dt><dd[^>]*>3/);
    expect(activity).toMatch(/Completados<\/dt><dd[^>]*>1/);
    expect(activity).toMatch(/Ventas completadas<\/dt><dd[^>]*>[^<]*7[,.]00/);
    expect(activity).not.toContain(customer.phone);
    expect(orders).toContain('Historial de pedidos');
    expect(orders).toContain('Ver pedido PED-12345678');
    expect(orders).toContain('>Ver pedido</button>');
  });

  it('mantiene las tres tarjetas cuando el cliente aún no tiene pedidos', () => {
    const history = { orders: 0, completed: 0, completedAmount: 0, recent: [] };
    const html = renderToStaticMarkup(<CustomerCard customer={{ ...customer, history }} onOpenOrder={() => {}} />);
    expect(html.match(/<dd /g)).toHaveLength(3);
    expect(html).toContain('Sin pedidos anteriores.');
  });
});
