package ec.edu.ups.restaurant.administracion;

import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.security.AppPrincipal;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Administración global de negocios; nunca se ejecuta con un ADMIN, CAJA o COCINA de restaurante. */
@RestController
@RequestMapping("/api/v1/platform/businesses")
@PreAuthorize("hasRole('PLATFORM_ADMIN')")
public class PlatformBusinessController {
  private final DatabaseClient db;
  private final TransactionalOperator tx;
  private final PasswordEncoder passwords;

  public PlatformBusinessController(DatabaseClient db, TransactionalOperator tx, PasswordEncoder passwords) {
    this.db = db;
    this.tx = tx;
    this.passwords = passwords;
  }

  public record Business(UUID id, String name, String address, String contact, String timezone, boolean active, long userCount, OffsetDateTime createdAt) {}
  public record CreateBusiness(String name, String address, String contact, String adminName, String adminEmail, String adminPassword) {}
  public record ActiveInput(boolean active) {}

  @GetMapping
  public Flux<Business> list() {
    return db.sql("SELECT r.id,r.name,r.address,r.contact,r.timezone,r.active,r.created_at,count(u.id) user_count FROM restaurant r LEFT JOIN app_user u ON u.restaurante_id=r.id GROUP BY r.id ORDER BY r.created_at DESC, r.id DESC")
      .map((row, metadata) -> business(row)).all();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public Mono<Business> create(@RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody CreateBusiness input, @AuthenticationPrincipal AppPrincipal actor) {
    validateKey(key);
    String name = required(input.name(), "nombre del negocio", 120, "BUSINESS_NAME_REQUIRED");
    String address = optional(input.address(), "ubicación", 300);
    String contact = optional(input.contact(), "contacto", 120);
    String adminName = required(input.adminName(), "nombre de administración", 120, "BUSINESS_ADMIN_NAME_REQUIRED");
    String email = email(input.adminEmail());
    String password = password(input.adminPassword());
    return tx.transactional(db.sql("INSERT INTO platform_idempotency_operation(id,platform_user_id,operation_type,idempotency_key) VALUES(:id,:actor,'BUSINESS_CREATE',:key) ON CONFLICT(platform_user_id,operation_type,idempotency_key) DO NOTHING")
      .bind("id", UUID.randomUUID()).bind("actor", actor.id()).bind("key", key).fetch().rowsUpdated()
      .flatMap(inserted -> inserted == 0 ? repeated(actor.id(), key) : emailAvailable(email).flatMap(available -> {
        if (!available) return Mono.error(new ApiException(HttpStatus.CONFLICT, "BUSINESS_ADMIN_EMAIL_TAKEN", "El correo ya está en uso"));
        UUID businessId = UUID.randomUUID(); UUID adminId = UUID.randomUUID();
        return db.sql("INSERT INTO restaurant(id,name,address,contact) VALUES(:id,:name,NULLIF(:address,''),NULLIF(:contact,''))")
          .bind("id", businessId).bind("name", name).bind("address", address).bind("contact", contact).fetch().rowsUpdated()
          .then(db.sql("INSERT INTO operation_settings(restaurante_id,reception_paused) VALUES(:id,false)").bind("id", businessId).fetch().rowsUpdated())
          .then(db.sql("INSERT INTO platform_business_billing(restaurante_id,monthly_amount,currency,due_day) VALUES(:id,0,'USD',15)").bind("id", businessId).fetch().rowsUpdated())
          .then(db.sql("INSERT INTO app_user(id,restaurante_id,name,email,password_hash,role) VALUES(:id,:restaurant,:name,:email,:password,'ADMIN')")
            .bind("id", adminId).bind("restaurant", businessId).bind("name", adminName).bind("email", email).bind("password", passwords.encode(password)).fetch().rowsUpdated())
          .then(db.sql("UPDATE platform_idempotency_operation SET result_restaurant_id=:business WHERE platform_user_id=:actor AND operation_type='BUSINESS_CREATE' AND idempotency_key=:key")
            .bind("business", businessId).bind("actor", actor.id()).bind("key", key).fetch().rowsUpdated())
          .then(audit(actor.id(), businessId, "BUSINESS_CREATED"))
          .then(one(businessId));
      })));
  }

  @PutMapping("/{id}/active")
  public Mono<Business> changeActive(@PathVariable UUID id, @RequestBody ActiveInput input, @AuthenticationPrincipal AppPrincipal actor) {
    return one(id).flatMap(current -> current.active() == input.active() ? Mono.just(current) : tx.transactional(
      db.sql("UPDATE restaurant SET active=:active WHERE id=:id").bind("active", input.active()).bind("id", id).fetch().rowsUpdated()
        .then(audit(actor.id(), id, input.active() ? "BUSINESS_ACTIVATED" : "BUSINESS_DEACTIVATED"))
        .then(one(id))));
  }

  private Mono<Business> repeated(UUID actorId, String key) {
    return db.sql("SELECT result_restaurant_id FROM platform_idempotency_operation WHERE platform_user_id=:actor AND operation_type='BUSINESS_CREATE' AND idempotency_key=:key")
      .bind("actor", actorId).bind("key", key).map((row, metadata) -> row.get("result_restaurant_id", UUID.class)).one()
      .flatMap(id -> id == null ? Mono.error(new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_IN_PROGRESS", "La creación sigue en curso")) : one(id));
  }

  private Mono<Boolean> emailAvailable(String email) {
    return db.sql("SELECT NOT EXISTS(SELECT 1 FROM app_user WHERE email=:email UNION ALL SELECT 1 FROM platform_user WHERE email=:email) available")
      .bind("email", email).map((row, metadata) -> Boolean.TRUE.equals(row.get("available", Boolean.class))).one();
  }

  private Mono<Business> one(UUID id) {
    return db.sql("SELECT r.id,r.name,r.address,r.contact,r.timezone,r.active,r.created_at,count(u.id) user_count FROM restaurant r LEFT JOIN app_user u ON u.restaurante_id=r.id WHERE r.id=:id GROUP BY r.id")
      .bind("id", id).map((row, metadata) -> business(row)).one()
      .switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "BUSINESS_NOT_FOUND", "Negocio no encontrado")));
  }

