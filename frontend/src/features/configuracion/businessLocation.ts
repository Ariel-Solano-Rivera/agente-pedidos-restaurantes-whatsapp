import { api } from '../../shared/api';

type Point = { latitude: string; longitude: string };
type SavedLocation = { address: string | null; deliveryLatitude: number | null; deliveryLongitude: number | null };
type LocationDraft = Point & {
  address: string;
  manual: boolean;
  pending?: Point;
  suggestion?: string;
  notice?: string;
};

export function locationDraft(profile: SavedLocation): LocationDraft {
  return {
    address: profile.address ?? '', manual: false,
    latitude: profile.deliveryLatitude?.toString() ?? '',
    longitude: profile.deliveryLongitude?.toString() ?? '',
  };
}

export function selectPoint(current: LocationDraft, latitude: string, longitude: string): LocationDraft {
  return { address: current.address, manual: current.manual, latitude, longitude,
    pending: latitude && longitude ? { latitude, longitude } : undefined };
}

export function editAddress(current: LocationDraft, address: string): LocationDraft {
  return { latitude: current.latitude, longitude: current.longitude, address, manual: true };
}

export function resolveStreet(current: LocationDraft, point: Point, street: string | null): LocationDraft {
  if (current.pending !== point) return current;
  const draft = { ...current, pending: undefined };
  if (!street) return { ...draft, notice: street === null
    ? 'No se pudo consultar la calle. Revisa o escribe la dirección.'
    : 'No se encontró la calle en este punto. Revisa o escribe la dirección.' };
  if (current.manual && current.address && current.address !== street) return { ...draft, suggestion: street };
  return { ...draft, address: street, manual: false, notice: 'Dirección aproximada. Revisa las calles y añade el número o una referencia si hace falta.' };
}

export function requestStreet(auth: string, point: Point, resolve: (street: string | null) => void) {
  const controller = new AbortController();
  const timer = setTimeout(async () => {
    const body = JSON.stringify({ latitude: Number(point.latitude), longitude: Number(point.longitude) });
    try {
      const result = await api<{ address: string } | undefined>('/admin/business-profile/address-suggestion',
        auth, { method: 'POST', body, signal: controller.signal });
      if (!controller.signal.aborted) resolve(result?.address ?? '');
    } catch {
      if (!controller.signal.aborted) resolve(null);
    }
  }, 1100);
  return () => { clearTimeout(timer); controller.abort(); };
}
