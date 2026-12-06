import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { TraceDetail } from './RagTestPage';

describe('TraceDetail', () => {
  it('muestra funciones, códigos, duración y tokens sin datos del cliente', () => {
    const html = renderToStaticMarkup(<TraceDetail trace={{
      model: 'gpt-6-luna', rounds: 3, inputTokens: 4200, cachedTokens: 3000, outputTokens: 180, reasoningTokens: 60,
      calls: [
        { name: 'agregar_unidades', code: 'OK', ok: true, durationMs: 41 },
        { name: 'registrar_entrega', code: 'FALTAN_DATOS', ok: true, durationMs: 18 },
        { name: 'ver_plato', code: 'PLATO_NO_ENCONTRADO', ok: false, durationMs: 9 },
      ],
    }} />);

    expect(html).toContain('<details');
    expect(html).toContain('3 funciones');
    expect(html).toContain('agregar_unidades');
    expect(html).toContain('Con error: PLATO_NO_ENCONTRADO');
    expect(html).toContain('41 ms');
    expect(html).toMatch(/en caché 3\.000/);
    expect(html).toContain('3 vueltas');
  });

  it('omite la lista cuando el modelo respondió sin funciones', () => {
    const html = renderToStaticMarkup(<TraceDetail trace={{ model: 'gpt-6-luna', rounds: 1, inputTokens: 900, cachedTokens: 0, outputTokens: 40, reasoningTokens: 0, calls: [] }} />);
    expect(html).not.toContain('<ol>');
    expect(html).toContain('0 funciones');
    expect(html).toContain('1 vuelta');
  });
});
