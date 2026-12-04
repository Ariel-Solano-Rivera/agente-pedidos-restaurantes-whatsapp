package ec.edu.ups.restaurant.agente;

import ec.edu.ups.restaurant.common.ApiException;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Selecciona la primera banda radial activa; la tarifa y la cobertura vienen de la BD. */
@Service
public class DeliveryZoneResolver {
  public record Selection(UUID zoneId, String name, BigDecimal fee, double distanceKm) {}
  private record Origin(double latitude, double longitude) {}
  private record Band(UUID id, String name, BigDecimal fee, BigDecimal maxDistanceKm) {}
  private final DatabaseClient db;
  private final DeliveryGeocodingPort geocoding;

  public DeliveryZoneResolver(DatabaseClient db, DeliveryGeocodingPort geocoding) {
    this.db = db;
    this.geocoding = geocoding;
  }

  public Mono<Selection> resolve(UUID restaurantId, String address) {
    return db.sql("SELECT delivery_latitude,delivery_longitude FROM restaurant WHERE id=:r")
      .bind("r", restaurantId).map((row, meta) -> {
        BigDecimal lat = row.get("delivery_latitude", BigDecimal.class);
        BigDecimal lon = row.get("delivery_longitude", BigDecimal.class);
        return new BigDecimal[] { lat, lon };
      }).one().flatMap(pair -> pair[0] == null || pair[1] == null ? Mono.empty() : Mono.just(new Origin(pair[0].doubleValue(), pair[1].doubleValue())))
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.CONFLICT, "DELIVERY_ORIGIN_REQUIRED", "El restaurante aún no tiene un punto de origen para calcular entregas.")))
      .flatMap(origin -> bands(restaurantId).collectList().flatMap(zones -> {
        if (zones.isEmpty()) return Mono.error(new ApiException(HttpStatus.CONFLICT, "DELIVERY_ZONE_UNAVAILABLE", "En este momento no tenemos cobertura de entrega. Puedes elegir retiro."));
        return geocoding.locate(address, origin.latitude(), origin.longitude()).flatMap(point -> {
          double km = distanceKm(origin.latitude(), origin.longitude(), point.latitude(), point.longitude());
          return zones.stream().filter(band -> km <= band.maxDistanceKm().doubleValue())
            .min(Comparator.comparing(Band::maxDistanceKm))
            .map(band -> Mono.just(new Selection(band.id(), band.name(), band.fee(), km)))
            .orElseGet(() -> Mono.error(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DELIVERY_OUT_OF_RANGE", "La dirección está fuera de las zonas de entrega disponibles. Puedes elegir retiro.")));
        });
      }));
  }

  private Flux<Band> bands(UUID restaurantId) {
    return db.sql("SELECT id,name,fee,max_distance_km FROM delivery_zone WHERE restaurante_id=:r AND active=true AND max_distance_km IS NOT NULL")
      .bind("r", restaurantId).map((row, meta) -> new Band(row.get("id", UUID.class), row.get("name", String.class),
        row.get("fee", BigDecimal.class), row.get("max_distance_km", BigDecimal.class))).all();
  }

  static double distanceKm(double lat1, double lon1, double lat2, double lon2) {
    double dLat = Math.toRadians(lat2 - lat1);
    double dLon = Math.toRadians(lon2 - lon1);
    double a = Math.pow(Math.sin(dLat / 2), 2) + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLon / 2), 2);
    return 6371.0088 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  }
}