  private static Business business(io.r2dbc.spi.Row row) {
    Long users = row.get("user_count", Long.class);
    return new Business(row.get("id", UUID.class), row.get("name", String.class), row.get("address", String.class), row.get("contact", String.class), row.get("timezone", String.class), Boolean.TRUE.equals(row.get("active", Boolean.class)), users == null ? 0L : users, row.get("created_at", OffsetDateTime.class));
  }

  private Mono<Void> audit(UUID actorId, UUID businessId, String action) {
    return db.sql("INSERT INTO platform_audit_log(id,platform_user_id,target_restaurant_id,action,correlation_id) VALUES(:id,:actor,:business,:action,:correlation)")
      .bind("id", UUID.randomUUID()).bind("actor", actorId).bind("business", businessId).bind("action", action).bind("correlation", UUID.randomUUID()).fetch().rowsUpdated().then();
  }

  private static void validateKey(String key) {
    if (key == null || key.isBlank() || key.length() > 120) throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "La clave de idempotencia es obligatoria y debe tener hasta 120 caracteres");
  }

  private static String required(String value, String field, int max, String code) {
    String normalized = optional(value, field, max);
    if (normalized.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, code, "El campo " + field + " es obligatorio");
    return normalized;
  }

  private static String optional(String value, String field, int max) {
    String normalized = value == null ? "" : value.trim();
    if (normalized.length() > max) throw new ApiException(HttpStatus.BAD_REQUEST, "BUSINESS_FIELD_TOO_LONG", "El campo " + field + " supera " + max + " caracteres");
    if (normalized.chars().anyMatch(Character::isISOControl)) throw new ApiException(HttpStatus.BAD_REQUEST, "BUSINESS_FIELD_INVALID", "El campo " + field + " contiene caracteres no permitidos");
    return normalized;
  }

  private static String email(String value) {
    String normalized = optional(value, "correo de administración", 180).toLowerCase();
    if (!normalized.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) throw new ApiException(HttpStatus.BAD_REQUEST, "BUSINESS_ADMIN_EMAIL_INVALID", "El correo de administración no es válido");
    return normalized;
  }

  private static String password(String value) {
    if (value == null || value.length() < 8 || value.length() > 72) throw new ApiException(HttpStatus.BAD_REQUEST, "BUSINESS_ADMIN_PASSWORD_INVALID", "La contraseña debe tener entre 8 y 72 caracteres");
    return value;
  }
}
