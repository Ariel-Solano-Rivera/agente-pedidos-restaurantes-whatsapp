import { useEffect, useRef, useState } from 'react';
import L, { type Map as LeafletMap, type Marker as LeafletMarker } from 'leaflet';
import 'leaflet/dist/leaflet.css';

const CUENCA_CENTER: [number, number] = [-2.8974, -79.0045];

type Props = {
  latitude: string;
  longitude: string;
  disabled: boolean;
  onChange: (latitude: string, longitude: string) => void;
  onClear: () => void;
};

function coordinates(latitude: string, longitude: string): [number, number] | null {
  if (latitude === '' || longitude === '') return null;
  const lat = Number(latitude); const lng = Number(longitude);
  return Number.isFinite(lat) && Number.isFinite(lng) && Math.abs(lat) <= 90 && Math.abs(lng) <= 180 ? [lat, lng] : null;
}

/** El mapa cambia solo el borrador del formulario; Guardar información persiste el punto. */
export function DeliveryOriginMap({ latitude, longitude, disabled, onChange, onClear }: Props) {
  const container = useRef<HTMLDivElement>(null);
  const map = useRef<LeafletMap | null>(null);
  const marker = useRef<LeafletMarker | null>(null);
  const onChangeRef = useRef(onChange);
  const disabledRef = useRef(disabled);
  const locationRequest = useRef(0);
  const [tilesUnavailable, setTilesUnavailable] = useState(false);
  const [locating, setLocating] = useState(false);
  const [locationError, setLocationError] = useState('');
  const selected = coordinates(latitude, longitude);

  useEffect(() => { onChangeRef.current = onChange; disabledRef.current = disabled; }, [onChange, disabled]);

  useEffect(() => {
    if (!container.current) return;
    const initial = coordinates(latitude, longitude);
    const instance = L.map(container.current, { scrollWheelZoom: false }).setView(initial ?? CUENCA_CENTER, initial ? 17 : 14);
    map.current = instance;
    const tiles = L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19,
      attribution: '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener noreferrer">OpenStreetMap</a> contributors',
    }).addTo(instance);
    tiles.on('tileerror', () => setTilesUnavailable(true));
    tiles.on('tileload', () => setTilesUnavailable(false));
    instance.on('click', event => {
      if (disabledRef.current) return;
      locationRequest.current += 1;
      setLocating(false);
      setLocationError('');
      onChangeRef.current(event.latlng.lat.toFixed(6), event.latlng.wrap().lng.toFixed(6));
    });
    return () => { locationRequest.current += 1; instance.remove(); map.current = null; marker.current = null; };
    // El mapa se crea una vez; los cambios de coordenadas se reflejan en el efecto siguiente.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    if (!map.current) return;
    const point = coordinates(latitude, longitude);
    if (!point) { marker.current?.remove(); marker.current = null; return; }
    const position = L.latLng(point[0], point[1]);
    if (!marker.current) {
      marker.current = L.marker(position, {
        draggable: !disabled,
        title: 'Ubicación del local',
        icon: L.divIcon({ className: 'st-map-pin', iconSize: [24, 24], iconAnchor: [12, 12] }),
      }).addTo(map.current);
      marker.current.on('dragend', event => {
        if (disabledRef.current) return;
        locationRequest.current += 1;
        setLocating(false);
        setLocationError('');
        const location = (event.target as LeafletMarker).getLatLng().wrap();
        onChangeRef.current(location.lat.toFixed(6), location.lng.toFixed(6));
      });
    } else marker.current.setLatLng(position);
    if (disabled) marker.current.dragging?.disable(); else marker.current.dragging?.enable();
    map.current.panTo(position);
  }, [latitude, longitude, disabled]);

  function useCurrentLocation() {
    if (!navigator.geolocation || !window.isSecureContext) {
      setLocationError('La ubicación actual requiere un navegador compatible y una conexión segura o localhost. Puedes marcar el local directamente en el mapa.');
      return;
    }
    const request = ++locationRequest.current;
    setLocating(true);
    setLocationError('');
    navigator.geolocation.getCurrentPosition(position => {
      if (request !== locationRequest.current) return;
      setLocating(false);
      if (disabledRef.current) return;
      const { latitude: lat, longitude: lng } = position.coords;
      if (!Number.isFinite(lat) || !Number.isFinite(lng)) {
        setLocationError('No se pudo obtener una ubicación válida. Marca el local en el mapa.');
        return;
      }
      map.current?.setView([lat, lng], 17);
      onChangeRef.current(lat.toFixed(6), lng.toFixed(6));
    }, error => {
      if (request !== locationRequest.current) return;
      setLocating(false);
      setLocationError(error.code === 1
        ? 'No se concedió permiso de ubicación. Puedes habilitarlo en el navegador o marcar el local en el mapa.'
        : error.code === 3
          ? 'La ubicación tardó demasiado. Inténtalo de nuevo o marca el local en el mapa.'
          : 'No se pudo obtener la ubicación actual. Marca el local en el mapa.');
    }, { enableHighAccuracy: true, timeout: 12000, maximumAge: 0 });
  }

  return <div className="st-map-picker">
    <div ref={container} className="st-map-picker__canvas" role="region" aria-label="Mapa de ubicación del local" aria-describedby="st-map-instructions" />
    {tilesUnavailable && <p className="st-map-picker__error" role="status">El mapa no pudo cargar todas las calles. Comprueba tu conexión e inténtalo de nuevo.</p>}
    {locationError && <p className="st-map-picker__error" role="alert">{locationError}</p>}
    <div className="st-map-picker__footer">
      <p className="st-map-picker__coordinates" aria-live="polite">{selected
        ? <>Punto seleccionado: <strong>{selected[0].toFixed(6)}, {selected[1].toFixed(6)}</strong></>
        : 'Aún no seleccionas un punto.'}</p>
      <div className="st-map-picker__actions">
        {selected && <button type="button" className="ds-btn ds-btn--secondary" disabled={disabled} onClick={() => {
          locationRequest.current += 1;
          setLocating(false);
          setLocationError('');
          onClear();
        }}>Quitar punto</button>}
        <button type="button" className="ds-btn ds-btn--secondary" disabled={disabled || locating} onClick={useCurrentLocation}>{locating ? 'Buscando ubicación…' : 'Ubicación actual'}</button>
      </div>
    </div>
  </div>;
}
