import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { ConversationFilters } from './CrmPage';

describe('Filtros de conversaciones', () => {
  it('muestra los seis totales, incluidos los ceros, y destaca solo el filtro activo', () => {
    const html = renderToStaticMarkup(<ConversationFilters active="HUMAN" metrics={{
      total: 75, requiresAttention: 8, humanControl: 7, mine: 0, attendedByAi: 60, resolvedHandoffs: 15,
    }} onSelect={() => {}} />);
    const buttons = html.match(/<button\b[^>]*>.*?<\/button>/g) ?? [];
    expect(buttons.map(button => button.replace(/<[^>]+>/g, ''))).toEqual([
      'Todas75', 'Pendientes8', 'Control humano7', 'Mis chats0', 'Atiende Dinia60', 'Resueltas15',
    ]);
    const selected = buttons.filter(button => button.includes('aria-pressed="true"'));
    expect(selected).toHaveLength(1);
    expect(selected[0]).toContain('Control humano');
  });

  it('no confunde una carga pendiente con cero conversaciones', () => {
    const html = renderToStaticMarkup(<ConversationFilters active="PENDING" onSelect={() => {}} />);
    expect(html.match(/>–<\/span>/g)).toHaveLength(6);
  });
});
