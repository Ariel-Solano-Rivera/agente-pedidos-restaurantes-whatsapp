package ec.edu.ups.restaurant.agente;

import reactor.core.publisher.Mono;

/** Una ubicación temporal; no se conserva la coordenada que devuelve el proveedor. */
public interface DeliveryGeocodingPort {
  record Point(double latitude, double longitude) {}
  Mono<Point> locate(String address, double originLatitude, double originLongitude);
}
