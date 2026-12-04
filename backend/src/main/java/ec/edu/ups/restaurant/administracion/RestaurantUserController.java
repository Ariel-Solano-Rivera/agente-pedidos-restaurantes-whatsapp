package ec.edu.ups.restaurant.administracion;

import ec.edu.ups.restaurant.common.ApiException;
import ec.edu.ups.restaurant.security.AppPrincipal;
import ec.edu.ups.restaurant.security.Tenant;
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

/** Gestión de cuentas internas del restaurante autenticado; no administra identidades de plataforma. */
@RestController
@RequestMapping("/api/v1/admin/users")
@PreAuthorize("hasRole('ADMIN')")
public class RestaurantUserController {
  private final DatabaseClient db;
  private final TransactionalOperator tx;
  private final PasswordEncoder passwords;

  public RestaurantUserController(DatabaseClient db, TransactionalOperator tx, PasswordEncoder passwords) {
    this.db = db;
    this.tx = tx;
    this.passwords = passwords;
  }

  public record ManagedUser(UUID id, String name, String email, String role, boolean active, OffsetDateTime createdAt) {}
  public record CreateInput(String name, String email, String role, String password) {}
  public record UpdateInput(String name, String email, String role, String password) {}
  public record ActiveInput(boolean active) {}

  @GetMapping
  public Flux<ManagedUser> list() {
    return Tenant.restaurantId().flatMapMany(restaurant -> db.sql("SELECT id,name,email,role,active,created_at FROM app_user WHERE restaurante_id=:restaurant ORDER BY active DESC, created_at ASC, id ASC")
      .bind("restaurant", restaurant).map((row, metadata) -> user(row)).all());
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public Mono<ManagedUser> create(@RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody CreateInput input, @AuthenticationPrincipal AppPrincipal actor) {
    validateKey(key);
    String name = required(input.name(), "nombre", 120, "USER_NAME_REQUIRED");
    String email = email(input.email());
    String role = role(input.role());
    String password = password(input.password());
    return Tenant.restaurantId().flatMap(restaurant -> tx.transactional(reserve(restaurant, "USER_CREATE", key).flatMap(first -> {
      if (!first) return repeated(restaurant, "USER_CREATE", key);
      return emailAvailable(email, null).flatMap(available -> {
        if (!available) return Mono.error(new ApiException(HttpStatus.CONFLICT, "USER_EMAIL_TAKEN", "El correo ya está en uso"));
        UUID id = UUID.randomUUID();
        return db.sql("INSERT INTO app_user(id,restaurante_id,name,email,password_hash,role) VALUES(:id,:restaurant,:name,:email,:password,:role)")
          .bind("id", id).bind("restaurant", restaurant).bind("name", name).bind("email", email).bind("password", passwords.encode(password)).bind("role", role).fetch().rowsUpdated()
          .then(complete(restaurant, "USER_CREATE", key, id)).then(audit(restaurant, actor.id(), "USER_CREATED", id)).then(find(restaurant, id));
      });
    })));
  }

  @PutMapping("/{id}")
  public Mono<ManagedUser> update(@PathVariable UUID id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody UpdateInput input, @AuthenticationPrincipal AppPrincipal actor) {
    validateKey(key);
    String name = required(input.name(), "nombre", 120, "USER_NAME_REQUIRED");
    String email = email(input.email());
    String role = role(input.role());
    String password = optionalPassword(input.password());
    return Tenant.restaurantId().flatMap(restaurant -> tx.transactional(reserve(restaurant, "USER_UPDATE", key).flatMap(first -> {
      if (!first) return repeated(restaurant, "USER_UPDATE", key);
      return find(restaurant, id).flatMap(current -> {
        if (actor.id().equals(id) && !current.role().equals(role)) return Mono.error(new ApiException(HttpStatus.CONFLICT, "USER_SELF_ROLE_FORBIDDEN", "No puedes cambiar tu propio rol"));
        return changingLastAdmin(restaurant, current, role).flatMap(lastAdmin -> {
          if (lastAdmin) return Mono.error(new ApiException(HttpStatus.CONFLICT, "LAST_ADMIN_REQUIRED", "El negocio debe conservar un administrador activo"));
          return emailAvailable(email, id).flatMap(available -> {
            if (!available) return Mono.error(new ApiException(HttpStatus.CONFLICT, "USER_EMAIL_TAKEN", "El correo ya está en uso"));
            String sql = password.isEmpty()
              ? "UPDATE app_user SET name=:name,email=:email,role=:role WHERE id=:id AND restaurante_id=:restaurant"
              : "UPDATE app_user SET name=:name,email=:email,role=:role,password_hash=:password WHERE id=:id AND restaurante_id=:restaurant";
            DatabaseClient.GenericExecuteSpec statement = db.sql(sql).bind("name", name).bind("email", email).bind("role", role).bind("id", id).bind("restaurant", restaurant);
            if (!password.isEmpty()) statement = statement.bind("password", passwords.encode(password));
            return statement.fetch().rowsUpdated().then(complete(restaurant, "USER_UPDATE", key, id)).then(audit(restaurant, actor.id(), "USER_UPDATED", id)).then(find(restaurant, id));
          });
        });
      });
    })));
  }

  @PutMapping("/{id}/active")
  public Mono<ManagedUser> changeActive(@PathVariable UUID id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody ActiveInput input, @AuthenticationPrincipal AppPrincipal actor) {
    validateKey(key);
    return Tenant.restaurantId().flatMap(restaurant -> tx.transactional(reserve(restaurant, "USER_ACTIVE", key).flatMap(first -> {
      if (!first) return repeated(restaurant, "USER_ACTIVE", key);
      return find(restaurant, id).flatMap(current -> {
        if (current.active() == input.active()) return complete(restaurant, "USER_ACTIVE", key, id).thenReturn(current);
        return deactivatingLastAdmin(restaurant, current, input.active()).flatMap(lastAdmin -> {
          if (lastAdmin) return Mono.error(new ApiException(HttpStatus.CONFLICT, "LAST_ADMIN_REQUIRED", "El negocio debe conservar un administrador activo"));
          if (actor.id().equals(id) && !input.active()) return Mono.error(new ApiException(HttpStatus.CONFLICT, "USER_SELF_DEACTIVATION_FORBIDDEN", "No puedes desactivar tu propia cuenta"));
          return db.sql("UPDATE app_user SET active=:active WHERE id=:id AND restaurante_id=:restaurant").bind("active", input.active()).bind("id", id).bind("restaurant", restaurant).fetch().rowsUpdated()
            .then(complete(restaurant, "USER_ACTIVE", key, id)).then(audit(restaurant, actor.id(), input.active() ? "USER_ACTIVATED" : "USER_DEACTIVATED", id)).then(find(restaurant, id));
        });
      });
    })));
  }

  private Mono<ManagedUser> find(UUID restaurant, UUID id) {
    return db.sql("SELECT id,name,email,role,active,created_at FROM app_user WHERE restaurante_id=:restaurant AND id=:id").bind("restaurant", restaurant).bind("id", id)
      .map((row, metadata) -> user(row)).one().switchIfEmpty(Mono.error(new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Usuario no encontrado")));
  }

  private Mono<Boolean> emailAvailable(String email, UUID except) {
    String own = except == null ? "SELECT 1 FROM app_user WHERE email=:email" : "SELECT 1 FROM app_user WHERE email=:email AND id<>:except";
    DatabaseClient.GenericExecuteSpec query = db.sql("SELECT NOT EXISTS(" + own + " UNION ALL SELECT 1 FROM platform_user WHERE email=:email) available").bind("email", email);
    if (except != null) query = query.bind("except", except);
    return query.map((row, metadata) -> Boolean.TRUE.equals(row.get("available", Boolean.class))).one();
  }

  private Mono<Boolean> changingLastAdmin(UUID restaurant, ManagedUser current, String nextRole) {
    return current.active() && current.role().equals("ADMIN") && !nextRole.equals("ADMIN") ? activeAdminCount(restaurant).map(count -> count <= 1) : Mono.just(false);
  }
  private Mono<Boolean> deactivatingLastAdmin(UUID restaurant, ManagedUser current, boolean nextActive) {
    return current.active() && !nextActive && current.role().equals("ADMIN") ? activeAdminCount(restaurant).map(count -> count <= 1) : Mono.just(false);
  }
  private Mono<Long> activeAdminCount(UUID restaurant) {
    return db.sql("SELECT count(*) total FROM app_user WHERE restaurante_id=:restaurant AND role='ADMIN' AND active=true").bind("restaurant", restaurant).map((row, metadata) -> row.get("total", Long.class)).one();
  }
  private Mono<Boolean> reserve(UUID restaurant, String operation, String key) {
    return db.sql("INSERT INTO idempotency_operation(id,restaurante_id,operation_type,idempotency_key) VALUES(:id,:restaurant,:operation,:key) ON CONFLICT(restaurante_id,operation_type,idempotency_key) DO NOTHING")
      .bind("id", UUID.randomUUID()).bind("restaurant", restaurant).bind("operation", operation).bind("key", key).fetch().rowsUpdated().map(rows -> rows > 0);
  }
  private Mono<Void> complete(UUID restaurant, String operation, String key, UUID result) {
    return db.sql("UPDATE idempotency_operation SET result_reference=:result WHERE restaurante_id=:restaurant AND operation_type=:operation AND idempotency_key=:key").bind("result", result).bind("restaurant", restaurant).bind("operation", operation).bind("key", key).fetch().rowsUpdated().then();
  }
  private Mono<ManagedUser> repeated(UUID restaurant, String operation, String key) {
    return db.sql("SELECT result_reference FROM idempotency_operation WHERE restaurante_id=:restaurant AND operation_type=:operation AND idempotency_key=:key").bind("restaurant", restaurant).bind("operation", operation).bind("key", key)
      .map((row, metadata) -> row.get("result_reference", UUID.class)).one().flatMap(result -> result == null ? Mono.error(new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_IN_PROGRESS", "La operación sigue en curso")) : find(restaurant, result));
  }
  private Mono<Void> audit(UUID restaurant, UUID actor, String action, UUID userId) {
    return db.sql("INSERT INTO audit_log(id,restaurante_id,actor_user_id,action,entity_type,entity_id,correlation_id) VALUES(:id,:restaurant,:actor,:action,'USER',:user,:correlation)")
      .bind("id", UUID.randomUUID()).bind("restaurant", restaurant).bind("actor", actor).bind("action", action).bind("user", userId).bind("correlation", UUID.randomUUID()).fetch().rowsUpdated().then();
  }
  private static ManagedUser user(io.r2dbc.spi.Row row) { return new ManagedUser(row.get("id", UUID.class), row.get("name", String.class), row.get("email", String.class), row.get("role", String.class), Boolean.TRUE.equals(row.get("active", Boolean.class)), row.get("created_at", OffsetDateTime.class)); }
  private static void validateKey(String key) { if (key == null || key.isBlank() || key.length() > 120) throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", "La clave de idempotencia es obligatoria y debe tener hasta 120 caracteres"); }
  private static String required(String value, String field, int max, String code) { String normalized = optional(value, field, max); if (normalized.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, code, "El campo " + field + " es obligatorio"); return normalized; }
  private static String optional(String value, String field, int max) { String normalized = value == null ? "" : value.trim(); if (normalized.length() > max) throw new ApiException(HttpStatus.BAD_REQUEST, "USER_FIELD_TOO_LONG", "El campo " + field + " supera " + max + " caracteres"); if (normalized.chars().anyMatch(Character::isISOControl)) throw new ApiException(HttpStatus.BAD_REQUEST, "USER_FIELD_INVALID", "El campo " + field + " contiene caracteres no permitidos"); return normalized; }
  private static String email(String value) { String normalized = optional(value, "correo", 180).toLowerCase(); if (!normalized.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) throw new ApiException(HttpStatus.BAD_REQUEST, "USER_EMAIL_INVALID", "El correo no es válido"); return normalized; }
  private static String role(String value) { if (value == null || !(value.equals("ADMIN") || value.equals("CAJA") || value.equals("COCINA"))) throw new ApiException(HttpStatus.BAD_REQUEST, "USER_ROLE_INVALID", "El rol debe ser Administración, Caja o Cocina"); return value; }
  private static String password(String value) { if (value == null || value.length() < 8 || value.length() > 72) throw new ApiException(HttpStatus.BAD_REQUEST, "USER_PASSWORD_INVALID", "La contraseña debe tener entre 8 y 72 caracteres"); return value; }
  private static String optionalPassword(String value) { if (value == null || value.isEmpty()) return ""; return password(value); }
}
