import { afterEach, describe, expect, it, vi } from 'vitest';
import { editAddress, locationDraft, requestStreet, resolveStreet, selectPoint } from './businessLocation';

const saved = { address: 'Av. Demo 100', deliveryLatitude: 1, deliveryLongitude: 0 };
const draft = locationDraft(saved);

describe('Ubicación del local', () => {
  afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); });

  it('no consulta al cargar y completa la dirección del punto elegido', () => {
    expect(draft.pending).toBeUndefined();
    const marked = selectPoint(draft, '2', '3');
    const result = resolveStreet(marked, marked.pending!, 'Calle Nueva 123, Cuenca');
    expect(result.address).toBe('Calle Nueva 123, Cuenca');
    expect(result.pending).toBeUndefined();
    expect(locationDraft(saved)).toEqual(draft);
  });

  it('ignora respuestas atrasadas al mover, editar, quitar o descartar el punto', () => {
    const first = selectPoint(draft, '2', '3');
    const cleared = selectPoint(first, '', '');
    expect(cleared).toMatchObject({ address: saved.address, latitude: '', longitude: '' });
    for (const next of [selectPoint(first, '4', '5'), editAddress(first, 'Calle Manual'), cleared, locationDraft(saved)]) {
      expect(resolveStreet(next, first.pending!, 'Calle anterior')).toBe(next);
    }
  });

  it('respeta el texto manual y ofrece otra calle sin reemplazarlo', () => {
    const point = selectPoint(editAddress(draft, 'Calle Manual'), '2', '3');
    expect(resolveStreet(point, point.pending!, 'Calle Nueva')).toMatchObject({
      address: 'Calle Manual', suggestion: 'Calle Nueva',
    });
  });

  it.each([null, ''])('conserva el texto sin resultado o con error (%s)', street => {
    const point = selectPoint(draft, '2', '3');
    const result = resolveStreet(point, point.pending!, street);
    expect(result.address).toBe(saved.address);
    expect(result.notice).toContain('escribe');
    expect(result.pending).toBeUndefined();
  });

  it('agrupa movimientos y manda solo el último par de coordenadas al servidor', async () => {
    vi.useFakeTimers();
    const fetch = vi.fn().mockResolvedValue(Response.json({address: 'Calle Nueva'}));
    vi.stubGlobal('fetch', fetch);
    const resolve = vi.fn();
    const cancel = requestStreet('', { latitude: '1', longitude: '2' }, resolve);
    await vi.advanceTimersByTimeAsync(500);
    cancel();
    requestStreet('', { latitude: '3', longitude: '4' }, resolve);
    await vi.advanceTimersByTimeAsync(1100);
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(fetch).toHaveBeenCalledWith('/api/v1/admin/business-profile/address-suggestion',
      expect.objectContaining({method: 'POST', body: '{"latitude":3,"longitude":4}'}));
    expect(resolve).toHaveBeenCalledWith('Calle Nueva');
  });
});
