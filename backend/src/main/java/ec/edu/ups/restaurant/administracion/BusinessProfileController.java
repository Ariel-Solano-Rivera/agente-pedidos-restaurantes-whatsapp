package ec.edu.ups.restaurant.administracion;

import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.security.AppPrincipal;
import ec.edu.ups.restaurant.security.Tenant;
import java.util.UUID;
import java.math.BigDecimal;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
  private final RestaurantAddressLookup lookup;

  public BusinessProfileController(DatabaseClient db, TransactionalOperator tx, RestaurantAddressLookup lookup) {
    this.db = db;
    this.tx = tx;
    this.lookup = lookup;
  }

  public record BusinessProfile(String name, String address, String contact, BigDecimal deliveryLatitude, BigDecimal deliveryLongitude) {}
  public record BusinessProfileInput(String name, String address, String contact, BigDecimal deliveryLatitude, BigDecimal deliveryLongitude, boolean clearDeliveryOrigin) {}
  public record Point(BigDecimal latitude, BigDecimal longitude) {}
  public record AddressSuggestion(String address) {}

  @PostMapping("/address-suggestion")
  public Mono<ResponseEntity<AddressSuggestion>> suggest(@RequestBody Point point) {
    validatePoint(point.latitude(), point.longitude());
    return Tenant.restaurantId().flatMap(id -> lookup.street(point.latitude(), point.longitude()))
      .map(address -> ResponseEntity.ok(new AddressSuggestion(address)))
      .defaultIfEmpty(ResponseEntity.noContent().build());
  }

  private static void validatePoint(BigDecimal lat, BigDecimal lon) {
    if (lat == null || lon == null || lat.abs().compareTo(BigDecimal.valueOf(90)) > 0 ||
        lon.abs().compareTo(BigDecimal.valueOf(180)) > 0)
      throw new ApiException(HttpStatus.BAD_REQUEST, "DELIVERY_ORIGIN_INVALID", "Selecciona un punto válido en el mapa.");
  }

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
    if (latitude != null || longitude != null) {
      validatePoint(latitude, longitude);
      if (input.clearDeliveryOrigin())
        throw new ApiException(HttpStatus.BAD_REQUEST, "DELIVERY_ORIGIN_INVALID", "No se puede quitar y seleccionar un punto a la vez.");
    }
    return Tenant.restaurantId().flatMap(restaurantId -> tx.transactional(
      updateProfile(restaurantId, name, address, contact, latitude, longitude, input.clearDeliveryOrigin())
        .flatMap(rows -> rows == 0 ? Mono.error(new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "Restaurante no encontrado")) : audit(restaurantId, user).then(find(restaurantId)))));
  }

  private Mono<BusinessProfile> find(UUID restaurantId) {
    return db.sql("SELECT name,address,contact,delivery_latitude,delivery_longitude FROM restaurant WHERE id=:restaurantId").bind("restaurantId", restaurantId)
      .map((row, metadata) -> new BusinessProfile(row.get("name", String.class), row.get("address", String.class), row.get("contact", String.class), row.get("delivery_latitude", BigDecimal.class), row.get("delivery_longitude", BigDecimal.class))).one()
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "Restaurante no encontrado")));
  }

  private Mono<Long> updateProfile(UUID id, String name, String address, String contact, BigDecimal lat, BigDecimal lon, boolean clear) {
    DatabaseClient.GenericExecuteSpec query = db.sql("""
      UPDATE restaurant SET name=:name,address=NULLIF(:address,''),contact=NULLIF(:contact,''),
        delivery_latitude=CASE WHEN :replacePoint THEN :lat ELSE delivery_latitude END,
        delivery_longitude=CASE WHEN :replacePoint THEN :lon ELSE delivery_longitude END
      WHERE id=:restaurantId
      """).bind("replacePoint", clear || lat != null)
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
