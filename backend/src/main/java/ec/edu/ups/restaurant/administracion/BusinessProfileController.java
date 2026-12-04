package ec.edu.ups.restaurant.administracion;

import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.security.AppPrincipal;
import ec.edu.ups.restaurant.security.Tenant;
import java.util.UUID;
import java.math.BigDecimal;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

/** Información operativa propia del restaurante. No publica ni cambia datos de otros tenants. */
@RestController
@RequestMapping("/api/v1/admin/business-profile")
@PreAuthorize("hasRole('ADMIN')")
public class BusinessProfileController {
  private final DatabaseClient db;
  private final TransactionalOperator tx;

  public BusinessProfileController(DatabaseClient db, TransactionalOperator tx) {
    this.db = db;
    this.tx = tx;
  }

  public record BusinessProfile(String name, String address, String contact, BigDecimal deliveryLatitude, BigDecimal deliveryLongitude) {}
  public record BusinessProfileInput(String name, String address, String contact, BigDecimal deliveryLatitude, BigDecimal deliveryLongitude) {}

  @GetMapping
  public Mono<BusinessProfile> current() {
    return Tenant.restaurantId().flatMap(this::find);
  }

  @PutMapping
  public Mono<BusinessProfile> update(@RequestBody BusinessProfileInput input, @AuthenticationPrincipal AppPrincipal user) {
    String name = required(input.name(), "nombre", 120);
    String address = optional(input.address(), "ubicación", 300);
    String contact = optional(input.contact(), "contacto", 120);
    BigDecimal latitude = input.deliveryLatitude();
    BigDecimal longitude = input.deliveryLongitude();
    if ((latitude == null) != (longitude == null) || latitude != null &&
        (latitude.compareTo(BigDecimal.valueOf(-90)) < 0 || latitude.compareTo(BigDecimal.valueOf(90)) > 0 ||
         longitude.compareTo(BigDecimal.valueOf(-180)) < 0 || longitude.compareTo(BigDecimal.valueOf(180)) > 0))
      return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "DELIVERY_ORIGIN_INVALID", "Indica latitud y longitud válidas para el punto de salida."));
    return Tenant.restaurantId().flatMap(restaurantId -> tx.transactional(
      updateProfile(restaurantId, name, address, contact, latitude, longitude)
        .flatMap(rows -> rows == 0 ? Mono.error(new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "Restaurante no encontrado")) : audit(restaurantId, user).then(find(restaurantId)))));
  }

  private Mono<BusinessProfile> find(UUID restaurantId) {
    return db.sql("SELECT name,address,contact,delivery_latitude,delivery_longitude FROM restaurant WHERE id=:restaurantId").bind("restaurantId", restaurantId)
      .map((row, metadata) -> new BusinessProfile(row.get("name", String.class), row.get("address", String.class), row.get("contact", String.class), row.get("delivery_latitude", BigDecimal.class), row.get("delivery_longitude", BigDecimal.class))).one()
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "Restaurante no encontrado")));
  }

  private Mono<Long> updateProfile(UUID id, String name, String address, String contact, BigDecimal lat, BigDecimal lon) {
    DatabaseClient.GenericExecuteSpec query = db.sql("UPDATE restaurant SET name=:name,address=NULLIF(:address,''),contact=NULLIF(:contact,''),delivery_latitude=COALESCE(:lat,delivery_latitude),delivery_longitude=COALESCE(:lon,delivery_longitude) WHERE id=:restaurantId")
      .bind("name",name).bind("address",address).bind("contact",contact).bind("restaurantId",id);
    query = lat == null ? query.bindNull("lat", BigDecimal.class).bindNull("lon", BigDecimal.class) : query.bind("lat",lat).bind("lon",lon);
    return query.fetch().rowsUpdated();
  }

  private Mono<Void> audit(UUID restaurantId, AppPrincipal user) {
    return db.sql("INSERT INTO audit_log(id,restaurante_id,actor_user_id,action,entity_type,entity_id,correlation_id) VALUES(:id,:restaurantId,:userId,'RESTAURANT_PROFILE_UPDATE','RESTAURANT',:restaurantId,:correlationId)")
      .bind("id", UUID.randomUUID()).bind("restaurantId", restaurantId).bind("userId", user.id()).bind("correlationId", UUID.randomUUID()).fetch().rowsUpdated().then();
  }

  private static String required(String value, String field, int max) {
    String normalized = optional(value, field, max);
    if (normalized.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, "BUSINESS_NAME_REQUIRED", "El nombre del negocio es obligatorio");
    return normalized;
  }

  private static String optional(String value, String field, int max) {
    String normalized = value == null ? "" : value.trim();
    if (normalized.length() > max) throw new ApiException(HttpStatus.BAD_REQUEST, "BUSINESS_FIELD_TOO_LONG", "El campo " + field + " supera " + max + " caracteres");
    if (normalized.chars().anyMatch(Character::isISOControl)) throw new ApiException(HttpStatus.BAD_REQUEST, "BUSINESS_FIELD_INVALID", "El campo " + field + " contiene caracteres no permitidos");
    return normalized;
  }
}
